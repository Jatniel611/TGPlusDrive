import type { PDFDocumentProxy } from 'pdfjs-dist'

export type PdfTool =
  | 'read'
  | 'highlight'
  | 'underline'
  | 'strike'
  | 'pen'
  | 'text'
  | 'note'
  | 'signature'

export interface Pt {
  x: number
  y: number
}

/** Rectángulo en el espacio visual base de la página (escala 1, rotación propia). */
export interface BaseRect {
  x: number
  y: number
  w: number
  h: number
}

interface AnnotationBase {
  id: string
  /** key de la entrada de página (PageEntry.key). */
  pageKey: string
}

export interface HighlightAnnotation extends AnnotationBase {
  kind: 'highlight' | 'underline' | 'strike'
  color: string
  rect: BaseRect
}

export interface InkAnnotation extends AnnotationBase {
  kind: 'pen'
  color: string
  width: number
  points: Pt[]
}

export interface TextAnnotation extends AnnotationBase {
  kind: 'text'
  color: string
  x: number
  y: number
  text: string
  size: number
}

export interface NoteAnnotation extends AnnotationBase {
  kind: 'note'
  x: number
  y: number
  text: string
}

export interface SignatureAnnotation extends AnnotationBase {
  kind: 'signature'
  x: number
  y: number
  w: number
  h: number
  /** PNG en data URL. */
  png: string
}

export type PdfAnnotation =
  | HighlightAnnotation
  | InkAnnotation
  | TextAnnotation
  | NoteAnnotation
  | SignatureAnnotation

/** Documento de origen cargado en pdf.js (el original o un PDF añadido). */
export interface PdfSource {
  key: string
  bytes: Uint8Array
  doc: PDFDocumentProxy
  pageCount: number
}

/** Página visible del documento de trabajo. */
export interface PageEntry {
  key: string
  sourceKey: string
  pageIndex: number
  /** Rotación adicional del usuario (0/90/180/270). No altera las anotaciones. */
  rotation: number
}

export interface PageConverter {
  /** Convierte un punto del espacio visual base (rotación propia) a coordenadas PDF. */
  toPdf(x: number, y: number): Pt
  /** Ángulo en grados para que un texto/imagen quede horizontal en pantalla. */
  angleDeg: number
  baseWidth: number
  baseHeight: number
}

export interface FormFieldInfo {
  name: string
  kind: 'text' | 'checkbox' | 'radio' | 'dropdown' | 'optionlist' | 'other'
  options: string[]
  value: string | boolean
  readOnly: boolean
}

/** Anotación recién creada, antes de asignarle id y página. */
export type NewAnnotation =
  | Omit<HighlightAnnotation, 'id' | 'pageKey'>
  | Omit<InkAnnotation, 'id' | 'pageKey'>
  | Omit<TextAnnotation, 'id' | 'pageKey'>
  | Omit<NoteAnnotation, 'id' | 'pageKey'>
  | Omit<SignatureAnnotation, 'id' | 'pageKey'>

/** Widget de formulario tal como lo dibuja pdf.js sobre la página base. */
export interface PdfWidgetInfo {
  id: string
  fieldName: string
  kind: 'text' | 'checkbox' | 'radio' | 'dropdown' | 'optionlist' | 'button' | 'other'
  rect: BaseRect
  readOnly: boolean
  multiline?: boolean
  exportValue?: string
  buttonValue?: string
  initialValue?: string
  initialChecked?: boolean
  options: Array<{ exportValue: string; displayValue: string }>
}

export const INK_PALETTE: Array<{ name: string; color: string }> = [
  { name: 'Amarillo', color: '#facc15' },
  { name: 'Azul', color: '#2563eb' },
  { name: 'Rojo', color: '#dc2626' },
  { name: 'Negro', color: '#111827' },
  { name: 'Verde', color: '#059669' },
  { name: 'Naranja', color: '#ea580c' }
]

export const TOOL_LABELS: Record<PdfTool, string> = {
  read: 'Ver',
  highlight: 'Resaltar',
  underline: 'Subrayar',
  strike: 'Tachar',
  pen: 'Lápiz',
  text: 'Texto',
  note: 'Nota',
  signature: 'Firma'
}
