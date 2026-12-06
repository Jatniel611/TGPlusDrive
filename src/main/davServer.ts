import { createServer, type IncomingMessage, type Server, type ServerResponse } from 'node:http'
import { createWriteStream, rmSync } from 'node:fs'
import { mkdtemp } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import type { VfsNode } from '@shared/types'
import type { DriveStore } from './store'

/**
 * Servidor WebDAV mínimo que expone la VFS como una unidad de red.
 *
 * Windows puede montarlo con `net use Z: \\\\localhost@<puerto>\\DavWWWRoot`
 * (servicio WebClient), sin instalar controladores. Implementa lo necesario para
 * el Explorador: PROPFIND, GET, PUT, DELETE, MKCOL, MOVE y OPTIONS.
 */

interface DavDeps {
  /** Devuelve el store activo (puede cambiar al cambiar de perfil). */
  store: () => DriveStore | null
  /** Sube un archivo local a la VFS. El nombre sale de la ruta. */
  upload: (parentId: string | null, filePath: string) => Promise<void>
  /** Borra nodos (papelera). */
  remove: (ids: string[]) => Promise<void>
  /** Renombra o mueve un nodo. */
  move: (id: string, parentId: string | null, name: string) => Promise<void>
  /** Escribe el contenido de un nodo en un stream (GET). */
  stream: (node: VfsNode, start: number, end: number) => NodeJS.ReadableStream | null
  /** Avisa a la UI de que hubo cambios. */
  changed: () => void
}

interface DavNodeInfo {
  node: VfsNode
  path: string
  isCollection: boolean
}

let server: Server | null = null
let listeningPort = 0

function xmlEscape(value: string): string {
  return value
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}

function decodePath(rawUrl: string): string[] {
  const path = decodeURIComponent((rawUrl ?? '/').split('?')[0])
  return path
    .replace(/^\/DavWWWRoot/i, '')
    .split('/')
    .map((part) => part.trim())
    .filter(Boolean)
}

/** Resuelve una ruta /a/b/c a un nodo de la VFS (o null si no existe). */
function resolvePath(store: DriveStore, segments: string[]): DavNodeInfo | null {
  let parentId: string | null = null
  let current: VfsNode | null = null
  for (const segment of segments) {
    const children = store.children(parentId)
    const found = children.find((node) => node.name === segment)
    if (!found) return null
    current = found
    parentId = found.id
  }
  if (!current) return null
  return {
    node: current,
    path: '/' + segments.join('/'),
    isCollection: current.kind === 'folder'
  }
}

function resolveParent(store: DriveStore, segments: string[]): { parentId: string | null } | null {
  const parentSegments = segments.slice(0, -1)
  if (parentSegments.length === 0) return { parentId: null }
  const parent = resolvePath(store, parentSegments)
  if (!parent || !parent.isCollection) return null
  return { parentId: parent.node.id }
}

function nodeXml(store: DriveStore, info: DavNodeInfo): string {
  const { node } = info
  const isDir = node.kind === 'folder'
  const mtime = new Date(node.updatedAt || node.createdAt || Date.now()).toUTCString()
  const size = isDir ? 0 : node.size
  // rclone toma el nombre del `href` y no lo decodifica: si va codificado,
  // la unidad muestra "%C2%A1Hoy%20s%C3%AD...". Se devuelve sin codificar.
  const href = info.path
  const displayName = isDir ? node.name + '/' : node.name
  return `<d:response>
<d:href>${xmlEscape(href || '/')}</d:href>
<d:propstat><d:prop>
<d:displayname>${xmlEscape(displayName)}</d:displayname>
<d:resourcetype>${isDir ? '<d:collection/>' : ''}</d:resourcetype>
<d:getcontentlength>${size}</d:getcontentlength>
<d:getlastmodified>${mtime}</d:getlastmodified>
<d:iscollection>${isDir ? 1 : 0}</d:iscollection>
<d:getcontenttype>${isDir ? 'inode/directory' : xmlEscape(node.mime || 'application/octet-stream')}</d:getcontenttype>
<d:supportedlock></d:supportedlock>
</d:prop>
<d:status>HTTP/1.1 200 OK</d:status></d:propstat>
</d:response>`
}

function propfindResponse(store: DriveStore, segments: string[]): string {
  const infos: DavNodeInfo[] = []
  if (segments.length === 0) {
    infos.push({
      node: {
        id: 'root',
        parentId: null,
        kind: 'folder',
        name: 'TGPlusDrive',
        size: 0,
        mime: 'folder',
        createdAt: Date.now(),
        updatedAt: Date.now(),
        starred: false,
        trashed: false
      },
      path: '/',
      isCollection: true
    })
    for (const child of store.children(null)) {
      infos.push({
        node: child,
        path: '/' + child.name,
        isCollection: child.kind === 'folder'
      })
    }
  } else {
    const info = resolvePath(store, segments)
    if (!info) return ''
    infos.push(info)
    if (info.isCollection) {
      for (const child of store.children(info.node.id)) {
        infos.push({
          node: child,
          path: info.path + '/' + child.name,
          isCollection: child.kind === 'folder'
        })
      }
    }
  }
  return `<?xml version="1.0" encoding="utf-8"?>
<d:multistatus xmlns:d="DAV:">
${infos.map((info) => nodeXml(store, info)).join('\n')}
</d:multistatus>`
}

function readBodyInto(req: IncomingMessage): Promise<string> {
  return new Promise((resolve, reject) => {
    const chunks: Buffer[] = []
    req.on('data', (chunk: Buffer) => chunks.push(chunk))
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')))
    req.on('error', reject)
  })
}

/** Destino de una petición MOVE/COPY, tanto absoluto como relativo. */
function destinationSegments(header: string | string[] | undefined): string[] | null {
  const value = Array.isArray(header) ? header[0] : header
  if (!value) return null
  try {
    const url = new URL(value)
    return decodePath(url.pathname)
  } catch {
    return decodePath(value)
  }
}

export function startDavServer(deps: DavDeps, port = 0): Promise<{ port: number; url: string }> {
  if (server && listeningPort) {
    return Promise.resolve({ port: listeningPort, url: `http://127.0.0.1:${listeningPort}/` })
  }
  return new Promise((resolve, reject) => {
    const srv = createServer((req, res) => {
      void handle(deps, req, res)
    })
    srv.on('error', reject)
    // 127.0.0.1: solo accesible desde este equipo.
    // Escuchar solo en loopback es lo más seguro, pero Windows rechaza WebDAV
    // sobre 127.0.0.1 (error 67). Se puede forzar con DAV_BIND=all.
    const bind = process.env['TGPLUSDRIVE_DAV_BIND'] || '127.0.0.1'
    srv.listen(port, bind, () => {
      server = srv
      const address = srv.address()
      listeningPort = typeof address === 'object' && address ? address.port : port
      resolve({ port: listeningPort, url: `http://127.0.0.1:${listeningPort}/` })
    })
  })
}

export function stopDavServer(): void {
  if (!server) return
  try {
    server.close()
  } catch {
    /* ignore */
  }
  server = null
  listeningPort = 0
}

export function davServerPort(): number {
  return listeningPort
}

async function handle(deps: DavDeps, req: IncomingMessage, res: ServerResponse): Promise<void> {
  const store = deps.store()
  if (!store) {
    res.writeHead(503).end('Sin perfil activo')
    return
  }

  const segments = decodePath(req.url ?? '/')
  const method = (req.method ?? 'GET').toUpperCase()

  try {
    if (method === 'OPTIONS') {
      res.writeHead(200, {
        DAV: '1, 2',
        Allow: 'OPTIONS, GET, HEAD, PROPFIND, PUT, DELETE, MKCOL, MOVE, COPY, PROPPATCH, LOCK, UNLOCK',
        'Content-Length': '0'
      })
      res.end()
      return
    }

    if (method === 'PROPFIND') {
      const body = propfindResponse(store, segments)
      if (!body) {
        res.writeHead(404).end()
        return
      }
      res.writeHead(207, {
        'Content-Type': 'application/xml; charset=utf-8',
        'Content-Length': Buffer.byteLength(body)
      })
      res.end(body)
      return
    }

    if (method === 'GET' || method === 'HEAD') {
      const info = resolvePath(store, segments)
      if (!info || info.isCollection) {
        res.writeHead(info ? 405 : 404).end()
        return
      }
      const total = info.node.size
      const range = /^bytes=(\d*)-(\d*)$/.exec(req.headers.range ?? '')
      let start = 0
      let end = Math.max(0, total - 1)
      let status = 200
      if (range) {
        start = range[1] ? Number(range[1]) : 0
        end = range[2] ? Math.min(Number(range[2]), total - 1) : total - 1
        if (!Number.isFinite(start) || start < 0) start = 0
        if (!Number.isFinite(end) || end < start) end = start
        status = 206
      }
      const length = Math.max(0, end - start + 1)
      res.writeHead(status, {
        'Content-Type': info.node.mime || 'application/octet-stream',
        'Content-Length': length,
        'Accept-Ranges': 'bytes',
        ...(status === 206 ? { 'Content-Range': `bytes ${start}-${end}/${total}` } : {})
      })
      if (method === 'HEAD' || total === 0) {
        res.end()
        return
      }
      const stream = deps.stream(info.node, start, end)
      if (!stream) {
        res.writeHead(503).end()
        return
      }
      stream.pipe(res)
      stream.on('error', () => {
        if (!res.writableEnded) res.destroy()
      })
      return
    }

    if (method === 'PUT') {
      const parent = resolveParent(store, segments)
      if (!parent) {
        res.writeHead(409).end()
        return
      }
      const name = segments[segments.length - 1]
      const dir = await mkdtemp(join(tmpdir(), 'tgplusdrive-dav-'))
      // El nombre del temporal debe ser el nombre destino: `uploadPaths` toma
      // el nombre del archivo desde la ruta, no de un parámetro aparte.
      const safeName = name.replace(/[\\/:*?"<>|]/g, '_') || 'archivo'
      const temp = join(dir, safeName)
      await new Promise<void>((resolve, rejectPromise) => {
        const out = createWriteStream(temp)
        req.pipe(out)
        out.on('finish', () => out.close(() => resolve()))
        out.on('error', rejectPromise)
      })
      try {
        const existing = resolvePath(store, segments)
        if (existing && !existing.isCollection) {
          await deps.remove([existing.node.id])
        }
        await deps.upload(parent.parentId, temp)
        deps.changed()
        res.writeHead(201, { 'Content-Length': '0' }).end()
      } finally {
        try {
          rmSync(dir, { recursive: true, force: true })
        } catch {
          /* ignore */
        }
      }
      return
    }

    if (method === 'MKCOL') {
      const parent = resolveParent(store, segments)
      const name = segments[segments.length - 1]
      if (!parent || !name) {
        res.writeHead(409).end()
        return
      }
      store.createFolder(parent.parentId, name)
      deps.changed()
      res.writeHead(201, { 'Content-Length': '0' }).end()
      return
    }

    if (method === 'DELETE') {
      const info = resolvePath(store, segments)
      if (!info) {
        res.writeHead(404).end()
        return
      }
      await deps.remove([info.node.id])
      deps.changed()
      res.writeHead(204).end()
      return
    }

    if (method === 'MOVE' || method === 'COPY') {
      const info = resolvePath(store, segments)
      const target = destinationSegments(req.headers.destination)
      if (!info || !target || target.length === 0) {
        res.writeHead(400).end()
        return
      }
      const targetParent = resolveParent(store, target)
      const targetName = target[target.length - 1]
      if (!targetParent) {
        res.writeHead(409).end()
        return
      }
      await deps.move(info.node.id, targetParent.parentId, targetName)
      deps.changed()
      res.writeHead(201, { 'Content-Length': '0' }).end()
      return
    }

    if (method === 'PROPPATCH' || method === 'LOCK' || method === 'UNLOCK') {
      res.writeHead(200, { 'Content-Length': '0' }).end()
      return
    }

    res.writeHead(405, { Allow: 'OPTIONS, PROPFIND, GET, HEAD, PUT, DELETE, MKCOL, MOVE' }).end()
  } catch (err) {
    console.error('[TGPlusDrive] WebDAV:', err)
    if (!res.headersSent) res.writeHead(500)
    res.end()
  }
}

/** Comprobación rápida de si el servidor sigue vivo. */
export function isDavServerRunning(): boolean {
  return Boolean(server) && listeningPort > 0
}

/** Ruta UNC que Windows entiende para montar el servidor con `net use`. */
export function davUncPath(port: number): string {
  return `\\\\127.0.0.1@${port}\\DavWWWRoot`
}
