#!/usr/bin/env node
/*
 * Genera el tema de Android a partir de shared/design-tokens.json y comprueba
 * que el PC (styles.css + types.ts) sigue usando exactamente los mismos
 * colores. Así las dos apps no se separan con el tiempo.
 *
 * Uso: npm.cmd run android:tokens   (o node scripts/gen-android-theme.mjs)
 */
import { readFileSync, writeFileSync, existsSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = join(dirname(fileURLToPath(import.meta.url)), '..')
const tokensPath = join(root, 'shared', 'design-tokens.json')
const tokens = JSON.parse(readFileSync(tokensPath, 'utf8'))

const problems = []

/* ---------- 1. Validar el PC contra los tokens ---------- */

const cssPath = join(root, 'src', 'renderer', 'src', 'styles.css')
const css = readFileSync(cssPath, 'utf8')
const cssBlocks = new Map()
const blockRe = /html\[data-accent='([a-z]+)'\]\s*\{([^}]*)\}/g
for (const match of css.matchAll(blockRe)) {
  const body = match[2]
  const read = (name) => {
    const found = body.match(new RegExp(`--gd-${name}:\\s*([0-9]+)\\s+([0-9]+)\\s+([0-9]+)`))
    return found ? [Number(found[1]), Number(found[2]), Number(found[3])] : null
  }
  cssBlocks.set(match[1], {
    accentRgb: read('accent'),
    softRgb: read('accent-soft'),
    darkRgb: read('accent-dark')
  })
}

for (const palette of tokens.palettes) {
  if (palette.id === 'blue') continue // el azul también vive en :root
  const block = cssBlocks.get(palette.id)
  if (!block) {
    problems.push(`styles.css no tiene el bloque html[data-accent='${palette.id}']`)
    continue
  }
  for (const key of ['accentRgb', 'softRgb', 'darkRgb']) {
    const a = JSON.stringify(block[key])
    const b = JSON.stringify(palette[key])
    if (a !== b) problems.push(`styles.css ${palette.id}.${key} = ${a} pero el token dice ${b}`)
  }
}

const typesPath = join(root, 'src', 'shared', 'types.ts')
const types = readFileSync(typesPath, 'utf8')
const paletteList = types.match(/ACCENT_PALETTES\s*=\s*\[([^\]]*)\]/)
if (!paletteList) {
  problems.push('no se encontró ACCENT_PALETTES en src/shared/types.ts')
} else {
  const ids = [...paletteList[1].matchAll(/'([a-z]+)'/g)].map((m) => m[1])
  const expected = tokens.palettes.map((p) => p.id)
  if (JSON.stringify(ids) !== JSON.stringify(expected)) {
    problems.push(`orden/ids de ACCENT_PALETTES (${ids.join(', ')}) != tokens (${expected.join(', ')})`)
  }
}

if (problems.length) {
  console.error('Los tokens y el PC no coinciden:')
  for (const p of problems) console.error('  - ' + p)
  process.exit(1)
}

/* ---------- 2. Generar GdTokens.kt ---------- */

const hex = (rgb) =>
  '0xFF' + rgb.map((v) => v.toString(16).padStart(2, '0')).join('').toUpperCase()

const color = (rgb) => `Color(${hex(rgb)})`

const paletteLines = tokens.palettes
  .map(
    (p) =>
      `    GdPalette(\n        id = "${p.id}",\n        label = "${p.label}",\n        accent = ${color(p.accentRgb)},\n        soft = ${color(p.softRgb)},\n        dark = ${color(p.darkRgb)}\n    )`
  )
  .join(',\n')

const colorFields = Object.keys(tokens.colors.light)
const colorClass = colorFields
  .map((key) => `    val ${key}: Color`)
  .join(',\n')

const colorsFor = (mode) =>
  colorFields
    .map((key) => `    ${key} = ${color(hexToRgb(tokens.colors[mode][key]))}`)
    .join(',\n')

function hexToRgb(value) {
  const m = value.replace('#', '')
  return [parseInt(m.slice(0, 2), 16), parseInt(m.slice(2, 4), 16), parseInt(m.slice(4, 6), 16)]
}

const kt = `package com.tgplusdrive.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ARCHIVO GENERADO. No editar a mano.
// Fuente: shared/design-tokens.json  ·  Regenerar: npm.cmd run android:tokens
// Estos valores son los mismos que usa el PC para que la apariencia coincida.

data class GdPalette(
    val id: String,
    val label: String,
    val accent: Color,
    val soft: Color,
    val dark: Color
)

val GdPalettes: List<GdPalette> = listOf(
${paletteLines}
)

fun gdPalette(id: String): GdPalette = GdPalettes.firstOrNull { it.id == id } ?: GdPalettes.first()

data class GdColors(
${colorClass}
)

val GdLight = GdColors(
${colorsFor('light')}
)

val GdDark = GdColors(
${colorsFor('dark')}
)

object GdRadii {
    val card = ${tokens.radii.card}.dp
    val thumb = ${tokens.radii.thumb}.dp
    val control = ${tokens.radii.control}.dp
    val pill = ${tokens.radii.pill}.dp
}

object GdSpacing {
    val cardPadding = ${tokens.spacing.cardPadding}.dp
    val gutter = ${tokens.spacing.gutter}.dp
    val page = ${tokens.spacing.page}.dp
    val thumbHeight = ${tokens.spacing.thumbHeight}.dp
    val iconSize = ${tokens.spacing.iconSize}.dp
    val sidebar = ${tokens.spacing.sidebar}.dp
    val minTile = ${tokens.grid.minTile}.dp
    val minTileWide = ${tokens.grid.minTileWide}.dp
}

object GdType {
    val micro = ${tokens.typography.size.micro}.sp
    val badge = ${tokens.typography.size.badge}.sp
    val small = ${tokens.typography.size.small}.sp
    val body = ${tokens.typography.size.body}.sp
    val title = ${tokens.typography.size.title}.sp
    val header = ${tokens.typography.size.header}.sp
}

/** Opacidad del degradado de acento del fondo, igual que .gd-app-bg. */
object GdBackground {
    const val LIGHT_PRIMARY = ${tokens.appBackground.lightAlpha[0]}f
    const val LIGHT_SECONDARY = ${tokens.appBackground.lightAlpha[1]}f
    const val DARK_PRIMARY = ${tokens.appBackground.darkAlpha[0]}f
    const val DARK_SECONDARY = ${tokens.appBackground.darkAlpha[1]}f
}
`

const outPath = join(
  root,
  'android',
  'app',
  'src',
  'main',
  'java',
  'com',
  'tgplusdrive',
  'app',
  'ui',
  'theme',
  'GdTokens.kt'
)

if (!existsSync(dirname(outPath))) {
  console.error('No existe android/app/src/main/java/com/tgplusdrive/app/ui/theme; crea primero el proyecto Android.')
  process.exit(1)
}

writeFileSync(outPath, kt, 'utf8')
console.log(`OK ${tokens.palettes.length} paletas · ${outPath.replace(root + '\\\\', '')}`)
console.log('PC y tokens coinciden (styles.css + ACCENT_PALETTES).')
