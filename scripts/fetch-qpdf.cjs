/**
 * Descarga qpdf (build oficial para Windows) a vendor/qpdf/.
 *
 * Se usa como proceso externo para descifrar PDFs protegidos y para guardar
 * copias cifradas con AES-256 (misma lógica que PdfBox en Android). El binario
 * y sus DLL pesan ~9 MB y NO se versionan: ejecuta `npm run fetch:qpdf` una vez
 * (o tras `npm ci`) antes de `npm run dev` / `npm run dist`.
 *
 * Fuente: https://github.com/qpdf/qpdf/releases (Artistic-2.0; ver
 * THIRD-PARTY-NOTICES.md).
 */
const fs = require('node:fs')
const os = require('node:os')
const path = require('node:path')
const https = require('node:https')
const { execFileSync } = require('node:child_process')

const root = path.resolve(__dirname, '..')
const destDir = path.join(root, 'vendor', 'qpdf')
const dest = path.join(destDir, 'qpdf.exe')
const API = 'https://api.github.com/repos/qpdf/qpdf/releases/latest'
const REQUIRED = [
  'qpdf.exe',
  'qpdf30.dll',
  'concrt140.dll',
  'msvcp140.dll',
  'msvcp140_1.dll',
  'msvcp140_2.dll',
  'msvcp140_atomic_wait.dll',
  'vcruntime140.dll',
  'vcruntime140_1.dll'
]

function log(message) {
  process.stdout.write(`[fetch-qpdf] ${message}\n`)
}

function getJson(url) {
  return new Promise((resolve, reject) => {
    https
      .get(
        url,
        { headers: { 'User-Agent': 'TGPlusDrive', Accept: 'application/vnd.github+json' } },
        (res) => {
          if (res.statusCode === 301 || res.statusCode === 302) {
            res.resume()
            resolve(getJson(res.headers.location))
            return
          }
          if (res.statusCode !== 200) {
            res.resume()
            reject(new Error(`HTTP ${res.statusCode} en ${url}`))
            return
          }
          let body = ''
          res.setEncoding('utf8')
          res.on('data', (chunk) => (body += chunk))
          res.on('end', () => {
            try {
              resolve(JSON.parse(body))
            } catch (err) {
              reject(err)
            }
          })
        }
      )
      .on('error', reject)
  })
}

function download(url, file) {
  return new Promise((resolve, reject) => {
    const follow = (target) => {
      https
        .get(target, { headers: { 'User-Agent': 'TGPlusDrive' } }, (res) => {
          if (res.statusCode === 301 || res.statusCode === 302) {
            res.resume()
            follow(res.headers.location)
            return
          }
          if (res.statusCode !== 200) {
            res.resume()
            reject(new Error(`HTTP ${res.statusCode} al descargar qpdf`))
            return
          }
          const out = fs.createWriteStream(file)
          res.pipe(out)
          out.on('finish', () => out.close(() => resolve()))
          out.on('error', reject)
        })
        .on('error', reject)
    }
    follow(url)
  })
}

function alreadyReady() {
  return REQUIRED.every((name) => {
    try {
      return fs.statSync(path.join(destDir, name)).size > 0
    } catch {
      return false
    }
  })
}

async function main() {
  if (process.platform !== 'win32') {
    log('solo Windows; se omite')
    return
  }
  if (alreadyReady()) {
    log('ya existe vendor/qpdf/qpdf.exe; nada que hacer')
    return
  }

  log('buscando la ultima version de qpdf para Windows.')
  const release = await getJson(API)
  const assets = Array.isArray(release.assets) ? release.assets : []
  const asset =
    assets.find((a) => /^qpdf-[\d.]+-msvc64\.zip$/i.test(a.name)) ||
    assets.find((a) => /^qpdf-.*-msvc64\.zip$/i.test(a.name)) ||
    assets.find((a) => /^qpdf-.*-mingw64\.zip$/i.test(a.name))
  if (!asset) throw new Error('No se encontro el asset qpdf msvc64 .zip en el release')

  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'tgplusdrive-qpdf-'))
  const archive = path.join(tmp, 'qpdf.zip')
  log(`descargando ${asset.name} (${Math.round(asset.size / 1024 / 1024)} MB).`)
  await download(asset.browser_download_url, archive)

  log('extrayendo.')
  // En Windows 10/11 y en los runners de GitHub hay bsdtar (tar.exe), que
  // extrae ZIP sin depender de PowerShell (pwsh 7 rompe Expand-Archive en
  // algunos entornos). Si falla, se intenta con Windows PowerShell 5.1.
  try {
    execFileSync('tar.exe', ['-xf', archive, '-C', tmp], { stdio: 'inherit', windowsHide: true })
  } catch {
    execFileSync(
      'powershell.exe',
      [
        '-NoProfile',
        '-ExecutionPolicy',
        'Bypass',
        '-Command',
        `Expand-Archive -LiteralPath '${archive.replace(/'/g, "''")}' -DestinationPath '${tmp.replace(/'/g, "''")}' -Force`
      ],
      { stdio: 'inherit', windowsHide: true }
    )
  }

  const found = []
  const walk = (dir, depth = 0) => {
    if (depth > 4) return
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      const full = path.join(dir, entry.name)
      if (entry.isDirectory()) walk(full, depth + 1)
      else if (REQUIRED.includes(entry.name.toLowerCase())) found.push(full)
    }
  }
  walk(tmp)
  const binDir = found.length > 0 ? path.dirname(found[0]) : ''
  if (!binDir || !fs.existsSync(path.join(binDir, 'qpdf.exe'))) {
    throw new Error('La extraccion no produjo qpdf.exe')
  }
  fs.mkdirSync(destDir, { recursive: true })
  for (const name of REQUIRED) {
    const src = path.join(binDir, name)
    if (fs.existsSync(src)) fs.copyFileSync(src, path.join(destDir, name))
  }
  if (!fs.existsSync(dest)) throw new Error('No se pudo copiar qpdf.exe')
  try {
    fs.rmSync(tmp, { recursive: true, force: true })
  } catch {
    /* ignore */
  }
  log(`listo: vendor/qpdf/qpdf.exe (${Math.round(fs.statSync(dest).size / 1024)} KB + DLL)`)
}

main().catch((err) => {
  console.error(`[fetch-qpdf] ERROR: ${err.message}`)
  console.error('[fetch-qpdf] Descarga qpdf manualmente desde https://github.com/qpdf/qpdf/releases')
  console.error('[fetch-qpdf] y guarda qpdf.exe y sus DLL en vendor/qpdf/')
  process.exit(1)
})
