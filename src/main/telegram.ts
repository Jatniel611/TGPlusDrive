import { app } from 'electron'
import { existsSync, rmSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import bigInt from 'big-integer'
import QRCode from 'qrcode'
import { Api, TelegramClient } from 'telegram'
import { NewMessage, Raw } from 'telegram/events'
import type { NewMessageEvent } from 'telegram/events'
import { StringSession } from 'telegram/sessions'
import type { AuthMethod, AuthState, Profile, ScanProgress, VfsDb } from '@shared/types'
import { loadSession, saveAppCredentials, saveSession, upsertProfile } from './profiles'
import type { DriveStore } from './store'

const INDEX_TOKEN = 'TGPlusDrive Index'
const INDEX_JSON = 'tgplusdrive-index.json'

type AuthField = 'phone' | 'code' | 'password'

let pendingAuth: Partial<Record<AuthField, (value: string) => void>> = {}
let loginClient: TelegramClient | null = null
let loginCancelled = false

const clientOptions = {
  connectionRetries: 8,
  useWSS: false,
  autoReconnect: true,
  maxConcurrentDownloads: 4,
  deviceModel: 'TGPlusDrive',
  systemVersion: 'Windows',
  appVersion: '0.1.0',
  langCode: 'es'
}

export function provideAuth(field: AuthField, value: string): boolean {
  const resolver = pendingAuth[field]
  if (!resolver) return false
  pendingAuth[field] = undefined
  resolver(value)
  return true
}

export async function cancelLogin(): Promise<void> {
  loginCancelled = true
  const pending = pendingAuth
  pendingAuth = {}
  pending.phone?.('')
  pending.code?.('')
  pending.password?.('')
  const client = loginClient
  loginClient = null
  try {
    await client?.disconnect()
  } catch {
    /* ignore */
  }
}

export interface LoginResult {
  client: TelegramClient
  profile: Profile
}

async function finishLogin(
  client: TelegramClient,
  session: StringSession,
  apiId: number,
  apiHash: string,
  emit: (state: AuthState) => void
): Promise<LoginResult | null> {
  pendingAuth = {}
  const me = await client.getMe()
  const fullName = [me.firstName, me.lastName].filter(Boolean).join(' ').trim()
  const displayName = fullName || me.username || 'Mi cuenta de Telegram'
  const profile = upsertProfile({
    id: me.id.toString(),
    name: displayName,
    provider: 'telegram',
    apiId,
    apiHash
  })
  saveSession(profile.id, session.save())
  saveAppCredentials({ apiId, apiHash })
  loginClient = null
  emit({ step: 'ready', profile })
  return { client, profile }
}

function handleLoginError(
  client: TelegramClient,
  err: unknown,
  emit: (state: AuthState) => void
): null {
  pendingAuth = {}
  loginClient = null
  void client.disconnect().catch(() => undefined)
  const message = err instanceof Error ? err.message : String(err)
  if (loginCancelled) {
    emit({ step: 'idle' })
    return null
  }
  emit({ step: 'error', error: message })
  return null
}

export async function startTelegramLogin(
  creds: { apiId: string; apiHash: string },
  method: AuthMethod,
  emit: (state: AuthState) => void
): Promise<LoginResult | null> {
  const apiId = Number(creds.apiId)
  const apiHash = creds.apiHash.trim()
  if (!Number.isFinite(apiId) || apiId <= 0) throw new Error('api_id inválido')
  if (!/^[0-9a-f]{32}$/i.test(apiHash)) {
    throw new Error('api_hash inválido: debe tener 32 caracteres hexadecimales')
  }

  loginCancelled = false
  const session = new StringSession('')
  const client = new TelegramClient(session, apiId, apiHash, clientOptions)
  loginClient = client

  emit({ step: 'connecting', method })

  try {
    await client.connect()
  } catch (err) {
    return handleLoginError(client, err, emit)
  }

  if (method === 'qr' || method === 'desktop') {
    const isDesktop = method === 'desktop'
    try {
      await client.signInUserWithQrCode(
        { apiId, apiHash },
        {
          qrCode: async (qr) => {
            if (loginCancelled) return
            const token = `tg://login?token=${qr.token.toString('base64url')}`
            const dataUrl = await QRCode.toDataURL(token, {
              margin: 1,
              width: 320,
              errorCorrectionLevel: 'M'
            })
            if (isDesktop) {
              // IMPORTANTE: Telegram Desktop NO puede autorizar un inicio de sesión
              // por enlace. Su handler local solo acepta tg://login?code=<num>, no
              // el token del QR (comprobado en el código de tdesktop). Abrir el
              // enlace solo provoca el aviso de "versión no actualizada", así que
              // mostramos el QR para escanear desde el móvil, que es la vía válida.
              emit({ step: 'qr', qrDataUrl: dataUrl, method: 'desktop' })
              return
            }
            emit({ step: 'qr', qrDataUrl: dataUrl, method: 'qr' })
          },
          password: async (hint?: string) => {
            emit({ step: 'password', error: hint, method: isDesktop ? 'desktop' : 'qr' })
            return new Promise<string>((resolve) => {
              pendingAuth.password = resolve
            })
          },
          onError: async (err) => {
            if (loginCancelled) return true
            emit({ step: 'error', error: err.message, method: isDesktop ? 'desktop' : 'qr' })
            return false
          }
        }
      )
      return await finishLogin(client, session, apiId, apiHash, emit)
    } catch (err) {
      return handleLoginError(client, err, emit)
    }
  }

  try {
    await client.start({
      phoneNumber: async () => {
        emit({ step: 'phone', method: 'phone' })
        return new Promise<string>((resolve) => {
          pendingAuth.phone = resolve
        })
      },
      phoneCode: async () => {
        emit({ step: 'code', method: 'phone' })
        return new Promise<string>((resolve) => {
          pendingAuth.code = resolve
        })
      },
      password: async (hint?: string) => {
        emit({ step: 'password', error: hint, method: 'phone' })
        return new Promise<string>((resolve) => {
          pendingAuth.password = resolve
        })
      },
      onError: (err) => {
        if (!loginCancelled) emit({ step: 'error', error: err.message, method: 'phone' })
      }
    })
  } catch (err) {
    return handleLoginError(client, err, emit)
  }

  return finishLogin(client, session, apiId, apiHash, emit)
}

export async function connectTelegram(profile: Profile): Promise<TelegramClient> {
  if (!profile.apiId || !profile.apiHash) {
    throw new Error('Este perfil no tiene credenciales API guardadas')
  }
  const sessionString = loadSession(profile.id)
  if (!sessionString) throw new Error('No hay sesión guardada para este perfil')

  const client = new TelegramClient(
    new StringSession(sessionString),
    profile.apiId,
    profile.apiHash,
    clientOptions
  )
  await client.connect()
  if (!(await client.checkAuthorization())) {
    await client.disconnect()
    throw new Error('La sesión expiró. Vuelve a iniciar sesión con Telegram.')
  }
  return client
}

export async function disconnect(client: TelegramClient | null): Promise<void> {
  if (!client) return
  try {
    await client.disconnect()
  } catch {
    /* ignore */
  }
}

export type UploadProgressCallback = ((progress: number) => void) & {
  isCanceled?: boolean
}

export async function uploadToSaved(
  client: TelegramClient,
  filePath: string,
  caption: string,
  onProgress?: UploadProgressCallback
): Promise<Api.Message> {
  return client.sendFile('me', {
    file: filePath,
    caption,
    forceDocument: true,
    workers: 16,
    progressCallback: onProgress
  })
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

function floodWaitSeconds(err: unknown): number {
  const value = (err as { seconds?: unknown })?.seconds
  return typeof value === 'number' && Number.isFinite(value) ? value : 0
}

export async function uploadToSavedWithRetry(
  client: TelegramClient,
  filePath: string,
  caption: string,
  onProgress?: UploadProgressCallback,
  isCancelled?: () => boolean,
  attempts = 5
): Promise<Api.Message> {
  let lastError: unknown = null
  for (let attempt = 1; attempt <= attempts; attempt += 1) {
    if (isCancelled?.() || onProgress?.isCanceled) throw new Error('Cancelado')
    try {
      return await uploadToSaved(client, filePath, caption, onProgress)
    } catch (err) {
      lastError = err
      const message = err instanceof Error ? err.message : String(err)
      if (message.includes('USER_CANCELED') || isCancelled?.()) {
        throw new Error('Cancelado')
      }
      if (attempt >= attempts) break
      const flood = floodWaitSeconds(err)
      const waitMs =
        flood > 0 ? flood * 1000 + 1500 : Math.min(30000, 1000 * 2 ** (attempt - 1))
      await sleep(waitMs)
    }
  }
  throw lastError instanceof Error ? lastError : new Error(String(lastError))
}

export async function recoverUploadParts(
  client: TelegramClient,
  nodeId: string
): Promise<Array<{ messageId: number; fileId?: string; size: number; offset: number; index: number }>> {
  const found = new Map<
    number,
    { messageId: number; fileId?: string; size: number; offset: number; index: number }
  >()
  try {
    const messages = await client.getMessages('me', { search: nodeId, limit: 500 })
    for (const message of messages) {
      const caption = message?.message ?? ''
      if (!caption.includes(nodeId) || !caption.includes('|PART|')) continue
      if ((message.message ?? '').startsWith('TGPLUSDRIVE-TOOL|')) continue
      const match =
        /^TGPLUSDRIVE\|([0-9a-fA-F-]{36})\|(.+?)\|PART\|(\d+)\|(\d+)\|(\d+)\|(\d+)$/.exec(
          caption
        )
      if (!match || match[1] !== nodeId) continue
      const index = Number(match[3])
      const part = {
        messageId: message.id,
        fileId: message.document?.id?.toString(),
        size: Number(match[6]),
        offset: Number(match[5]),
        index
      }
      const existing = found.get(index)
      if (!existing || message.id < existing.messageId) found.set(index, part)
    }
  } catch {
    /* ignore recovery errors */
  }
  return [...found.values()]
}

export async function getAccountLimits(
  client: TelegramClient
): Promise<{ premium: boolean; maxBytes: number }> {
  let premium = false
  try {
    const me = await client.getMe()
    premium = Boolean((me as { premium?: boolean }).premium)
  } catch {
    /* ignore */
  }
  return { premium, maxBytes: premium ? 4 * 1024 * 1024 * 1024 : 2 * 1024 * 1024 * 1024 }
}

const UPLOAD_UNIT = 512 * 1024
const MAX_SAFE_PART_BYTES = 1536 * 1024 * 1024
const MIN_PART_BYTES = 64 * 1024 * 1024

/**
 * Telegram acepta como máximo 4000 fragmentos por archivo en una sola subida
 * (`upload.saveBigFilePart`, índices 0..3999) y GramJS usa fragmentos de
 * 512 KiB para archivos grandes. Eso fija un techo real de 2000 MiB: un archivo
 * de 1.96 GB "cabe" en los 2 GB del plan gratuito, pero genera 4034 fragmentos
 * y Telegram lo rechaza. Se reserva un margen de 8 MiB (16 fragmentos).
 */
const MAX_SINGLE_UPLOAD_BYTES = 4000 * UPLOAD_UNIT - 8 * 1024 * 1024

/**
 * Peso máximo que se puede subir en un solo mensaje. Por encima hay que dividir
 * en partes, aunque sea inferior al límite del plan (2 GB / 4 GB).
 */
export function splitThresholdBytes(maxBytes: number): number {
  const ceiling = Math.min(maxBytes, MAX_SINGLE_UPLOAD_BYTES)
  return Math.floor(ceiling / UPLOAD_UNIT) * UPLOAD_UNIT
}

export function partSafeBytes(maxBytes: number): number {
  const margin = 64 * 1024 * 1024
  const ceiling = Math.min(maxBytes - margin, MAX_SAFE_PART_BYTES)
  const aligned = Math.floor(ceiling / UPLOAD_UNIT) * UPLOAD_UNIT
  return Math.max(MIN_PART_BYTES, aligned)
}

const messageCache = new Map<number, Api.Message>()
const messageInFlight = new Map<number, Promise<Api.Message>>()
const MESSAGE_CACHE_LIMIT = 4000

function cacheMessage(message: Api.Message | undefined): void {
  if (!message || !message.media) return
  if (messageCache.has(message.id)) messageCache.delete(message.id)
  messageCache.set(message.id, message)
  if (messageCache.size > MESSAGE_CACHE_LIMIT) {
    const oldest = messageCache.keys().next().value
    if (oldest !== undefined) messageCache.delete(oldest)
  }
}

/**
 * Actividad interactiva del usuario (descargas, streams, miniaturas). El
 * backfill de captions en segundo plano la consulta para ceder la conexión
 * MTProto y no retrasar la primera apertura de un archivo.
 */
let interactiveDepth = 0
let lastInteractiveAt = 0

function touchInteractive(): void {
  lastInteractiveAt = Date.now()
}

async function withInteractive<T>(fn: () => Promise<T>): Promise<T> {
  interactiveDepth += 1
  touchInteractive()
  try {
    return await fn()
  } finally {
    interactiveDepth -= 1
    touchInteractive()
  }
}

/** true si hay una descarga/stream en curso o acaba de terminar. */
export function isTelegramInteractive(): boolean {
  return interactiveDepth > 0 || Date.now() - lastInteractiveAt < 1500
}

/** Resuelve y cachea el mensaje antes de que mpv pida el primer rango. */
export async function warmMessage(client: TelegramClient, messageId: number): Promise<void> {
  try {
    await getMessageMedia(client, messageId)
  } catch {
    /* ignore */
  }
}

async function getMessageMedia(
  client: TelegramClient,
  messageId: number
): Promise<Api.Message> {
  const cached = messageCache.get(messageId)
  if (cached?.media) return cached
  // Deduplicar: mpv lanza varios Range en paralelo y sin esto se piden varios
  // getMessages iguales, lo que dispara FLOOD_WAIT (causa del arranque lento).
  const inFlight = messageInFlight.get(messageId)
  if (inFlight) return inFlight
  const job = withInteractive(async () => {
    const messages = await client.getMessages('me', { ids: [messageId] })
    const message = messages[0]
    if (!message || !message.media) {
      throw new Error('El archivo ya no existe en Mensajes guardados')
    }
    cacheMessage(message)
    return message
  }).finally(() => messageInFlight.delete(messageId))
  messageInFlight.set(messageId, job)
  return job
}

/** Descargas en paralelo: varios rangos a la vez aceleran mucho la velocidad. */
const DOWNLOAD_WORKERS = 4

function messageSizeOf(message: Api.Message): number {
  const doc = message.document
  if (doc?.size) return Number(doc.size)
  const photo = message.photo as { size?: number } | undefined
  return Number(photo?.size ?? 0)
}

/**
 * Descarga `length` bytes del mensaje `messageId` empezando en `mediaStart`
 * (offset DENTRO de ese mensaje) y los escribe en el archivo a partir de
 * `fileOffset`. Son distintos cuando el archivo está dividido en partes: cada
 * parte es un documento que empieza en 0, pero se escribe en su posición real
 * del archivo final.
 */
async function downloadToFile(
  client: TelegramClient,
  messageId: number,
  handle: import('node:fs/promises').FileHandle,
  fileOffset: number,
  length: number,
  onBytes: (bytes: number) => void,
  mediaStart = 0
): Promise<void> {
  if (length <= 0) return
  const ALIGN = 4096
  const workers = Math.max(1, Math.min(DOWNLOAD_WORKERS, Math.ceil(length / (4 * 1024 * 1024))))
  // Segmento alineado a 4096 y sin salir del tamaño real del mensaje.
  const rawSegment = Math.ceil(length / workers)
  const segment = Math.max(ALIGN, Math.ceil(rawSegment / ALIGN) * ALIGN)
  const tasks: Promise<void>[] = []
  for (let i = 0; i < workers; i += 1) {
    const localStart = mediaStart + i * segment
    if (localStart >= mediaStart + length) break
    const localEnd = Math.min(mediaStart + length - 1, localStart + segment - 1)
    if (localEnd < localStart) break
    const writeAt = fileOffset + (localStart - mediaStart)
    tasks.push(
      (async () => {
        let position = writeAt
        for await (const chunk of streamSavedMedia(client, messageId, localStart, localEnd)) {
          await handle.write(chunk, 0, chunk.length, position)
          position += chunk.length
          onBytes(chunk.length)
        }
      })()
    )
  }
  await Promise.all(tasks)
}

export async function downloadFromSaved(
  client: TelegramClient,
  messageId: number,
  dest: string,
  onProgress?: (progress: number) => void
): Promise<void> {
  const message = await getMessageMedia(client, messageId)
  const total = messageSizeOf(message)

  const fs = await import('node:fs/promises')
  const handle = await fs.open(dest, 'w')
  let written = 0
  try {
    if (total <= 0) {
      await client.downloadMedia(message, { outputFile: dest })
      return
    }
    await downloadToFile(client, messageId, handle, 0, total, (bytes) => {
      written += bytes
      onProgress?.(total > 0 ? Math.min(1, written / total) : 0)
    })
  } finally {
    await handle.close()
  }
}

export async function downloadParts(
  client: TelegramClient,
  parts: Array<{ messageId: number; size: number }>,
  dest: string,
  onProgress?: (progress: number) => void
): Promise<void> {
  const total = parts.reduce((sum, part) => sum + part.size, 0)
  const fs = await import('node:fs/promises')
  const handle = await fs.open(dest, 'w')
  let written = 0
  try {
    const onBytes = (bytes: number): void => {
      written += bytes
      onProgress?.(total > 0 ? Math.min(1, written / total) : 0)
    }
    // Las partes ya son independientes: descargarlas en paralelo multiplica la
    // velocidad. OJO: cada parte es un documento propio que empieza en offset 0;
    // el offset dentro del mensaje es 0, y el offset global es solo para escribir.
    const concurrency = Math.min(DOWNLOAD_WORKERS, parts.length)
    const offsets: number[] = []
    let running = 0
    for (const part of parts) {
      offsets.push(running)
      running += part.size
    }
    let cursor = 0
    const worker = async (): Promise<void> => {
      while (cursor < parts.length) {
        const index = cursor
        cursor += 1
        const part = parts[index]
        if (!part || part.size <= 0) continue
        await downloadToFile(
          client,
          part.messageId,
          handle,
          offsets[index],
          part.size,
          onBytes,
          0
        )
      }
    }
    await Promise.all(Array.from({ length: concurrency }, worker))
  } finally {
    await handle.close()
  }
}

export async function* streamSavedMedia(
  client: TelegramClient,
  messageId: number,
  start: number,
  end: number
): AsyncGenerator<Buffer> {
  const remaining = end - start + 1
  if (remaining <= 0) return

  interactiveDepth += 1
  touchInteractive()
  try {
    const message = await getMessageMedia(client, messageId)

    // Telegram exige que el offset de upload.getFile sea múltiplo de 4096;
    // si no, responde 400 OFFSET_INVALID. Alineamos hacia abajo y descartamos
    // los bytes sobrantes del principio.
    const ALIGN = 4096
    const alignedStart = Math.floor(start / ALIGN) * ALIGN
    const skip = start - alignedStart

    const requestSize = 512 * 1024
    let produced = -skip
    let sent = 0

    for await (const chunk of client.iterDownload({
      file: message.media,
      offset: bigInt(alignedStart),
      requestSize,
      chunkSize: requestSize
    })) {
      if (!chunk || chunk.length === 0) break
      touchInteractive()
      let buffer = chunk as Buffer
      if (produced < 0) {
        const drop = Math.min(-produced, buffer.length)
        buffer = buffer.subarray(drop)
        produced += drop
        if (buffer.length === 0) continue
      }
      if (sent + buffer.length > remaining) {
        buffer = buffer.subarray(0, remaining - sent)
      }
      if (buffer.length > 0) {
        produced += buffer.length
        sent += buffer.length
        yield buffer
      }
      if (sent >= remaining) break
    }
  } finally {
    interactiveDepth -= 1
    touchInteractive()
  }
}

export async function* streamParts(
  client: TelegramClient,
  parts: Array<{ messageId: number; size: number; offset: number }>,
  start: number,
  end: number
): AsyncGenerator<Buffer> {
  if (end < start) return
  for (const part of parts) {
    const partStart = part.offset
    const partEnd = part.offset + part.size - 1
    if (partEnd < start) continue
    if (partStart > end) break
    const sliceStart = Math.max(start, partStart) - partStart
    const sliceEnd = Math.min(end, partEnd) - partStart
    for await (const chunk of streamSavedMedia(client, part.messageId, sliceStart, sliceEnd)) {
      yield chunk
    }
  }
}

function thumbSizeOf(thumb: { size?: number; sizes?: number[] } | undefined): number {
  if (!thumb) return 0
  if (typeof thumb.size === 'number') return thumb.size
  if (Array.isArray(thumb.sizes) && thumb.sizes.length > 0) return Math.max(...thumb.sizes)
  return 0
}

function pickThumb(media: {
  document?: { thumbs?: unknown[] } | null
  photo?: { sizes?: unknown[] } | null
}): unknown | undefined {
  const list = (media.document?.thumbs ?? media.photo?.sizes ?? []) as Array<{
    className?: string
    size?: number
    sizes?: number[]
  }>
  const usable = list.filter((item) => item && item.className !== 'PhotoPathSize')
  if (usable.length === 0) return undefined
  const sized = usable
    .filter((item) => thumbSizeOf(item) > 0)
    .sort((a, b) => thumbSizeOf(a) - thumbSizeOf(b))
  const target =
    [...sized].reverse().find((item) => thumbSizeOf(item) <= 400 * 1024) ??
    sized[0] ??
    usable[0]
  return target
}

export async function downloadThumbnail(
  client: TelegramClient,
  messageId: number
): Promise<Buffer | null> {
  return withInteractive(async () => {
    const messages = await client.getMessages('me', { ids: [messageId] })
    const message = messages[0]
    if (!message || !message.media) return null
    const thumb = pickThumb(message.media as never)
    if (!thumb) return null
    const buffer = await client.downloadMedia(message, { thumb: thumb as never })
    return Buffer.isBuffer(buffer) ? buffer : null
  })
}

function extensionForMime(mime?: string): string {
  if (!mime) return ''
  const map: Record<string, string> = {
    'image/jpeg': '.jpg',
    'image/png': '.png',
    'image/webp': '.webp',
    'video/mp4': '.mp4',
    'audio/mpeg': '.mp3',
    'application/pdf': '.pdf'
  }
  if (map[mime]) return map[mime]
  const sub = mime.split('/')[1]
  return sub ? `.${sub}` : ''
}

function documentFileName(document: {
  id?: { toString(): string }
  mimeType?: string
  attributes?: Array<{ fileName?: string }>
}): string {
  const attributes = document.attributes ?? []
  const named = attributes.find((attribute) => Boolean(attribute?.fileName))
  if (named?.fileName) return named.fileName
  return `${document.id?.toString() ?? 'archivo'}${extensionForMime(document.mimeType)}`
}

function photoFileName(message: { id: number; date?: number }): string {
  const date = new Date(message.date ? message.date * 1000 : Date.now())
  const stamp = date.toISOString().slice(0, 19).replace(/[:T]/g, '-')
  return `foto_${stamp}_${message.id}.jpg`
}

function photoSizeValue(photo: { sizes?: unknown[] }): number {
  let max = 0
  for (const size of (photo.sizes ?? []) as Array<{ size?: number; sizes?: number[] }>) {
    const value = thumbSizeOf(size)
    if (value > max) max = value
  }
  return max
}

/**
 * Texto de la descripción que merece la pena indexar para buscar. Descarta los
 * captions internos de la app (`TGPLUSDRIVE|...`), el índice y la herramienta.
 */
function searchableCaption(raw: string): string | undefined {
  const text = (raw ?? '').trim()
  if (!text) return undefined
  if (text.startsWith('TGPLUSDRIVE')) return undefined
  if (text.startsWith(INDEX_TOKEN)) return undefined
  return text.slice(0, 500)
}

interface ScannedMediaItem {
  id?: string
  name: string
  size: number
  mime: string
  createdAt?: number
  caption?: string
  storage: {
    provider: 'telegram'
    messageId: number
    fileId?: string
    parts?: Array<{ messageId: number; fileId?: string; size: number; offset: number }>
    partsComplete?: boolean
  }
}

interface ScannedPartGroup {
  name: string
  mime: string
  totalParts: number
  totalSize: number
  createdAt?: number
  caption?: string
  parts: Array<{ messageId: number; fileId?: string; size: number; offset: number; index: number }>
}

function knownMessageIdsOf(store: DriveStore): Set<number> {
  const known = new Set<number>()
  for (const node of store.db.nodes) {
    if (node.storage?.messageId) known.add(node.storage.messageId)
    for (const part of node.storage?.parts ?? []) known.add(part.messageId)
  }
  return known
}

/**
 * Adjunto real de un mensaje (foto o documento). No usar `message.photo` /
 * `message.document` directamente: en GramJS esos getters también devuelven la
 * foto/documento de la vista previa de un enlace (`webPreview`), lo que hacía
 * que un mensaje de texto con link se indexara como imagen y luego la
 * reconciliación lo retirara, en un bucle de parpadeo.
 */
function realAttachmentOf(
  message: Api.Message | undefined
): { photo?: Api.Photo; document?: Api.Document } | null {
  const media = message?.media
  if (media instanceof Api.MessageMediaPhoto) {
    return media.photo instanceof Api.Photo ? { photo: media.photo } : null
  }
  if (media instanceof Api.MessageMediaDocument) {
    return media.document instanceof Api.Document ? { document: media.document } : null
  }
  return null
}

function collectSavedMediaMessage(
  message: Api.Message,
  known: Set<number>,
  batch: ScannedMediaItem[],
  partGroups: Map<string, ScannedPartGroup>
): void {
  const attachment = realAttachmentOf(message)
  if (!attachment) return
  const document = attachment.document
  const photo = attachment.photo

  const caption = message.message ?? ''
  if (caption.startsWith(INDEX_TOKEN)) return
  if (caption.startsWith('TGPLUSDRIVE-TOOL|')) return

  const name = document ? documentFileName(document as never) : photoFileName(message)
  if (name === INDEX_JSON) return
  if (name === 'Recuperar TGPlusDrive.html') return

  const size = document ? Number(document.size ?? 0) : photoSizeValue(photo as never)
  const mime = document?.mimeType || 'image/jpeg'
  const idMatch = /^TGPLUSDRIVE\|([0-9a-fA-F-]{36})\|/.exec(caption)
  const partMatch =
    /^TGPLUSDRIVE\|([0-9a-fA-F-]{36})\|(.+?)\|PART\|(\d+)\|(\d+)\|(\d+)\|(\d+)$/.exec(caption)

  if (partMatch) {
    const groupKey = partMatch[1]
    const group = partGroups.get(groupKey) ?? {
      name: partMatch[2],
      mime,
      totalParts: Number(partMatch[4]),
      totalSize: 0,
      createdAt: message.date ? message.date * 1000 : undefined,
      caption: searchableCaption(caption),
      parts: []
    }
    group.parts.push({
      messageId: message.id,
      fileId: document?.id?.toString(),
      size: Number(partMatch[6]),
      offset: Number(partMatch[5]),
      index: Number(partMatch[3])
    })
    partGroups.set(groupKey, group)
    known.add(message.id)
    return
  }

  if (/\.part-\d{12}$/i.test(name)) return

  batch.push({
    id: idMatch?.[1],
    name,
    size,
    mime,
    createdAt: message.date ? message.date * 1000 : undefined,
    caption: searchableCaption(caption),
    storage: {
      provider: 'telegram',
      messageId: message.id,
      fileId: document?.id?.toString()
    }
  })
  known.add(message.id)
}

function finalizeScannedParts(
  partGroups: Map<string, ScannedPartGroup>,
  batch: ScannedMediaItem[]
): void {
  for (const [groupKey, group] of partGroups) {
    const parts = [...group.parts].sort((a, b) => a.index - b.index)
    if (parts.length === 0) continue
    const totalSize = parts.reduce((sum, part) => sum + part.size, 0)
    batch.push({
      id: groupKey,
      name: group.name,
      size: totalSize,
      mime: group.mime,
      createdAt: group.createdAt,
      caption: group.caption,
      storage: {
        provider: 'telegram',
        messageId: parts[0].messageId,
        fileId: parts[0].fileId,
        parts: parts.map((part) => ({
          messageId: part.messageId,
          fileId: part.fileId,
          size: part.size,
          offset: part.offset
        })),
        partsComplete: parts.length >= group.totalParts
      }
    })
  }
}

export async function scanSavedMessages(
  client: TelegramClient,
  store: DriveStore,
  onProgress: (progress: ScanProgress) => void
): Promise<{ scanned: number; added: number }> {
  const known = knownMessageIdsOf(store)

  const filters: Array<[string, unknown]> = [
    ['documentos', new Api.InputMessagesFilterDocument()],
    ['fotos', new Api.InputMessagesFilterPhotos()],
    ['videos', new Api.InputMessagesFilterVideo()],
    ['audio', new Api.InputMessagesFilterMusic()]
  ]

  const seen = new Set<number>()
  const batch: ScannedMediaItem[] = []
  const partGroups = new Map<string, ScannedPartGroup>()
  let scanned = 0

  for (const [label, filter] of filters) {
    try {
      for await (const message of client.iterMessages('me', {
        filter: filter as never,
        limit: 10000
      })) {
        if (!message || !message.media) continue
        if (seen.has(message.id)) continue
        seen.add(message.id)
        scanned += 1
        if (scanned % 20 === 0) {
          onProgress({ phase: 'scanning', scanned, added: batch.length, filter: label })
        }
        if (known.has(message.id)) continue
        // Mensaje interno de la propia app cuyo nodo ya tiene lápida (el
        // borrado en Telegram falló en su momento): eliminarlo de verdad en
        // vez de volver a indexarlo o dejarlo como fantasma.
        const caption = (message.message ?? '').trimStart()
        const captionId = /^TGPLUSDRIVE\|([0-9a-fA-F-]{36})\|/.exec(caption)?.[1]
        const deletedAt = captionId ? store.db.tombstones?.[captionId] : undefined
        const createdMs = typeof message.date === 'number' ? message.date * 1000 : 0
        if (deletedAt !== undefined && (createdMs <= 0 || createdMs <= deletedAt)) {
          await deleteFromSaved(client, message.id)
          continue
        }
        collectSavedMediaMessage(message, known, batch, partGroups)
      }
    } catch (err) {
      onProgress({
        phase: 'scanning',
        scanned,
        added: batch.length,
        filter: label,
        error: err instanceof Error ? err.message : String(err)
      })
    }
  }

  finalizeScannedParts(partGroups, batch)

  const added = batch.length > 0 ? store.addManyFiles(batch) : 0
  onProgress({ phase: 'done', scanned, added })
  return { scanned, added }
}

/**
 * Comprobación rápida de los mensajes más recientes de Mensajes guardados
 * (una sola petición, ~0,2 s). Se usa cuando llega un archivo nuevo enviado
 * directamente desde la app de Telegram para reflejarlo en la app al instante
 * sin recorrer todos los filtros del historial.
 */
export async function scanRecentSavedMessages(
  client: TelegramClient,
  store: DriveStore,
  limit = 50
): Promise<{ scanned: number; added: number }> {
  const known = knownMessageIdsOf(store)
  const messages = await client.getMessages('me', { limit })
  const seen = new Set<number>()
  const batch: ScannedMediaItem[] = []
  const partGroups = new Map<string, ScannedPartGroup>()
  let scanned = 0
  for (const message of messages) {
    if (!message || !realAttachmentOf(message)) continue
    if (seen.has(message.id)) continue
    seen.add(message.id)
    scanned += 1
    if (known.has(message.id)) continue
    // Los archivos subidos por la propia app (`TGPLUSDRIVE|...`) ya tienen su
    // flujo de subida/sincronización; reescanearlos aquí podía resucitar como
    // fantasma un archivo que el usuario acababa de borrar. Si además su nodo
    // tiene lápida, borrar el mensaje huérfano de Mensajes guardados.
    const caption = (message.message ?? '').trimStart()
    if (caption.startsWith('TGPLUSDRIVE')) {
      const captionId = /^TGPLUSDRIVE\|([0-9a-fA-F-]{36})\|/.exec(caption)?.[1]
      const deletedAt = captionId ? store.db.tombstones?.[captionId] : undefined
      const createdMs = typeof message.date === 'number' ? message.date * 1000 : 0
      if (deletedAt !== undefined && (createdMs <= 0 || createdMs <= deletedAt)) {
        await deleteFromSaved(client, message.id)
      }
      continue
    }
    collectSavedMediaMessage(message, known, batch, partGroups)
  }
  finalizeScannedParts(partGroups, batch)
  const added = batch.length > 0 ? store.addManyFiles(batch) : 0
  return { scanned, added }
}

/** Error de `getMessageMedia` cuando el mensaje ya no existe en Saved Messages. */
export function isMissingTelegramMessageError(err: unknown): boolean {
  const message = err instanceof Error ? err.message : String(err)
  return message.includes('El archivo ya no existe en Mensajes guardados')
}

export interface ReconcileOptions {
  /** Limitar la comprobación a estos nodos (p. ej. al fallar una apertura). */
  nodeIds?: string[]
  /** No esperar a que la conexión quede libre (para la apertura interactiva). */
  yieldToInteractive?: boolean
  /** Pausa entre lotes en la pasada de fondo (0 en la comprobación puntual). */
  paceMs?: number
  isCancelled?: () => boolean
}

/**
 * Comprueba en Telegram los mensajes que respaldan los nodos de archivo y
 * elimina (con lápida para que se propague a los demás dispositivos) los que
 * ya no existen. Pasa cuando el usuario borra manualmente un archivo en
 * Mensajes guardados: el índice y la VFS siguen apuntando a un `messageId`
 * desaparecido. Solo actúa con lotes que respondieron correctamente; un error
 * de red o FLOOD_WAIT se deja para la próxima pasada.
 */
export async function reconcileMissingNodes(
  client: TelegramClient,
  store: DriveStore,
  options: ReconcileOptions = {}
): Promise<string[]> {
  const only = options.nodeIds ? new Set(options.nodeIds) : null
  const targets = store.db.nodes.filter(
    (node) =>
      node.kind === 'file' &&
      !node.trashed &&
      node.storage?.provider === 'telegram' &&
      (node.storage.messageId || (node.storage.parts?.length ?? 0) > 0) &&
      (!only || only.has(node.id))
  )
  if (targets.length === 0) return []

  const idsByNode = new Map<string, number[]>()
  for (const node of targets) {
    const ids = new Set<number>()
    const main = node.storage?.messageId
    if (main) ids.add(main)
    for (const part of node.storage?.parts ?? []) {
      if (part.messageId) ids.add(part.messageId)
    }
    idsByNode.set(node.id, [...ids])
  }

  // Recorrer los mismos filtros que el escaneo (documentos, fotos, videos y
  // audio) es rápido y estable: ~2-3 s en total. En cambio, consultar ids por
  // lotes (`getMessages('me', { ids })` tarda 5-30 s por lote y
  // `messages.GetMessages` directo sufre esperas de 20-30 s cada pocas
  // peticiones) y recorrer GetHistory de golpe también provoca esperas largas
  // si se repite. Todos los mensajes que respaldan nodos de la app son
  // multimedia de esos cuatro tipos. Solo se retiran nodos si TODOS los
  // filtros se recorrieron hasta el final sin errores ni truncamiento.
  const filters: Array<[string, unknown]> = [
    ['documentos', new Api.InputMessagesFilterDocument()],
    ['fotos', new Api.InputMessagesFilterPhotos()],
    ['videos', new Api.InputMessagesFilterVideo()],
    ['audio', new Api.InputMessagesFilterMusic()]
  ]
  const filterLimit = 10_000
  const present = new Set<number>()
  let complete = true
  for (const [, filter] of filters) {
    if (!complete) break
    let count = 0
    try {
      for await (const message of client.iterMessages('me', {
        filter: filter as never,
        limit: filterLimit
      })) {
        if (options.isCancelled?.()) {
          complete = false
          break
        }
        if (options.yieldToInteractive !== false) {
          while (isTelegramInteractive()) {
            if (options.isCancelled?.()) {
              complete = false
              break
            }
            await sleep(200)
          }
        }
        if (!complete) break
        count += 1
        if (!message || !message.media) continue
        if (typeof message.id === 'number' && message.id > 0) present.add(message.id)
      }
      if (count >= filterLimit) complete = false
    } catch {
      // Error de red/FLOOD_WAIT en un filtro: no retirar nada esta vez.
      complete = false
    }
  }
  if (!complete) return []

  const missingNodeIds: string[] = []
  for (const node of targets) {
    const ids = idsByNode.get(node.id) ?? []
    if (ids.some((id) => !present.has(id))) {
      missingNodeIds.push(node.id)
    }
  }
  if (missingNodeIds.length === 0) return []
  const removed = store.deleteForever(missingNodeIds)
  return removed.map((node) => node.id)
}

export async function backfillNodeDates(
  client: TelegramClient,
  store: DriveStore
): Promise<number> {
  // Solo hace falta si hay nodos con fecha "sospechosa" (todos iguales por un
  // escaneo antiguo). Si las fechas ya son variadas, no gastamos peticiones.
  const fileNodes = store.db.nodes.filter((node) => node.kind === 'file' && node.storage?.messageId)
  if (fileNodes.length === 0) return 0
  const distinctDates = new Set(fileNodes.slice(0, 60).map((node) => node.createdAt))
  const needsBackfill = fileNodes.length > 3 && distinctDates.size <= 1
  if (!needsBackfill) return 0

  const messageIds = new Set<number>()
  for (const node of store.db.nodes) {
    if (node.storage?.messageId) messageIds.add(node.storage.messageId)
  }
  if (messageIds.size === 0) return 0

  const dates = new Map<number, number>()
  const ids = [...messageIds]
  for (let i = 0; i < ids.length; i += 50) {
    const slice = ids.slice(i, i + 50)
    try {
      const messages = await client.getMessages('me', { ids: slice })
      for (const message of messages) {
        if (!message) continue
        cacheMessage(message)
        if (message.date) dates.set(message.id, message.date * 1000)
      }
    } catch {
      /* ignore batch errors */
    }
  }
  return store.applyMessageDates(dates)
}

export interface BackfillCaptionsOptions {
  /** Reconsulta todos los nodos sin caption aunque ya se hubieran comprobado. */
  force?: boolean
  /** Pausa entre lotes para no acaparar la conexión MTProto. */
  paceMs?: number
  onProgress?: (done: number, total: number) => void
  isCancelled?: () => boolean
}

/**
 * Descarga las descripciones de los mensajes y las guarda en la VFS para que el
 * buscador pueda encontrar archivos cuyo nombre real es un hash y cuyo título
 * está en la descripción (editada desde Telegram).
 *
 * Los mensajes cuyo caption no aporta texto buscable (los internos
 * `TGPLUSDRIVE|...`) se marcan como comprobados en un archivo local del perfil
 * para no volver a consultarlos en cada arranque: antes se lanzaban ~18 lotes
 * de 100 IDs en cada inicio y bloqueaban la conexión durante ~40 s, retrasando
 * la primera apertura de PDF/DOCX. Además se cachean los mensajes obtenidos y
 * se dejan pausas entre lotes para que las peticiones del usuario pasen antes.
 */
export async function backfillNodeCaptions(
  client: TelegramClient,
  store: DriveStore,
  options: BackfillCaptionsOptions = {}
): Promise<number> {
  const checked = options.force ? new Set<number>() : store.captionChecked()
  const pending = store.db.nodes.filter(
    (node) =>
      node.kind === 'file' &&
      !node.trashed &&
      node.storage?.messageId &&
      !node.caption &&
      !checked.has(node.storage.messageId)
  )
  if (pending.length === 0) return 0

  const ids = pending.map((node) => node.storage!.messageId as number)
  const batchSize = 100
  const paceMs = options.paceMs ?? 1000
  let changed = 0

  for (let i = 0; i < ids.length; i += batchSize) {
    if (options.isCancelled?.()) break
    // Si el usuario está descargando/abriendo un archivo, ceder la conexión:
    // el backfill es de fondo y no debe retrasar la primera apertura.
    while (isTelegramInteractive()) {
      if (options.isCancelled?.()) return changed
      await sleep(200)
    }
    if (options.isCancelled?.()) break
    const slice = ids.slice(i, i + batchSize)
    let messages: Api.Message[]
    try {
      messages = await client.getMessages('me', { ids: slice })
    } catch {
      // Sin conexión o FLOOD_WAIT: no marcar como comprobados; se reintenta.
      break
    }
    const captions = new Map<number, string>()
    for (const message of messages) {
      if (!message) continue
      cacheMessage(message)
      const text = searchableCaption(message.message ?? '')
      if (text) captions.set(message.id, text)
    }
    store.markCaptionsChecked(slice)
    if (captions.size > 0) changed += store.applyCaptions(captions)
    options.onProgress?.(Math.min(ids.length, i + slice.length), ids.length)
    if (i + batchSize < ids.length && paceMs > 0) {
      // Pausa troceada: si llega una apertura del usuario, se corta la espera
      // y el siguiente lote espera a que la conexión quede libre.
      let waited = 0
      while (waited < paceMs && !isTelegramInteractive()) {
        if (options.isCancelled?.()) return changed
        const step = Math.min(200, paceMs - waited)
        await sleep(step)
        waited += step
      }
    }
  }

  return changed
}

/**
 * Sincroniza el nombre en el caption de Telegram. La API no permite renombrar
 * el documento, pero sí editar el caption; como el escaneo lee el nombre del
 * caption, el renombrado se conserva aunque se reconstruya el índice.
 */
export async function renameInSaved(
  client: TelegramClient,
  messageId: number,
  newName: string
): Promise<boolean> {
  try {
    const messages = await client.getMessages('me', { ids: [messageId] })
    const message = messages[0]
    if (!message) return false
    const caption = message.message ?? ''
    // Formatos: TGPLUSDRIVE|<id>|<nombre>   y   TGPLUSDRIVE|<id>|<nombre>|PART|...
    const simple = /^(TGPLUSDRIVE\|[0-9a-fA-F-]{36}\|)(.+)$/.exec(caption)
    if (!simple) return false
    const rest = simple[2]
    const partIndex = rest.indexOf('|PART|')
    const updated =
      partIndex >= 0
        ? `${simple[1]}${newName}${rest.slice(partIndex)}`
        : `${simple[1]}${newName}`
    if (updated === caption) return false
    await client.editMessage('me', { message: messageId, text: updated })
    return true
  } catch {
    return false
  }
}

export async function deleteFromSaved(client: TelegramClient, messageId: number): Promise<void> {
  messageCache.delete(messageId)
  let lastError: unknown
  for (let attempt = 0; attempt < 3; attempt += 1) {
    try {
      await client.deleteMessages('me', [messageId], { revoke: true })
      return
    } catch (err) {
      lastError = err
      const text = err instanceof Error ? err.message : String(err)
      if (text.includes('MESSAGE_ID_INVALID') || text.includes('MESSAGE_DELETE')) return
      if (attempt < 2) await sleep(600 * (attempt + 1))
    }
  }
  console.error(
    `[TGPlusDrive] No se pudo borrar el mensaje ${messageId} de Mensajes guardados:`,
    lastError
  )
}

function indexPayload(db: VfsDb): string {
  return JSON.stringify(
    {
      _aviso:
        'NO BORRAR ESTE ARCHIVO. Es el índice de TGPlusDrive: guarda la organización de tu unidad (nombres, carpetas y posiciones de cada archivo). Si lo borras, tendrás que volver a escanear Mensajes guardados para reconstruirla.',
      _aviso_en:
        'DO NOT DELETE THIS FILE. It is the TGPlusDrive index that stores your drive layout. Deleting it forces a rescan of Saved Messages.',
      version: db.version,
      revision: db.revision,
      generatedAt: new Date().toISOString(),
      nodes: db.nodes,
      settings: db.settings,
      backup: db.backup,
      androidBackup: db.androidBackup,
      tombstones: db.tombstones
    },
    null,
    2
  )
}

const INDEX_CAPTION = `${INDEX_TOKEN} v1 — NO BORRAR / DO NOT DELETE`

function isIndexDocument(message: Api.Message | undefined): message is Api.Message {
  return Boolean(message && message.document)
}

function isIndexDocumentMessage(message: Api.Message | undefined): boolean {
  if (!message || !message.document) return false
  const caption = (message.message ?? '').trimStart()
  if (caption.startsWith(INDEX_TOKEN)) return true
  const attributes = message.document.attributes ?? []
  return attributes.some(
    (attr) => attr instanceof Api.DocumentAttributeFilename && attr.fileName === INDEX_JSON
  )
}

/**
 * Escucha la llegada de un índice nuevo a Mensajes guardados (subido por otro
 * dispositivo) para que el PC lo traiga al instante sin esperar a que la
 * ventana recupere el foco.
 */
export async function watchIndexMessages(
  client: TelegramClient,
  onIndex: (messageId: number) => void
): Promise<() => void> {
  const me = await client.getMe()
  const selfId = me.id.toString()
  const event = new NewMessage({
    func: (update: NewMessageEvent): boolean => {
      const message = update.message
      if (!message || !isIndexDocumentMessage(message)) return false
      const peer = message.peerId
      return peer instanceof Api.PeerUser && peer.userId.toString() === selfId
    }
  })
  const handler = (update: NewMessageEvent): void => {
    const message = update.message
    if (!isIndexDocumentMessage(message)) return
    try {
      onIndex(message.id)
    } catch {
      /* ignore */
    }
  }
  client.addEventHandler(handler, event)
  return () => {
    try {
      client.removeEventHandler(handler, event)
    } catch {
      /* ignore */
    }
  }
}

/**
 * Escucha en tiempo real los borrados de mensajes que Telegram notifica a la
 * sesión (UpdateDeleteMessages). En Mensajes guardados el mensaje borrado desde
 * la app de Telegram llega así a los demás dispositivos conectados en ~1 s,
 * sin esperar a un escaneo manual.
 *
 * Telegram no siempre reenvía este aviso (por ejemplo si el dispositivo estaba
 * desconectado), así que el llamador debe mantener además la reconciliación
 * periódica/al abrir como respaldo.
 */
export async function watchDeletedMessages(
  client: TelegramClient,
  onDeleted: (messageIds: number[]) => void
): Promise<() => void> {
  const event = new Raw({ types: [Api.UpdateDeleteMessages] })
  const handler = (update: Api.UpdateDeleteMessages): void => {
    const ids = (update.messages ?? []).filter((id) => typeof id === 'number' && id > 0)
    if (ids.length === 0) return
    try {
      onDeleted(ids)
    } catch {
      /* ignore */
    }
  }
  client.addEventHandler(handler as never, event)
  return () => {
    try {
      client.removeEventHandler(handler as never, event)
    } catch {
      /* ignore */
    }
  }
}

/**
 * Escucha la llegada de un archivo multimedia nuevo a Mensajes guardados desde
 * la app de Telegram (u otro cliente) para indexarlo al instante. Ignora los
 * mensajes internos de la propia app (`TGPLUSDRIVE|...`), el índice y la
 * herramienta: esos ya se gestionan por su propio flujo.
 */
export async function watchNewSavedMedia(
  client: TelegramClient,
  onMedia: (messageId: number) => void
): Promise<() => void> {
  const me = await client.getMe()
  const selfId = me.id.toString()
  const event = new NewMessage({
    func: (update: NewMessageEvent): boolean => {
      const message = update.message
      if (!message || !realAttachmentOf(message)) return false
      const peer = message.peerId
      if (!(peer instanceof Api.PeerUser) || peer.userId.toString() !== selfId) return false
      if (isIndexDocumentMessage(message)) return false
      const caption = (message.message ?? '').trimStart()
      if (caption.startsWith('TGPLUSDRIVE')) return false
      const attributes = message.document?.attributes ?? []
      const fileName = attributes.find(
        (attr) => attr instanceof Api.DocumentAttributeFilename
      )
      if (fileName instanceof Api.DocumentAttributeFilename) {
        if (fileName.fileName === INDEX_JSON || fileName.fileName === 'Recuperar TGPlusDrive.html') {
          return false
        }
      }
      return true
    }
  })
  const handler = (update: NewMessageEvent): void => {
    const message = update.message
    if (!message) return
    try {
      onMedia(message.id)
    } catch {
      /* ignore */
    }
  }
  client.addEventHandler(handler, event)
  return () => {
    try {
      client.removeEventHandler(handler, event)
    } catch {
      /* ignore */
    }
  }
}

/** Todos los mensajes que contienen un índice, del más reciente al más antiguo. */
async function listIndexMessages(client: TelegramClient): Promise<Api.Message[]> {
  const messages = await client.getMessages('me', { search: INDEX_TOKEN, limit: 100 })
  return messages
    .filter((message): message is Api.Message => isIndexDocument(message))
    .sort((a, b) => b.id - a.id)
}

async function readRemoteIndex(
  client: TelegramClient,
  message: Api.Message
): Promise<Partial<VfsDb> | null> {
  const buffer = (await client.downloadMedia(message, {})) as Buffer | undefined
  if (!buffer) return null
  try {
    const remote = JSON.parse(buffer.toString('utf8')) as Partial<VfsDb>
    return Array.isArray(remote.nodes) ? remote : null
  } catch {
    return null
  }
}

/** Borra todos los índices anteriores; deja vivo solo el indicado. */
async function removeOtherIndexMessages(
  client: TelegramClient,
  keepId: number,
  known?: Api.Message[],
  extraIds: number[] = []
): Promise<void> {
  let list = known
  if (!list) {
    try {
      list = await listIndexMessages(client)
    } catch {
      list = []
    }
  }
  const ids = new Set<number>()
  for (const message of list) {
    if (message.id !== keepId) ids.add(message.id)
  }
  for (const id of extraIds) {
    if (id && id !== keepId) ids.add(id)
  }
  for (const id of ids) await deleteFromSaved(client, id)
}

/** El índice remoto no guarda las descripciones de Telegram: conservarlas. */
function preserveLocalCaptions(store: DriveStore, nodes: VfsDb['nodes']): VfsDb['nodes'] {
  const localCaptions = new Map<string, string>()
  for (const node of store.db.nodes) {
    if (node.caption) localCaptions.set(node.id, node.caption)
  }
  return nodes.map((node) => {
    const caption = node.caption ?? localCaptions.get(node.id)
    return caption && caption !== node.caption ? { ...node, caption } : node
  })
}

export async function pushIndex(client: TelegramClient, store: DriveStore): Promise<number> {
  let messages: Api.Message[] = []
  try {
    messages = await listIndexMessages(client)
  } catch {
    messages = []
  }
  const latest = messages[0]
  const previous = store.db.index?.messageId

  if (store.db.nodes.length === 0 && store.db.revision === 0) {
    return latest?.id ?? 0
  }

  // Si el último índice remoto es exactamente el que ya tenemos apuntado, su
  // contenido no puede ser más nuevo que el nuestro (cada subida crea un
  // mensaje nuevo). Evitamos descargarlo: si hay cambios locales se sube
  // directamente y si no, no hay nada que hacer.
  const sameAsLocal = Boolean(latest && previous === latest.id)
  if (latest && sameAsLocal) {
    if (!store.isDirtySinceIndex()) {
      store.setIndex(latest.id)
      await removeOtherIndexMessages(client, latest.id, messages, previous ? [previous] : [])
      return latest.id
    }
  }
  const remote =
    latest && !sameAsLocal
      ? await readRemoteIndex(client, latest)
      : null

  // Antes de subir, mirar el remoto: si el teléfono publicó algo más nuevo y
  // aquí no hay cambios pendientes, se adopta; si hay cambios en ambos lados,
  // se fusionan para no perder ninguna carpeta.
  if (remote && latest) {
    const remoteRevision = remote.revision ?? 0
    const dirty = store.hasPendingChanges(latest.id)
    if (remoteRevision > store.db.revision) {
      if (!dirty) {
        store.replaceFromRemote({
          ...remote,
          nodes: preserveLocalCaptions(store, remote.nodes ?? [])
        })
        store.setIndex(latest.id)
        await removeOtherIndexMessages(client, latest.id, messages, previous ? [previous] : [])
        return latest.id
      }
      store.mergeFromRemote(remote)
    } else if (remoteRevision === store.db.revision) {
      if (dirty) {
        store.mergeFromRemote(remote)
      } else {
        store.setIndex(latest.id)
        await removeOtherIndexMessages(client, latest.id, messages, previous ? [previous] : [])
        return latest.id
      }
    }
  }

  const dir = join(app.getPath('temp'), 'tgplusdrive-index')
  const file = join(dir, INDEX_JSON)
  try {
    const { mkdirSync } = await import('node:fs')
    mkdirSync(dir, { recursive: true })
    writeFileSync(file, indexPayload(store.db), 'utf8')
    const message = await uploadToSaved(client, file, INDEX_CAPTION)
    store.setIndex(message.id)
    const oldIds = [...messages.map((m) => m.id), ...(previous ? [previous] : [])]
    await removeOtherIndexMessages(client, message.id, messages, oldIds)
    return message.id
  } finally {
    if (existsSync(file)) rmSync(file, { force: true })
  }
}

export async function pullIndex(client: TelegramClient, store: DriveStore): Promise<boolean> {
  const messages = await listIndexMessages(client)
  if (messages.length === 0) return false
  const latest = messages[0]
  // Ya tenemos este mismo índice: no hace falta descargar el JSON otra vez.
  // (Si hay cambios locales, el push programado se encarga de subirlos.)
  if (latest.id === store.db.index?.messageId) {
    if (messages.length > 1) {
      try {
        await removeOtherIndexMessages(client, latest.id, messages)
      } catch {
        /* ignore */
      }
    }
    return false
  }
  const remote = await readRemoteIndex(client, latest)
  if (!remote) return false

  const remoteRevision = remote.revision ?? 0
  const localEmpty = store.db.nodes.length === 0
  const dirty = !localEmpty && store.hasPendingChanges(latest.id)
  let changed = false

  if (localEmpty) {
    store.replaceFromRemote({
      ...remote,
      nodes: preserveLocalCaptions(store, remote.nodes ?? [])
    })
    store.setIndex(latest.id)
    changed = true
  } else if (remoteRevision > store.db.revision) {
    if (dirty) {
      // Cambios locales sin subir + remoto más nuevo: fusionar y publicar.
      store.mergeFromRemote(remote)
      await pushIndex(client, store)
      changed = true
    } else {
      // El índice con la revisión más alta es la fuente de verdad: si el
      // teléfono borró o movió algo, el PC también debe reflejarlo. Solo se
      // conservan las descripciones de Telegram.
      store.replaceFromRemote({
        ...remote,
        nodes: preserveLocalCaptions(store, remote.nodes ?? [])
      })
      store.setIndex(latest.id)
      changed = true
    }
  } else if (remoteRevision === store.db.revision) {
    if (dirty && latest.id !== store.db.index?.messageId) {
      store.mergeFromRemote(remote)
      await pushIndex(client, store)
      changed = true
    } else if (!dirty) {
      store.setIndex(latest.id)
    }
  }

  if (changed || (remoteRevision === store.db.revision && !dirty)) {
    await removeOtherIndexMessages(client, store.db.index?.messageId ?? latest.id, messages)
  }
  return changed
}
