#!/usr/bin/env node
/*
 * Convierte los iconos de Lucide que usa el PC (node_modules/lucide-react) en
 * ImageVectors de Compose para que Android dibuje exactamente los mismos
 * trazos. Genera android/.../ui/icons/Lucide.kt.
 *
 * Uso: npm.cmd run android:icons
 */
import { readFileSync, writeFileSync, existsSync, mkdirSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = join(dirname(fileURLToPath(import.meta.url)), '..')
const iconsDir = join(root, 'node_modules', 'lucide-react', 'dist', 'esm', 'icons')

// Nombre Lucide -> nombre del val en Kotlin
const ICONS = {
  folder: 'Folder',
  'folder-open': 'FolderOpen',
  'folder-plus': 'FolderPlus',
  search: 'Search',
  'cloud-upload': 'CloudUpload',
  upload: 'Upload',
  settings: 'Settings',
  star: 'Star',
  'trash-2': 'Trash2',
  download: 'Download',
  pencil: 'Pencil',
  'layout-grid': 'LayoutGrid',
  list: 'List',
  'ellipsis-vertical': 'MoreVertical',
  'arrow-left': 'ArrowLeft',
  'chevron-right': 'ChevronRight',
  play: 'Play',
  'file-text': 'FileText',
  image: 'Image',
  music: 'Music',
  video: 'Video',
  x: 'X',
  check: 'Check',
  palette: 'Palette',
  moon: 'Moon',
  sun: 'Sun',
  'hard-drive': 'HardDrive',
  clock: 'Clock',
  history: 'History',
  'refresh-cw': 'RefreshCw',
  plus: 'Plus',
  'arrow-down-to-line': 'ArrowDownToLine',
  'arrow-up-to-line': 'ArrowUpToLine',
  heart: 'Heart',
  'folder-sync': 'FolderSync',
  'folder-x': 'FolderX',
  'archive': 'Archive',
  'file': 'File',
  'music-2': 'Music2',
  'film': 'Film',
  'plane': 'Plane',
  'file-archive': 'FileArchive',
  'file-audio': 'FileAudio',
  'file-code': 'FileCode',
  'file-image': 'FileImage',
  'file-spreadsheet': 'FileSpreadsheet',
  'file-video': 'FileVideo',
  'sun-medium': 'SunMedium',
  'key-round': 'KeyRound',
  wrench: 'Wrench',
  maximize: 'Maximize',
  minimize: 'Minimize',
  'audio-lines': 'AudioLines',
  captions: 'Captions',
  'package-open': 'PackageOpen',
  'circle-check': 'CheckCircle2',
  'arrow-up': 'ArrowUp',
  // Visor/editor de PDF
  hand: 'Hand',
  eye: 'Eye',
  highlighter: 'Highlighter',
  underline: 'Underline',
  strikethrough: 'Strikethrough',
  'pen-line': 'PenLine',
  type: 'Type',
  'sticky-note': 'StickyNote',
  signature: 'Signature',
  files: 'Files',
  'text-cursor-input': 'TextCursorInput',
  'undo-2': 'Undo2',
  save: 'Save',
  'zoom-in': 'ZoomIn',
  'zoom-out': 'ZoomOut',
  'rotate-cw': 'RotateCw',
  'rotate-ccw': 'RotateCcw',
  'chevron-left': 'ChevronLeft',
  minus: 'Minus',
  'arrow-down': 'ArrowDown',
  combine: 'Combine',
  'file-plus': 'FilePlus'
}

/* ---------- lectura de los iconos de Lucide ---------- */

function loadIcon(slug) {
  const file = join(iconsDir, `${slug}.js`)
  if (!existsSync(file)) throw new Error(`no existe el icono lucide '${slug}' (${file})`)
  const src = readFileSync(file, 'utf8')
  const match = src.match(/const __iconNode = (\[[\s\S]*?\]);/)
  if (!match) throw new Error(`no se pudo leer __iconNode de '${slug}'`)
  return new Function(`return ${match[1]}`)()
}

/* ---------- geometría: cada elemento -> path data ---------- */

const num = (v, fallback = 0) => (v === undefined ? fallback : Number(v))

function elementToPath([tag, attrs = {}]) {
  switch (tag) {
    case 'path':
      return attrs.d
    case 'circle': {
      const cx = num(attrs.cx)
      const cy = num(attrs.cy)
      const r = num(attrs.r)
      return `M ${cx - r} ${cy} a ${r} ${r} 0 1 0 ${2 * r} 0 a ${r} ${r} 0 1 0 ${-2 * r} 0 Z`
    }
    case 'ellipse': {
      const cx = num(attrs.cx)
      const cy = num(attrs.cy)
      const rx = num(attrs.rx)
      const ry = num(attrs.ry)
      return `M ${cx - rx} ${cy} a ${rx} ${ry} 0 1 0 ${2 * rx} 0 a ${rx} ${ry} 0 1 0 ${-2 * rx} 0 Z`
    }
    case 'rect': {
      const x = num(attrs.x)
      const y = num(attrs.y)
      const w = num(attrs.width)
      const h = num(attrs.height)
      const rx = num(attrs.rx, 0)
      const ry = num(attrs.ry, rx)
      if (!rx && !ry) return `M ${x} ${y} H ${x + w} V ${y + h} H ${x} Z`
      return [
        `M ${x + rx} ${y}`,
        `H ${x + w - rx}`,
        `A ${rx} ${ry} 0 0 1 ${x + w} ${y + ry}`,
        `V ${y + h - ry}`,
        `A ${rx} ${ry} 0 0 1 ${x + w - rx} ${y + h}`,
        `H ${x + rx}`,
        `A ${rx} ${ry} 0 0 1 ${x} ${y + h - ry}`,
        `V ${y + ry}`,
        `A ${rx} ${ry} 0 0 1 ${x + rx} ${y}`,
        'Z'
      ].join(' ')
    }
    case 'line':
      return `M ${num(attrs.x1)} ${num(attrs.y1)} L ${num(attrs.x2)} ${num(attrs.y2)}`
    case 'polyline':
    case 'polygon': {
      const points = String(attrs.points)
        .trim()
        .split(/[\s,]+/)
        .map(Number)
      if (points.length < 4) return ''
      let out = `M ${points[0]} ${points[1]}`
      for (let i = 2; i < points.length; i += 2) out += ` L ${points[i]} ${points[i + 1]}`
      return tag === 'polygon' ? out + ' Z' : out
    }
    default:
      throw new Error(`elemento SVG no soportado: ${tag}`)
  }
}

/* ---------- parser de path data ---------- */

function tokenize(d) {
  const tokens = []
  const re = /([MmLlHhVvCcSsQqTtAaZz])|(-?(?:\d*\.\d+|\d+\.?)(?:[eE][-+]?\d+)?)/g
  let m
  while ((m = re.exec(d))) tokens.push(m[1] ? { cmd: m[1] } : { num: Number(m[2]) })
  return tokens
}

const f = (v) => (Number.isInteger(v) ? v.toFixed(1) : String(Number(v.toFixed(4))))

function pathToKotlin(d, indent) {
  const tokens = tokenize(d)
  const lines = []
  let i = 0
  let cx = 0
  let cy = 0
  let startX = 0
  let startY = 0
  let prevCubic = null
  let prevQuad = null
  let cmd = null

  const read = () => tokens[i++].num
  const push = (line) => lines.push(`${indent}${line}`)

  while (i < tokens.length) {
    if (tokens[i].cmd) cmd = tokens[i++].cmd
    if (cmd === undefined) break
    const rel = cmd === cmd.toLowerCase()
    const upper = cmd.toUpperCase()
    const ox = rel ? cx : 0
    const oy = rel ? cy : 0
    const has = i < tokens.length && tokens[i].num !== undefined

    switch (upper) {
      case 'M': {
        if (!has) break
        const x = read() + ox
        const y = read() + oy
        push(`moveTo(${f(x)}f, ${f(y)}f)`)
        cx = x
        cy = y
        startX = x
        startY = y
        cmd = rel ? 'l' : 'L'
        prevCubic = prevQuad = null
        break
      }
      case 'L': {
        const x = read() + ox
        const y = read() + oy
        push(`lineTo(${f(x)}f, ${f(y)}f)`)
        cx = x
        cy = y
        prevCubic = prevQuad = null
        break
      }
      case 'H': {
        const x = read() + ox
        push(`lineTo(${f(x)}f, ${f(cy)}f)`)
        cx = x
        prevCubic = prevQuad = null
        break
      }
      case 'V': {
        const y = read() + oy
        push(`lineTo(${f(cx)}f, ${f(y)}f)`)
        cy = y
        prevCubic = prevQuad = null
        break
      }
      case 'C': {
        const x1 = read() + ox
        const y1 = read() + oy
        const x2 = read() + ox
        const y2 = read() + oy
        const x = read() + ox
        const y = read() + oy
        push(`curveTo(${f(x1)}f, ${f(y1)}f, ${f(x2)}f, ${f(y2)}f, ${f(x)}f, ${f(y)}f)`)
        prevCubic = [x2, y2]
        prevQuad = null
        cx = x
        cy = y
        break
      }
      case 'S': {
        const x2 = read() + ox
        const y2 = read() + oy
        const x = read() + ox
        const y = read() + oy
        push(
          `reflectiveCurveTo(${f(x2)}f, ${f(y2)}f, ${f(x)}f, ${f(y)}f)`
        )
        prevCubic = [x2, y2]
        prevQuad = null
        cx = x
        cy = y
        break
      }
      case 'Q': {
        const x1 = read() + ox
        const y1 = read() + oy
        const x = read() + ox
        const y = read() + oy
        push(`quadTo(${f(x1)}f, ${f(y1)}f, ${f(x)}f, ${f(y)}f)`)
        prevQuad = [x1, y1]
        prevCubic = null
        cx = x
        cy = y
        break
      }
      case 'T': {
        const x = read() + ox
        const y = read() + oy
        push(`reflectiveQuadTo(${f(x)}f, ${f(y)}f)`)
        prevQuad = null
        prevCubic = null
        cx = x
        cy = y
        break
      }
      case 'A': {
        const rx = read()
        const ry = read()
        const rot = read()
        const large = read()
        const sweep = read()
        const x = read() + ox
        const y = read() + oy
        if (rot !== 0) {
          // Lucide no gira arcos; si aparece, se aproxima a una línea recta.
          push(`lineTo(${f(x)}f, ${f(y)}f)`)
        } else {
          push(
            `arcTo(${f(rx)}f, ${f(ry)}f, 0f, ${large ? 'true' : 'false'}, ${sweep ? 'true' : 'false'}, ${f(x)}f, ${f(y)}f)`
          )
        }
        cx = x
        cy = y
        prevCubic = prevQuad = null
        break
      }
      case 'Z': {
        push('close()')
        cx = startX
        cy = startY
        prevCubic = prevQuad = null
        break
      }
      default:
        throw new Error(`comando de path no soportado: ${cmd}`)
    }
  }
  return lines.join('\n')
}

/* ---------- generar el archivo Kotlin ---------- */

const blocks = []

function vectorBlock(name, nodes, fillAlpha) {
  const paths = nodes
    .map(elementToPath)
    .filter(Boolean)
    .map((d) => {
      const fill = fillAlpha === null ? '' : `            fill = SolidColor(Color.Black),\n            fillAlpha = ${fillAlpha}f,\n`
      return `        path(
${fill}            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
${pathToKotlin(d, '            ')}
        }`
    })
    .join('\n')

  return `val Lucide${name}: ImageVector by lazy {
    ImageVector.Builder(
        name = "Lucide${name}",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
${paths}
    }.build()
}`
}

for (const [slug, name] of Object.entries(ICONS)) {
  blocks.push(vectorBlock(name, loadIcon(slug), null))
}

// Variantes con relleno: el PC pinta las carpetas con el acento al 25 % y las
// estrellas de favoritos rellenas de ámbar.
const FILLED = {
  folder: [0.28, 'FolderFilled'],
  star: [1.0, 'StarFilled']
}
for (const [slug, [alpha, name]] of Object.entries(FILLED)) {
  blocks.push(vectorBlock(name, loadIcon(slug), alpha))
}

const header = `package com.tgplusdrive.app.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

// ARCHIVO GENERADO. No editar a mano.
// Iconos Lucide (ISC) convertidos desde node_modules/lucide-react.
// Regenerar: npm.cmd run android:icons

`

const baseDir = join(root, 'android', 'app', 'src', 'main', 'java', 'com', 'tgplusdrive', 'app', 'ui')
if (!existsSync(join(root, 'android', 'app'))) {
  console.error('No existe android/app. Crea primero el proyecto Android.')
  process.exit(1)
}
const outPath = join(baseDir, 'icons', 'Lucide.kt')
mkdirSync(dirname(outPath), { recursive: true })

writeFileSync(outPath, header + blocks.join('\n\n') + '\n', 'utf8')
console.log(`OK ${Object.keys(ICONS).length} iconos -> ${outPath.replace(root + '\\\\', '')}`)
