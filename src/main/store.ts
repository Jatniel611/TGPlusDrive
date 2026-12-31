import { randomUUID } from 'node:crypto'
import { join } from 'node:path'
import type {
  AccentPalette,
  BackupSkipEntry,
  Profile,
  StorageRef,
  VfsBackupMeta,
  VfsDb,
  VfsNode,
  VfsSettings
} from '@shared/types'
import { profileDir } from './profiles'
import { readJson, writeJsonAtomic } from './fsutil'

/** Cuánto tiempo se conservan las lápidas de borrados definitivos. */
export const TOMBSTONE_RETENTION_MS = 90 * 24 * 60 * 60 * 1000

export function defaultDb(): VfsDb {
  return {
    version: 1,
    revision: 0,
    nodes: [],
    settings: { theme: 'light', view: 'grid' },
    tombstones: {}
  }
}

/** Une lápidas de dos lados y descarta las demasiado antiguas. */
function mergeTombstones(
  local: Record<string, number> | undefined,
  remote: Record<string, number> | undefined,
  now = Date.now()
): Record<string, number> {
  const out: Record<string, number> = {}
  for (const source of [remote, local]) {
    if (!source) continue
    for (const [id, at] of Object.entries(source)) {
      if (!id || typeof at !== 'number' || !Number.isFinite(at) || at <= 0) continue
      out[id] = Math.max(out[id] ?? 0, at)
    }
  }
  return pruneTombstones(out, now)
}

function pruneTombstones(
  tombstones: Record<string, number> | undefined,
  now = Date.now()
): Record<string, number> {
  const out: Record<string, number> = {}
  if (!tombstones) return out
  const cutoff = now - TOMBSTONE_RETENTION_MS
  for (const [id, at] of Object.entries(tombstones)) {
    if (typeof at === 'number' && at >= cutoff) out[id] = at
  }
  return out
}

/** Aplica las lápidas: un nodo borrado no sobrevive si no fue editado después. */
function applyTombstones(nodes: VfsNode[], tombstones: Record<string, number>): VfsNode[] {
  return nodes.filter((node) => {
    const deletedAt = tombstones[node.id]
    return deletedAt === undefined || (node.updatedAt ?? 0) > deletedAt
  })
}

/**
 * Fusiona el metadato del respaldo del teléfono. Para la configuración gana
 * el `updatedAt` más reciente; los archivos omitidos de ambos lados se unen.
 */
function mergeAndroidBackupMeta(
  local: VfsDb['androidBackup'],
  remote: VfsDb['androidBackup']
): VfsDb['androidBackup'] {
  if (!local) return remote ? { ...remote, skipped: { ...(remote.skipped ?? {}) } } : undefined
  if (!remote) return local
  const localNewer = (local.updatedAt ?? 0) >= (remote.updatedAt ?? 0)
  const base = localNewer ? local : remote
  const other = localNewer ? remote : local
  return {
    ...base,
    skipped: { ...(other.skipped ?? {}), ...(base.skipped ?? {}) }
  }
}

function sanitizeName(name: string): string {
  const clean = name.replace(/[\\/:*?"<>|]/g, '_').trim()
  return clean.slice(0, 200) || 'Sin nombre'
}

/** Quita los prefijos internos y recorta la descripción para buscar. */
function cleanCaption(raw: string): string {
  const text = raw.trim()
  if (!text) return ''
  if (text.startsWith('TGPLUSDRIVE') || text.startsWith('TGPlusDrive Index')) return ''
  return text.slice(0, 500)
}

export class DriveStore {
  db: VfsDb
  private file: string
  private captionCheckedFile: string
  private captionCheckedIds: Set<number> | null = null
  /** Nodos obsoletos con lápida retirados al cargar; su mensaje de Telegram se limpia luego. */
  private staleTombstonedNodes: VfsNode[] = []
  /** Revisión que coincide con el último índice sincronizado; null en datos antiguos. */
  private syncedRevision: number | null

  constructor(public profile: Profile) {
    this.file = join(profileDir(profile.id), 'vfs.json')
    this.captionCheckedFile = join(profileDir(profile.id), 'caption-checked.json')
    const loaded = readJson<VfsDb | null>(this.file, null)
    if (!loaded || !Array.isArray(loaded.nodes)) {
      this.db = defaultDb()
      this.syncedRevision = null
    } else {
      this.db = loaded
      this.db.version = this.db.version || 1
      this.db.revision = this.db.revision || 0
      this.db.settings = { ...defaultDb().settings, ...(this.db.settings || {}) }
      this.db.tombstones = this.db.tombstones || {}
      // Limpiar nodos que ya tenían lápida (p. ej. reañadidos por un escaneo
      // antiguo con el mismo id): un borrado debe prevalecer sobre el reescaneo.
      const loadedNodes = loaded.nodes
      const before = loadedNodes.length
      this.db.nodes = applyTombstones(loadedNodes, this.db.tombstones)
      if (this.db.nodes.length !== before) {
        const live = new Set(this.db.nodes.map((node) => node.id))
        this.staleTombstonedNodes = loadedNodes.filter((node) => !live.has(node.id))
        // Deja la VFS limpia marcada como cambio local para que el índice de
        // Telegram también deje de contener los nodos fantasma.
        this.save()
      }
      const synced = this.db.index?.revision
      this.syncedRevision = typeof synced === 'number' ? synced : null
    }
  }

  /** Nodos con lápida que habían sido resucitados; se devuelven una sola vez. */
  takeStaleTombstonedNodes(): VfsNode[] {
    const list = this.staleTombstonedNodes
    this.staleTombstonedNodes = []
    return list
  }

  /**
   * ¿Hay cambios locales que aún no están en el índice remoto?
   *
   * Cuando el `vfs.json` es anterior a `index.revision`, se compara el puntero
   * local con el mensaje remoto más reciente: si apuntan a mensajes distintos,
   * es probable que existan cambios locales sin subir y conviene fusionar en
   * lugar de adoptar el remoto y perderlos.
   */
  hasPendingChanges(remoteLatestId?: number): boolean {
    if (this.db.nodes.length === 0) return false
    if (this.syncedRevision !== null) return this.db.revision !== this.syncedRevision
    const localId = this.db.index?.messageId
    if (!localId) return true
    if (remoteLatestId != null) return localId !== remoteLatestId
    return false
  }

  /**
   * Cambios locales posteriores al último índice guardado, incluso si la
   * unidad quedó vacía (p. ej. se borraron todos los nodos).
   */
  isDirtySinceIndex(): boolean {
    const indexed = this.db.index?.revision
    if (typeof indexed === 'number') return this.db.revision !== indexed
    return this.hasPendingChanges()
  }

  save(): void {
    this.db.revision += 1
    writeJsonAtomic(this.file, this.db)
  }

  state(): { profile: Profile; db: VfsDb } {
    return { profile: this.profile, db: this.db }
  }

  node(id: string): VfsNode | undefined {
    return this.db.nodes.find((n) => n.id === id)
  }

  children(parentId: string | null, opts: { trashed?: boolean } = {}): VfsNode[] {
    const trashed = opts.trashed ?? false
    return this.db.nodes
      .filter((n) => n.parentId === parentId && n.trashed === trashed)
      .sort((a, b) => {
        if (a.kind !== b.kind) return a.kind === 'folder' ? -1 : 1
        return a.name.localeCompare(b.name, 'es', { sensitivity: 'base' })
      })
  }

  descendants(id: string): VfsNode[] {
    const out: VfsNode[] = []
    const walk = (parentId: string): void => {
      for (const child of this.db.nodes.filter((n) => n.parentId === parentId)) {
        out.push(child)
        if (child.kind === 'folder') walk(child.id)
      }
    }
    walk(id)
    return out
  }

  ancestors(id: string): VfsNode[] {
    const out: VfsNode[] = []
    let current = this.node(id)
    while (current?.parentId) {
      current = this.node(current.parentId)
      if (!current) break
      out.unshift(current)
    }
    return out
  }

  uniqueName(parentId: string | null, name: string, excludeId?: string): string {
    const base = sanitizeName(name)
    const siblings = this.db.nodes.filter(
      (n) => n.parentId === parentId && n.id !== excludeId && !n.trashed
    )
    const taken = new Set(siblings.map((n) => n.name.toLowerCase()))
    if (!taken.has(base.toLowerCase())) return base
    const dot = base.lastIndexOf('.')
    const stem = dot > 0 ? base.slice(0, dot) : base
    const ext = dot > 0 ? base.slice(dot) : ''
    let i = 1
    while (taken.has(`${stem} (${i})${ext}`.toLowerCase())) i += 1
    return `${stem} (${i})${ext}`
  }

  createFolder(parentId: string | null, name: string): VfsNode {
    if (parentId) {
      const parent = this.node(parentId)
      if (!parent || parent.kind !== 'folder') throw new Error('Carpeta destino no válida')
    }
    const now = Date.now()
    const node: VfsNode = {
      id: randomUUID(),
      parentId,
      kind: 'folder',
      name: this.uniqueName(parentId, name),
      size: 0,
      mime: 'folder',
      createdAt: now,
      updatedAt: now,
      starred: false,
      trashed: false
    }
    this.db.nodes.push(node)
    this.save()
    return node
  }

  addFile(
    parentId: string | null,
    input: { id?: string; name: string; size: number; mime: string; storage: StorageRef }
  ): VfsNode {
    if (parentId) {
      const parent = this.node(parentId)
      if (!parent || parent.kind !== 'folder') throw new Error('Carpeta destino no válida')
    }
    const now = Date.now()
    const node: VfsNode = {
      id: input.id ?? randomUUID(),
      parentId,
      kind: 'file',
      name: this.uniqueName(parentId, input.name),
      size: input.size,
      mime: input.mime,
      createdAt: now,
      updatedAt: now,
      starred: false,
      trashed: false,
      storage: input.storage
    }
    this.db.nodes.push(node)
    this.save()
    return node
  }

  upsertFile(
    parentId: string | null,
    input: { id: string; name: string; size: number; mime: string; storage: StorageRef }
  ): VfsNode {
    const existing = this.db.nodes.find((node) => node.id === input.id)
    if (!existing) return this.addFile(parentId, input)
    existing.parentId = parentId
    existing.name = input.name
    existing.size = input.size
    existing.mime = input.mime
    existing.storage = input.storage
    existing.updatedAt = Date.now()
    this.save()
    return existing
  }

  addManyFiles(
    inputs: Array<{
      id?: string
      name: string
      size: number
      mime: string
      createdAt?: number
      caption?: string
      storage: StorageRef
    }>
  ): number {
    const now = Date.now()
    const taken = new Set(
      this.db.nodes.filter((n) => n.parentId === null && !n.trashed).map((n) => n.name.toLowerCase())
    )
    let added = 0
    for (const input of inputs) {
      const createdAt = input.createdAt ?? now
      // No resucitar un nodo que el usuario ya borró definitivamente: si el
      // mensaje de Telegram sigue existiendo (borrado fallido o copia de
      // respaldo), su caption reutiliza el mismo id y el escaneo lo readmitía.
      if (input.id) {
        const deletedAt = this.db.tombstones?.[input.id]
        if (deletedAt !== undefined && createdAt <= deletedAt) continue
        if (this.db.nodes.some((node) => node.id === input.id)) continue
      }
      const base = sanitizeName(input.name)
      let name = base
      if (taken.has(name.toLowerCase())) {
        const dot = base.lastIndexOf('.')
        const stem = dot > 0 ? base.slice(0, dot) : base
        const ext = dot > 0 ? base.slice(dot) : ''
        let i = 1
        while (taken.has(`${stem} (${i})${ext}`.toLowerCase())) i += 1
        name = `${stem} (${i})${ext}`
      }
      taken.add(name.toLowerCase())
      this.db.nodes.push({
        id: input.id ?? randomUUID(),
        parentId: null,
        kind: 'file',
        name,
        size: input.size,
        mime: input.mime,
        createdAt,
        updatedAt: createdAt,
        caption: input.caption,
        starred: false,
        trashed: false,
        storage: input.storage
      })
      added += 1
    }
    if (added > 0) this.save()
    return added
  }

  moveTo(ids: string[], targetId: string | null): number {
    if (targetId) {
      const target = this.node(targetId)
      if (!target || target.kind !== 'folder') throw new Error('Solo puedes mover a una carpeta')
    }
    let moved = 0
    const now = Date.now()
    for (const id of ids) {
      const node = this.node(id)
      if (!node || node.trashed) continue
      if (id === targetId) continue
      if (node.parentId === targetId) continue
      if (targetId && this.descendants(id).some((d) => d.id === targetId)) {
        throw new Error('No puedes mover una carpeta dentro de sí misma')
      }
      node.parentId = targetId
      node.name = this.uniqueName(targetId, node.name, id)
      node.updatedAt = now
      moved += 1
    }
    if (moved > 0) this.save()
    return moved
  }

  rename(id: string, name: string): VfsNode {
    const node = this.node(id)
    if (!node) throw new Error('Elemento no encontrado')
    node.name = this.uniqueName(node.parentId, name, id)
    node.updatedAt = Date.now()
    this.save()
    return node
  }

  trash(ids: string[]): void {
    for (const id of ids) {
      const node = this.node(id)
      if (!node) continue
      node.trashed = true
      node.updatedAt = Date.now()
      for (const child of this.descendants(id)) {
        child.trashed = true
        child.updatedAt = Date.now()
      }
    }
    this.save()
  }

  restore(ids: string[]): void {
    for (const id of ids) {
      const node = this.node(id)
      if (!node) continue
      const parentMissing = node.parentId && !this.node(node.parentId)
      node.parentId = parentMissing ? null : node.parentId
      node.trashed = false
      node.updatedAt = Date.now()
      for (const child of this.descendants(id)) {
        child.trashed = false
        child.updatedAt = Date.now()
      }
    }
    this.save()
  }

  deleteForever(ids: string[]): VfsNode[] {
    const removed: VfsNode[] = []
    const removeSet = new Set<string>()
    for (const id of ids) {
      const node = this.node(id)
      if (!node) continue
      removeSet.add(id)
      for (const child of this.descendants(id)) removeSet.add(child.id)
    }
    this.db.nodes = this.db.nodes.filter((n) => {
      if (removeSet.has(n.id)) {
        removed.push(n)
        return false
      }
      return true
    })
    if (removed.length > 0) {
      const now = Date.now()
      this.db.tombstones = pruneTombstones(this.db.tombstones, now)
      for (const node of removed) {
        this.db.tombstones[node.id] = Math.max(this.db.tombstones[node.id] ?? 0, now)
      }
    }
    this.save()
    return removed
  }

  setStarred(id: string, starred: boolean): VfsNode {
    const node = this.node(id)
    if (!node) throw new Error('Elemento no encontrado')
    node.starred = starred
    node.updatedAt = Date.now()
    this.save()
    return node
  }

  /**
   * Marca una única carpeta como raíz del respaldo del PC (y limpia marcas
   * anteriores del PC). Las carpetas del respaldo del teléfono se respetan.
   */
  setBackupRoot(id: string | null, token?: string): boolean {
    let changed = false
    for (const node of this.db.nodes) {
      const androidOwned = node.backupOwner === 'android'
      const should = node.kind === 'folder' && node.id === id
      if (should) {
        const nextToken = token ?? node.backupToken
        if (!node.backup || node.backupToken !== nextToken || node.backupOwner !== 'pc') {
          node.backup = true
          node.backupToken = nextToken
          node.backupOwner = 'pc'
          node.updatedAt = Date.now()
          changed = true
        }
      } else if (!androidOwned && (node.backup || node.backupToken || node.backupOwner)) {
        node.backup = false
        node.backupToken = undefined
        node.backupOwner = undefined
        node.updatedAt = Date.now()
        changed = true
      }
    }
    if (changed) this.save()
    return changed
  }

  setBackupMeta(meta: VfsBackupMeta | null): boolean {
    const current = this.db.backup
    if (!meta && !current) return false
    if (meta && current && JSON.stringify(meta) === JSON.stringify(current)) return false
    this.db.backup = meta ?? undefined
    this.save()
    return true
  }

  /** El teléfono publica su respaldo SAF en un campo aparte para no pisar el del PC. */
  setAndroidBackupMeta(meta: VfsDb['androidBackup'] | null): boolean {
    const current = this.db.androidBackup
    if (!meta && !current) return false
    if (meta && current && JSON.stringify(meta) === JSON.stringify(current)) return false
    this.db.androidBackup = meta ?? undefined
    this.save()
    return true
  }

  /** Raíz del respaldo del teléfono, si está marcada y activa. */
  androidBackupRootId(): string | null {
    const meta = this.db.androidBackup
    if (!meta?.enabled) return null
    const id = meta.rootFolderId
    if (!id) return null
    const node = this.node(id)
    return node && node.kind === 'folder' && !node.trashed ? id : null
  }

  /**
   * Registra archivos del respaldo del teléfono borrados desde el PC para que
   * Android no los vuelva a subir mientras no cambien.
   */
  noteDeletedFromAndroidBackup(ids: string[]): boolean {
    const rootId = this.androidBackupRootId()
    const meta = this.db.androidBackup
    if (!rootId || !meta) return false
    const relPathOf = (node: VfsNode): string | null => {
      const parts: string[] = []
      let cursor: VfsNode | undefined = node
      const guard = new Set<string>()
      while (cursor && !guard.has(cursor.id)) {
        guard.add(cursor.id)
        if (cursor.id === rootId) return parts.length > 0 ? parts.join('/') : null
        parts.unshift(cursor.name)
        cursor = cursor.parentId ? this.node(cursor.parentId) : undefined
      }
      return null
    }
    const skipped: Record<string, BackupSkipEntry> = { ...(meta.skipped ?? {}) }
    let changed = false
    for (const id of ids) {
      if (id === rootId) continue
      const node = this.node(id)
      if (!node || !relPathOf(node)) continue
      for (const item of [node, ...this.descendants(id)]) {
        if (item.kind !== 'file') continue
        const rel = relPathOf(item)
        const sha256 = item.storage?.sha256
        if (!rel || !sha256) continue
        skipped[rel] = { size: item.size, mtimeMs: 0, sha256 }
        changed = true
      }
    }
    if (changed) {
      this.db.androidBackup = { ...meta, skipped, updatedAt: Date.now() }
      this.save()
    }
    return changed
  }

  /** Al restaurar desde la papelera, vuelve a gestionar esos archivos. */
  noteRestoredFromAndroidBackup(ids: string[]): boolean {
    const meta = this.db.androidBackup
    if (!meta?.skipped || Object.keys(meta.skipped).length === 0) return false
    const rootId = meta.rootFolderId
    if (!rootId) return false
    const relPathOf = (node: VfsNode): string | null => {
      const parts: string[] = []
      let cursor: VfsNode | undefined = node
      const guard = new Set<string>()
      while (cursor && !guard.has(cursor.id)) {
        guard.add(cursor.id)
        if (cursor.id === rootId) return parts.length > 0 ? parts.join('/') : null
        parts.unshift(cursor.name)
        cursor = cursor.parentId ? this.node(cursor.parentId) : undefined
      }
      return null
    }
    const skipped: Record<string, BackupSkipEntry> = { ...meta.skipped }
    let changed = false
    for (const id of ids) {
      const node = this.node(id)
      if (!node) continue
      for (const item of [node, ...this.descendants(id)]) {
        if (item.kind !== 'file') continue
        const rel = relPathOf(item)
        if (rel && skipped[rel]) {
          delete skipped[rel]
          changed = true
        }
      }
    }
    if (changed) {
      this.db.androidBackup = { ...meta, skipped, updatedAt: Date.now() }
      this.save()
    }
    return changed
  }

  setView(view: VfsSettings['view']): void {
    this.db.settings.view = view
    this.save()
  }

  setTheme(theme: VfsSettings['theme']): void {
    this.db.settings.theme = theme
    this.save()
  }

  setAccent(accent: AccentPalette): void {
    this.db.settings.accent = accent
    this.save()
  }

  patchSettings(patch: Partial<VfsSettings>): void {
    this.db.settings = { ...this.db.settings, ...patch }
    this.save()
  }

  setIndex(messageId: number | undefined): void {
    // El puntero al índice no es un cambio de la unidad: no debe incrementar
    // la revisión, o el PC quedaría siempre una revisión por delante del
    // índice que acaba de subir/leer y pisaría cambios del teléfono.
    const unchanged =
      this.db.index?.messageId === messageId &&
      this.db.index?.revision === this.db.revision &&
      this.syncedRevision === this.db.revision
    this.syncedRevision = this.db.revision
    if (unchanged) return
    this.db.index = { updatedAt: Date.now(), messageId, revision: this.db.revision }
    writeJsonAtomic(this.file, this.db)
  }

  /**
   * Fusiona un índice remoto más nuevo (o divergente) con los cambios locales
   * sin descartar ninguna carpeta/nodo de ninguno de los dos lados. Para un
   * mismo nodo gana el que tenga `updatedAt` más reciente.
   */
  mergeFromRemote(remote: Partial<VfsDb>): void {
    const merged = new Map<string, VfsNode>()
    for (const node of remote.nodes ?? []) merged.set(node.id, node)
    for (const node of this.db.nodes) {
      const other = merged.get(node.id)
      if (!other || (node.updatedAt ?? 0) >= (other.updatedAt ?? 0)) merged.set(node.id, node)
    }
    const tombstones = mergeTombstones(this.db.tombstones, remote.tombstones)
    this.db.tombstones = tombstones
    this.db.nodes = applyTombstones([...merged.values()], tombstones)
    this.db.backup = this.db.backup ?? remote.backup
    this.db.androidBackup = mergeAndroidBackupMeta(this.db.androidBackup, remote.androidBackup)
    this.db.revision = Math.max(this.db.revision, remote.revision ?? 0)
    // save() incrementa la revisión: el resultado queda por delante del remoto.
    this.save()
  }

  fixImageMimes(guess: (name: string) => string): number {
    let changed = 0
    for (const node of this.db.nodes) {
      if (node.kind !== 'file') continue
      if (node.mime && node.mime !== 'application/octet-stream') continue
      const mime = guess(node.name)
      if (mime !== 'application/octet-stream') {
        node.mime = mime
        changed += 1
      }
    }
    if (changed > 0) this.save()
    return changed
  }

  applyMessageDates(dates: Map<number, number>): number {
    let changed = 0
    for (const node of this.db.nodes) {
      const messageId = node.storage?.messageId
      if (!messageId) continue
      const date = dates.get(messageId)
      if (!date || date <= 0) continue
      if (node.createdAt !== date) {
        node.createdAt = date
        node.updatedAt = date
        changed += 1
      }
    }
    if (changed > 0) this.save()
    return changed
  }

  /**
   * IDs de mensajes cuyo caption ya se comprobó en Telegram y no aportó texto
   * buscable (p. ej. los captions internos `TGPLUSDRIVE|...`). Vive en un
   * archivo local del perfil para no ensuciar la VFS ni el índice compartido
   * con Android; así el backfill no repite la consulta en cada arranque.
   */
  captionChecked(): Set<number> {
    if (!this.captionCheckedIds) {
      const loaded = readJson<{ checked?: unknown } | null>(this.captionCheckedFile, null)
      const list = Array.isArray(loaded?.checked) ? (loaded!.checked as unknown[]) : []
      this.captionCheckedIds = new Set(
        list.filter((id): id is number => typeof id === 'number' && Number.isFinite(id))
      )
    }
    return this.captionCheckedIds
  }

  /** Marca como comprobados los captions de esos mensajes (no modifica la VFS). */
  markCaptionsChecked(messageIds: number[]): void {
    if (messageIds.length === 0) return
    const checked = this.captionChecked()
    let changed = false
    for (const id of messageIds) {
      if (!checked.has(id)) {
        checked.add(id)
        changed = true
      }
    }
    const live = new Set<number>()
    for (const node of this.db.nodes) {
      if (node.storage?.messageId) live.add(node.storage.messageId)
      for (const part of node.storage?.parts ?? []) live.add(part.messageId)
    }
    const kept = [...checked].filter((id) => live.has(id))
    if (kept.length !== checked.size) {
      this.captionCheckedIds = new Set(kept)
      changed = true
    }
    if (changed) {
      writeJsonAtomic(this.captionCheckedFile, { version: 1, checked: kept })
    }
  }

  /** Guarda la descripción (caption) de Telegram en los nodos indicados. */
  applyCaptions(captions: Map<number, string>): number {
    let changed = 0
    for (const node of this.db.nodes) {
      const messageId = node.storage?.messageId
      if (!messageId) continue
      const raw = captions.get(messageId)
      if (raw === undefined) continue
      const caption = cleanCaption(raw)
      if (!caption) continue
      if (node.caption !== caption) {
        node.caption = caption
        changed += 1
      }
    }
    if (changed > 0) this.save()
    return changed
  }

  replaceFromRemote(remote: Partial<VfsDb>): void {
    // Un borrado local nunca debe perderse al adoptar un índice remoto: si el
    // otro dispositivo aún traía el nodo, la lápida lo descarta.
    const tombstones = mergeTombstones(this.db.tombstones, remote.tombstones)
    this.db.tombstones = tombstones
    this.db.nodes = applyTombstones(remote.nodes ?? [], tombstones)
    this.db.settings = { ...defaultDb().settings, ...(remote.settings || {}) }
    this.db.backup = remote.backup
    this.db.androidBackup = remote.androidBackup
    this.db.revision = remote.revision ?? 0
    this.syncedRevision = this.db.revision
    this.db.index = { updatedAt: Date.now(), revision: this.db.revision }
    writeJsonAtomic(this.file, this.db)
  }

  usedBytes(): number {
    return this.db.nodes
      .filter((n) => n.kind === 'file' && !n.trashed)
      .reduce((acc, n) => acc + n.size, 0)
  }
}
