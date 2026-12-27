import fontkit from '@pdf-lib/fontkit'
import {
  LineCapStyle,
  PDFCheckBox,
  PDFDocument,
  PDFDropdown,
  PDFFont,
  PDFForm,
  PDFOptionList,
  PDFPage,
  PDFRadioGroup,
  PDFTextField,
  degrees,
  rgb,
  type RGB
} from 'pdf-lib'
import type {
  FormFieldInfo,
  NoteAnnotation,
  PageConverter,
  PageEntry,
  PdfAnnotation
} from './types'

export interface BuildPdfParams {
  baseSourceKey: string
  sources: Record<string, Uint8Array>
  pages: PageEntry[]
  annotations: PdfAnnotation[]
  converters: Record<string, PageConverter>
  formValues: Record<string, string | boolean>
  fontBytes?: ArrayBuffer
  /** Cuando se indica, solo se incluyen esas páginas en un documento nuevo. */
  onlyPageKeys?: string[]
}

function parseColor(hex: string): RGB {
  const clean = hex.replace('#', '').trim()
  const full =
    clean.length === 3
      ? clean
          .split('')
          .map((c) => c + c)
          .join('')
      : clean.padEnd(6, '0').slice(0, 6)
  const value = parseInt(full, 16)
  if (!Number.isFinite(value)) return rgb(0, 0, 0)
  return rgb(((value >> 16) & 255) / 255, ((value >> 8) & 255) / 255, (value & 255) / 255)
}

function normalizeAngle(angle: number): number {
  return ((angle % 360) + 360) % 360
}

function dataUrlBytes(png: string): Uint8Array {
  const base64 = png.includes(',') ? png.slice(png.indexOf(',') + 1) : png
  const binary = atob(base64)
  const out = new Uint8Array(binary.length)
  for (let i = 0; i < binary.length; i++) out[i] = binary.charCodeAt(i)
  return out
}

/** Parte un texto en líneas que caben en `maxWidth` usando la fuente indicada. */
export function wrapText(
  text: string,
  widthOf: (s: string) => number,
  maxWidth: number
): string[] {
  const out: string[] = []
  for (const paragraph of text.replace(/\r\n?/g, '\n').split('\n')) {
    if (paragraph.length === 0) {
      out.push('')
      continue
    }
    const words = paragraph.split(/(\s+)/)
    let line = ''
    const pushLine = (): void => {
      if (line.trim().length > 0 || out.length === 0) out.push(line.replace(/\s+$/, ''))
      line = ''
    }
    for (const token of words) {
      if (token.length === 0) continue
      if (/^\s+$/.test(token)) {
        if (line.length > 0 && !line.endsWith(' ')) line += ' '
        continue
      }
      const candidate = line + token
      if (widthOf(candidate) <= maxWidth) {
        line = candidate
        continue
      }
      if (line.trim().length > 0) pushLine()
      if (widthOf(token) <= maxWidth) {
        line = token
        continue
      }
      // Palabra más larga que la línea: partir por caracteres.
      let chunk = ''
      for (const ch of token) {
        if (chunk.length > 0 && widthOf(chunk + ch) > maxWidth) {
          out.push(chunk)
          chunk = ch
        } else {
          chunk += ch
        }
      }
      line = chunk
    }
    if (line.length > 0 || words.length === 0) out.push(line.replace(/\s+$/, ''))
  }
  return out.length > 0 ? out : ['']
}

async function drawAnnotations(
  doc: PDFDocument,
  pages: PageEntry[],
  annotations: PdfAnnotation[],
  converters: Record<string, PageConverter>,
  font: PDFFont | undefined
): Promise<void> {
  const indexByKey = new Map<string, number>()
  pages.forEach((p, i) => indexByKey.set(p.key, i))

  for (const ann of annotations) {
    const pageIndex = indexByKey.get(ann.pageKey)
    if (pageIndex === undefined) continue
    const converter = converters[ann.pageKey]
    if (!converter) continue
    const page = doc.getPage(pageIndex)
    const color = parseColor('color' in ann ? ann.color : '#111827')
    const angle = converter.angleDeg

    if (ann.kind === 'highlight') {
      const a = converter.toPdf(ann.rect.x, ann.rect.y)
      const b = converter.toPdf(ann.rect.x + ann.rect.w, ann.rect.y + ann.rect.h)
      const x = Math.min(a.x, b.x)
      const y = Math.min(a.y, b.y)
      const w = Math.abs(b.x - a.x)
      const h = Math.abs(b.y - a.y)
      page.drawRectangle({ x, y, width: w, height: h, color, opacity: 0.35, borderWidth: 0 })
    } else if (ann.kind === 'underline' || ann.kind === 'strike') {
      const baseY = ann.kind === 'underline' ? ann.rect.y + ann.rect.h - 0.6 : ann.rect.y + ann.rect.h / 2
      const a = converter.toPdf(ann.rect.x, baseY)
      const b = converter.toPdf(ann.rect.x + ann.rect.w, baseY)
      page.drawLine({
        start: a,
        end: b,
        thickness: 1.6,
        color,
        opacity: 0.9,
        lineCap: LineCapStyle.Round
      })
    } else if (ann.kind === 'pen') {
      if (ann.points.length < 2) continue
      for (let i = 1; i < ann.points.length; i++) {
        const p1 = ann.points[i - 1]
        const p2 = ann.points[i]
        if (Math.hypot(p2.x - p1.x, p2.y - p1.y) < 0.05) continue
        page.drawLine({
          start: converter.toPdf(p1.x, p1.y),
          end: converter.toPdf(p2.x, p2.y),
          thickness: Math.max(0.6, ann.width),
          color,
          opacity: 0.95,
          lineCap: LineCapStyle.Round
        })
      }
    } else if (ann.kind === 'text') {
      if (!font) continue
      const clean = ann.text.trim()
      if (!clean) continue
      const size = Math.max(6, Math.min(96, ann.size))
      const lineHeight = size * 1.32
      const usableWidth = Math.max(
        size * 2,
        Math.min(converter.baseWidth * 0.9, converter.baseWidth - ann.x - 6)
      )
      const lines = wrapText(clean, (s) => font.widthOfTextAtSize(s, size), usableWidth)
      lines.forEach((line, i) => {
        if (!line) return
        const baseY = ann.y + size * 0.82 + i * lineHeight
        const p = converter.toPdf(ann.x, baseY)
        page.drawText(line, {
          x: p.x,
          y: p.y,
          size,
          font,
          color,
          rotate: degrees(angle)
        })
      })
    } else if (ann.kind === 'note') {
      drawNote(page, converter, ann, font)
    } else if (ann.kind === 'signature') {
      try {
        const png = dataUrlBytes(ann.png)
        const image = await doc.embedPng(png)
        const bl = converter.toPdf(ann.x, ann.y + ann.h)
        page.drawImage(image, {
          x: bl.x,
          y: bl.y,
          width: ann.w,
          height: ann.h,
          rotate: degrees(angle)
        })
      } catch {
        /* Firma corrupta: se omite. */
      }
    }
  }
}

function drawNote(
  page: PDFPage,
  converter: PageConverter,
  ann: NoteAnnotation,
  font: PDFFont | undefined
): void {
  const clean = ann.text.trim()
  if (!clean || !font) return
  const fontSize = Math.max(8.5, Math.min(18, Math.min(converter.baseWidth, converter.baseHeight) * 0.021))
  const pad = fontSize * 0.65
  const maxTextWidth = Math.max(48, converter.baseWidth * 0.34)
  const lines = wrapText(clean, (s) => font.widthOfTextAtSize(s, fontSize), maxTextWidth)
  const lineHeight = fontSize * 1.35
  const widest = lines.reduce((max, line) => Math.max(max, font.widthOfTextAtSize(line, fontSize)), 0)
  const boxW = Math.min(maxTextWidth, Math.max(widest, fontSize * 2)) + pad * 2
  const boxH = lines.length * lineHeight + pad * 2
  const left = Math.min(Math.max(0, ann.x), Math.max(0, converter.baseWidth - boxW))
  const top = Math.min(Math.max(0, ann.y), Math.max(0, converter.baseHeight - boxH))
  const p1 = converter.toPdf(left, top)
  const p2 = converter.toPdf(left + boxW, top + boxH)
  const x = Math.min(p1.x, p2.x)
  const y = Math.min(p1.y, p2.y)
  const w = Math.abs(p2.x - p1.x)
  const h = Math.abs(p2.y - p1.y)
  page.drawRectangle({
    x,
    y,
    width: w,
    height: h,
    color: rgb(0xfe / 255, 0xf0 / 255, 0x8a / 255),
    opacity: 0.93,
    borderColor: rgb(0xca / 255, 0x8a / 255, 0x04 / 255),
    borderWidth: 1,
    borderOpacity: 0.93
  })
  const angle = converter.angleDeg
  const textColor = rgb(0x71 / 255, 0x3f / 255, 0x12 / 255)
  lines.forEach((line, i) => {
    if (!line) return
    const baseY = top + pad + fontSize * 0.82 + i * lineHeight
    const p = converter.toPdf(left + pad, baseY)
    page.drawText(line, {
      x: p.x,
      y: p.y,
      size: fontSize,
      font,
      color: textColor,
      rotate: degrees(angle)
    })
  })
}

function applyFormValues(form: PDFForm, formValues: Record<string, string | boolean>): boolean {
  let changed = false
  for (const [name, rawValue] of Object.entries(formValues)) {
    const field = form.getFieldMaybe(name)
    if (!field || field.isReadOnly()) continue
    try {
      if (field instanceof PDFTextField) {
        const value = typeof rawValue === 'boolean' ? (rawValue ? 'Sí' : '') : rawValue
        if (field.getText() !== value) {
          field.setText(value)
          changed = true
        }
      } else if (field instanceof PDFCheckBox) {
        const on = rawValue === true || rawValue === 'true' || rawValue === 'on' || rawValue === '1'
        if (field.isChecked() !== on) {
          if (on) field.check()
          else field.uncheck()
          changed = true
        }
      } else if (field instanceof PDFDropdown || field instanceof PDFOptionList) {
        const value = typeof rawValue === 'string' ? rawValue : ''
        if (!value) continue
        const selected = field.getSelected()
        if (selected[0] !== value) {
          field.select(value)
          changed = true
        }
      } else if (field instanceof PDFRadioGroup) {
        const value = typeof rawValue === 'string' ? rawValue : ''
        if (!value) continue
        if (field.getSelected() !== value && field.getOptions().includes(value)) {
          field.select(value)
          changed = true
        }
      }
    } catch {
      /* Campo problemático: se conserva tal cual. */
    }
  }
  return changed
}

async function embedNotoFont(doc: PDFDocument, fontBytes?: ArrayBuffer): Promise<PDFFont | undefined> {
  if (!fontBytes) return undefined
  try {
    doc.registerFontkit(fontkit)
    return await doc.embedFont(fontBytes, { subset: true })
  } catch {
    return undefined
  }
}

/**
 * Construye los bytes finales del PDF: aplica orden/rotación/borrado de páginas,
 * los PDF añadidos, las anotaciones dibujadas y los formularios rellenados.
 * Si no se extrae, conserva el documento base (y su AcroForm) en lo posible.
 */
export async function buildEditedPdf(params: BuildPdfParams): Promise<Uint8Array> {
  const { sources, pages, annotations, converters, formValues, fontBytes, onlyPageKeys } = params
  const extract = Array.isArray(onlyPageKeys)
  const selectedPages = extract ? pages.filter((p) => onlyPageKeys!.includes(p.key)) : pages
  if (selectedPages.length === 0) throw new Error('No hay páginas para guardar')

  const includedAnnotations = extract
    ? annotations.filter((a) => onlyPageKeys!.includes(a.pageKey))
    : annotations

  let doc: PDFDocument
  const pageObjs = new Map<string, PDFPage>()
  const origRotations = new Map<string, number>()

  if (extract) {
    doc = await PDFDocument.create()
    const bySource = new Map<string, PageEntry[]>()
    for (const entry of selectedPages) {
      const list = bySource.get(entry.sourceKey) ?? []
      list.push(entry)
      bySource.set(entry.sourceKey, list)
    }
    for (const [sourceKey, entries] of bySource) {
      const srcBytes = sources[sourceKey]
      if (!srcBytes) throw new Error('Falta el PDF de origen')
      const srcDoc = await PDFDocument.load(srcBytes, { ignoreEncryption: true, updateMetadata: false })
      const indices = entries.map((e) => e.pageIndex)
      const copied = await doc.copyPages(srcDoc, indices)
      entries.forEach((entry, i) => {
        const page = copied[i]
        pageObjs.set(entry.key, page)
        origRotations.set(entry.key, normalizeAngle(page.getRotation().angle))
      })
    }
    selectedPages.forEach((entry, index) => {
      const page = pageObjs.get(entry.key)
      if (!page) throw new Error('Página no válida')
      doc.insertPage(index, page)
    })
  } else {
    const baseBytes = sources[params.baseSourceKey]
    if (!baseBytes) throw new Error('Falta el PDF original')
    doc = await PDFDocument.load(baseBytes, { ignoreEncryption: true, updateMetadata: false })
    const originalPages = doc.getPages()
    const baseEntries = selectedPages.filter((p) => p.sourceKey === params.baseSourceKey)
    for (const entry of baseEntries) {
      const page = originalPages[entry.pageIndex]
      if (!page) throw new Error('Página no válida')
      pageObjs.set(entry.key, page)
      origRotations.set(entry.key, normalizeAngle(page.getRotation().angle))
    }
    // Copiar las páginas de los PDF añadidos antes de tocar el documento base.
    const bySource = new Map<string, PageEntry[]>()
    for (const entry of selectedPages) {
      if (entry.sourceKey === params.baseSourceKey) continue
      const list = bySource.get(entry.sourceKey) ?? []
      list.push(entry)
      bySource.set(entry.sourceKey, list)
    }
    for (const [sourceKey, entries] of bySource) {
      const srcBytes = sources[sourceKey]
      if (!srcBytes) throw new Error('Falta un PDF añadido')
      const srcDoc = await PDFDocument.load(srcBytes, { ignoreEncryption: true, updateMetadata: false })
      const indices = entries.map((e) => e.pageIndex)
      const copied = await doc.copyPages(srcDoc, indices)
      entries.forEach((entry, i) => {
        const page = copied[i]
        pageObjs.set(entry.key, page)
        origRotations.set(entry.key, normalizeAngle(page.getRotation().angle))
      })
    }
    const baseCount = originalPages.length
    for (let i = baseCount - 1; i >= 0; i--) doc.removePage(i)
    selectedPages.forEach((entry, index) => {
      const page = pageObjs.get(entry.key)
      if (!page) throw new Error('Página no válida')
      doc.insertPage(index, page)
    })
  }

  // Rotaciones definitivas de cada página.
  selectedPages.forEach((entry, index) => {
    const page = doc.getPage(index)
    const orig = origRotations.get(entry.key) ?? 0
    page.setRotation(degrees(normalizeAngle(orig + entry.rotation)))
  })

  const font = await embedNotoFont(doc, fontBytes)
  await drawAnnotations(doc, selectedPages, includedAnnotations, converters, font)

  let formUpdated = false
  if (!extract && Object.keys(formValues).length > 0) {
    try {
      const form = doc.getForm()
      if (applyFormValues(form, formValues)) {
        form.updateFieldAppearances(font ?? undefined)
        formUpdated = true
      }
    } catch {
      /* Sin formulario o formulario no soportado. */
    }
  }

  const saved = await doc.save({ updateFieldAppearances: !formUpdated, useObjectStreams: true })
  return new Uint8Array(saved)
}

export interface FormDataResult {
  fields: FormFieldInfo[]
  /** fieldName -> (nombre de estado del widget /On -> opción que espera pdf-lib). */
  radioMaps: Record<string, Record<string, string>>
}

/** Lee la información de los campos de formulario (tipos, opciones y valores). */
export async function readFormData(bytes: Uint8Array): Promise<FormDataResult> {
  const empty: FormDataResult = { fields: [], radioMaps: {} }
  try {
    const doc = await PDFDocument.load(bytes, { ignoreEncryption: true, updateMetadata: false })
    const form = doc.getForm()
    const out: FormFieldInfo[] = []
    const radioMaps: Record<string, Record<string, string>> = {}
    for (const field of form.getFields()) {
      const name = field.getName()
      const readOnly = field.isReadOnly()
      if (field instanceof PDFTextField) {
        out.push({ name, kind: 'text', options: [], value: field.getText() ?? '', readOnly })
      } else if (field instanceof PDFCheckBox) {
        out.push({ name, kind: 'checkbox', options: [], value: field.isChecked(), readOnly })
      } else if (field instanceof PDFRadioGroup) {
        const onValues = field.acroField.getOnValues().map((v) => v.decodeText())
        const exports = field.acroField.getExportValues()?.map((v) => v.decodeText())
        const options = exports ?? onValues
        const map: Record<string, string> = {}
        onValues.forEach((on, i) => {
          map[on] = options[i] ?? on
        })
        radioMaps[name] = map
        out.push({
          name,
          kind: 'radio',
          options,
          value: field.getSelected() ?? '',
          readOnly
        })
      } else if (field instanceof PDFDropdown) {
        out.push({
          name,
          kind: 'dropdown',
          options: field.getOptions(),
          value: field.getSelected()[0] ?? '',
          readOnly
        })
      } else if (field instanceof PDFOptionList) {
        out.push({
          name,
          kind: 'optionlist',
          options: field.getOptions(),
          value: field.getSelected()[0] ?? '',
          readOnly
        })
      } else {
        out.push({ name, kind: 'other', options: [], value: '', readOnly })
      }
    }
    return { fields: out, radioMaps }
  } catch {
    return empty
  }
}
