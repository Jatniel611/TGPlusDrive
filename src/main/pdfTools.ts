import { execFile } from 'node:child_process'
import { existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { randomUUID } from 'node:crypto'
import { app } from 'electron'
import type { PdfUnlockResult } from '@shared/types'

function qpdfCandidates(): string[] {
  const list: string[] = []
  const env = process.env['TGPLUSDRIVE_QPDF'] || process.env['QPDF_PATH']
  if (env) list.push(env)
  if (app.isPackaged) {
    list.push(join(process.resourcesPath, 'qpdf', 'qpdf.exe'))
  } else {
    list.push(join(app.getAppPath(), 'vendor', 'qpdf', 'qpdf.exe'))
    list.push(join(process.cwd(), 'vendor', 'qpdf', 'qpdf.exe'))
  }
  list.push('C:\\Program Files\\qpdf\\bin\\qpdf.exe')
  return list
}

let cachedQpdf: string | null | undefined

export function resolveQpdf(): string | null {
  if (cachedQpdf !== undefined) return cachedQpdf
  for (const candidate of qpdfCandidates()) {
    try {
      if (existsSync(candidate)) {
        cachedQpdf = candidate
        return cachedQpdf
      }
    } catch {
      /* ignore */
    }
  }
  cachedQpdf = null
  return null
}

interface QpdfResult {
  code: number
  stdout: string
  stderr: string
}

function runQpdf(args: string[]): Promise<QpdfResult> {
  return new Promise((resolve, reject) => {
    const exe = resolveQpdf()
    if (!exe) {
      reject(
        new Error(
          'No se encontró qpdf (cifrado de PDF). Ejecuta "npm run fetch:qpdf" o reinstala la aplicación.'
        )
      )
      return
    }
    execFile(
      exe,
      args,
      {
        windowsHide: true,
        timeout: 180_000,
        maxBuffer: 16 * 1024 * 1024,
        encoding: 'utf8'
      },
      (error, stdout, stderr) => {
        const code =
          error && typeof (error as NodeJS.ErrnoException & { code?: unknown }).code === 'number'
            ? Number((error as unknown as { code: number }).code)
            : error
              ? 1
              : 0
        resolve({
          code,
          stdout: typeof stdout === 'string' ? stdout : String(stdout || ''),
          stderr: typeof stderr === 'string' ? stderr : String(stderr || '')
        })
      }
    )
  })
}

function tempWorkDir(): { dir: string; input: string; output: string; cleanup: () => void } {
  const dir = join(app.getPath('temp'), 'tgplusdrive-pdf', randomUUID())
  mkdirSync(dir, { recursive: true })
  return {
    dir,
    input: join(dir, 'entrada.pdf'),
    output: join(dir, 'salida.pdf'),
    cleanup: () => {
      try {
        rmSync(dir, { recursive: true, force: true })
      } catch {
        /* ignore */
      }
    }
  }
}

function asBuffer(data: Uint8Array): Buffer {
  return Buffer.isBuffer(data) ? data : Buffer.from(data.buffer, data.byteOffset, data.byteLength)
}

function qpdfErrorText(res: QpdfResult): string {
  const raw = `${res.stderr || ''}\n${res.stdout || ''}`.trim()
  if (!raw) return `qpdf terminó con código ${res.code}`
  return raw
    .split(/\r?\n/)
    .map((line) => line.replace(/^qpdf(\.exe)?:\s*/i, '').trim())
    .filter(Boolean)
    .slice(0, 3)
    .join(' ')
}

export async function inspectPdf(data: Uint8Array): Promise<{ encrypted: boolean }> {
  const work = tempWorkDir()
  try {
    writeFileSync(work.input, asBuffer(data))
    const res = await runQpdf(['--show-encryption', work.input])
    const text = `${res.stdout}\n${res.stderr}`
    if (/File is not encrypted/i.test(text)) return { encrypted: false }
    if (/file encryption method|stream encryption method|^R\s*=/im.test(text)) {
      return { encrypted: true }
    }
    return { encrypted: false }
  } catch {
    return { encrypted: false }
  } finally {
    work.cleanup()
  }
}

export async function unlockPdf(data: Uint8Array, password: string): Promise<PdfUnlockResult> {
  const work = tempWorkDir()
  try {
    writeFileSync(work.input, asBuffer(data))
    const res = await runQpdf([`--password=${password}`, '--decrypt', work.input, work.output])
    if (res.code !== 0) {
      const text = `${res.stderr}\n${res.stdout}`.toLowerCase()
      if (text.includes('invalid password')) {
        return {
          ok: false,
          code: 'password',
          error: 'Contraseña incorrecta. Inténtalo de nuevo.'
        }
      }
      return {
        ok: false,
        code: 'error',
        error: `No se pudo abrir el PDF: ${qpdfErrorText(res)}`
      }
    }
    if (!existsSync(work.output)) {
      return { ok: false, code: 'error', error: 'No se pudo preparar la copia de trabajo del PDF.' }
    }
    const out = readFileSync(work.output)
    return { ok: true, data: new Uint8Array(out) }
  } catch (err) {
    return { ok: false, code: 'error', error: err instanceof Error ? err.message : String(err) }
  } finally {
    work.cleanup()
  }
}

export async function protectPdf(
  data: Uint8Array,
  password: string | null | undefined
): Promise<Uint8Array> {
  if (!password) return new Uint8Array(asBuffer(data))
  const work = tempWorkDir()
  try {
    writeFileSync(work.input, asBuffer(data))
    const res = await runQpdf([
      '--encrypt',
      `--user-password=${password}`,
      `--owner-password=${password}`,
      '--bits=256',
      '--print=full',
      '--modify=all',
      '--extract=y',
      '--annotate=y',
      '--form=y',
      '--assemble=y',
      '--accessibility=y',
      '--modify-other=y',
      '--',
      work.input,
      work.output
    ])
    if (res.code !== 0 || !existsSync(work.output)) {
      throw new Error(`No se pudo proteger el PDF: ${qpdfErrorText(res)}`)
    }
    return new Uint8Array(readFileSync(work.output))
  } finally {
    work.cleanup()
  }
}
