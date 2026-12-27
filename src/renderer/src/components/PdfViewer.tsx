import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import * as pdfjsLib from 'pdfjs-dist'
import type { PDFDocumentProxy, RenderTask } from 'pdfjs-dist'
import pdfWorkerUrl from 'pdfjs-dist/build/pdf.worker.min.mjs?url'
import fontDataUrl from '../assets/NotoSans-Regular.ttf?inline'
import {
  AlertTriangle,
  ArrowDown,
  ArrowUp,
  Check,
  Eye,
  EyeOff,
  FileDown,
  FilePlus,
  FileText,
  Hand,
  Highlighter,
  ListTree,
  Loader2,
  Lock,
  Minus,
  Pencil,
  Plus,
  RotateCcw,
  RotateCw,
  Save,
  Search,
  ShieldCheck,
  Signature,
  StickyNote,
  Strikethrough,
  Trash2,
  Type,
  Underline,
  Undo2,
  X
} from 'lucide-react'
import type { SavePdfResult, VfsNode } from '@shared/types'
import { buildEditedPdf, readFormData } from '../pdf/pdfExport'
import {
  INK_PALETTE,
  TOOL_LABELS,
  type FormFieldInfo,
  type NewAnnotation,
  type PageConverter,
  type PageEntry,
  type PdfAnnotation,
  type PdfSource,
  type PdfTool,
  type PdfWidgetInfo
} from '../pdf/types'
import { PdfPageView } from './PdfPageView'
import { PdfSignaturePad } from './PdfSignaturePad'

pdfjsLib.GlobalWorkerOptions.workerSrc = pdfWorkerUrl

const SIGNATURE_KEY = 'gd-pdf-signature'

interface BaseInfo {
  width: number
  height: number
  converter: PageConverter
}

type Panel = null | 'pages' | 'forms' | 'search'

interface SearchHit {
  pageKey: string
  pageNumber: number
  snippet: string
  count: number
}

interface PointDialog {
  kind: 'text' | 'note'
  pageKey: string
  x: number
  y: number
}

function inlineDataToArrayBuffer(dataUrl: string): ArrayBuffer {
  const base64 = dataUrl.slice(dataUrl.indexOf(',') + 1)
  const bin = atob(base64)
  const bytes = new Uint8Array(bin.length)
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i)
  return bytes.buffer
}

function normalizeText(value: string): string {
  return value
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
}

function makeId(): string {
  return `${Date.now()}-${Math.random().toString(36).slice(2, 9)}`
}

async function analyzeSource(
  sourceKey: string,
  doc: PDFDocumentProxy
): Promise<{ infos: BaseInfo[]; widgets: Record<string, PdfWidgetInfo[]> }> {
  const infos: BaseInfo[] = []
  const widgets: Record<string, PdfWidgetInfo[]> = {}
  for (let i = 0; i < doc.numPages; i++) {
    const page = await doc.getPage(i + 1)
    const base = page.getViewport({ scale: 1, rotation: page.rotate })
    const t = base.transform
    infos.push({
      width: base.width,
      height: base.height,
      converter: {
        baseWidth: base.width,
        baseHeight: base.height,
        angleDeg: (Math.atan2(t[1], t[0]) * 180) / Math.PI,
        toPdf: (x: number, y: number) => {
          const p = base.convertToPdfPoint(x, y)
          return { x: p[0], y: p[1] }
        }
      }
    })
    const pageKey = `${sourceKey}:${i}`
    const list: PdfWidgetInfo[] = []
    try {
      const annots: any[] = await page.getAnnotations({ intent: 'display' })
      for (const a of annots) {
        if (a.subtype !== 'Widget' || a.pushButton) continue
        if (!a.fieldName) continue
        const r: number[] = base.convertToViewportRectangle(a.rect)
        const rect = {
          x: Math.min(r[0], r[2]),
          y: Math.min(r[1], r[3]),
          w: Math.abs(r[2] - r[0]),
          h: Math.abs(r[3] - r[1])
        }
        let kind: PdfWidgetInfo['kind'] = 'other'
        if (a.fieldType === 'Tx') kind = 'text'
        else if (a.fieldType === 'Btn') kind = a.checkBox ? 'checkbox' : a.radioButton ? 'radio' : 'button'
        else if (a.fieldType === 'Ch') kind = a.combo ? 'dropdown' : 'optionlist'
        const options = Array.isArray(a.options)
          ? a.options.map((o: any) => ({
              exportValue: String(o.exportValue ?? ''),
              displayValue: String(o.displayValue ?? o.exportValue ?? '')
            }))
          : []
        const initialValue = a.fieldValue != null ? String(a.fieldValue) : undefined
        list.push({
          id: String(a.id ?? `${pageKey}:${list.length}`),
          fieldName: String(a.fieldName),
          kind,
          rect,
          readOnly: Boolean(a.readOnly),
          multiline: Boolean(a.multiLine),
          exportValue: a.exportValue != null ? String(a.exportValue) : undefined,
          buttonValue: a.buttonValue != null ? String(a.buttonValue) : undefined,
          initialValue,
          initialChecked:
            initialValue !== undefined && initialValue !== '' && initialValue !== 'Off' && initialValue !== 'false',
          options
        })
      }
    } catch {
      /* página sin anotaciones legibles */
    }
    widgets[pageKey] = list
  }
  return { infos, widgets }
}

function PdfThumb({
  source,
  entry
}: {
  source: PdfSource
  entry: PageEntry
}): JSX.Element {
  const wrapRef = useRef<HTMLDivElement | null>(null)
  const canvasRef = useRef<HTMLCanvasElement | null>(null)
  const [visible, setVisible] = useState(false)

  useEffect(() => {
    const el = wrapRef.current
    if (!el) return
    const observer = new IntersectionObserver(
      (entries) => {
        for (const item of entries) {
          if (item.isIntersecting) setVisible(true)
        }
      },
      { rootMargin: '400px 0px' }
    )
    observer.observe(el)
    return () => observer.disconnect()
  }, [])

  useEffect(() => {
    if (!visible) return
    let cancelled = false
    let task: RenderTask | null = null
    const run = async (): Promise<void> => {
      try {
        const page = await source.doc.getPage(entry.pageIndex + 1)
        if (cancelled) return
        const rot = (((page.rotate + entry.rotation) % 360) + 360) % 360
        const base = page.getViewport({ scale: 1, rotation: rot })
        const scale = Math.min(130 / base.width, 150 / base.height, 1)
        const viewport = page.getViewport({ scale, rotation: rot })
        const off = document.createElement('canvas')
        off.width = Math.max(1, Math.floor(viewport.width))
        off.height = Math.max(1, Math.floor(viewport.height))
        const ctx = off.getContext('2d')
        if (!ctx) return
        task = page.render({ canvasContext: ctx, viewport })
        await task.promise
        if (cancelled) return
        const target = canvasRef.current
        if (!target) return
        target.width = off.width
        target.height = off.height
        target.getContext('2d')?.drawImage(off, 0, 0)
      } catch (err) {
        if ((err as { name?: string })?.name !== 'RenderingCancelledException') {
          /* miniatura no disponible */
        }
      }
    }
    void run()
    return () => {
      cancelled = true
      try {
        task?.cancel()
      } catch {
        /* ignore */
      }
    }
  }, [visible, source, entry.pageIndex, entry.rotation])

  return (
    <div
      ref={wrapRef}
      className="flex h-[128px] w-full items-center justify-center overflow-hidden rounded-lg bg-white/95 p-1"
    >
      <canvas ref={canvasRef} className="max-h-full max-w-full" />
    </div>
  )
}

const TOOL_ICONS: Record<PdfTool, JSX.Element> = {
  read: <Hand className="h-4 w-4" />,
  highlight: <Highlighter className="h-4 w-4" />,
  underline: <Underline className="h-4 w-4" />,
  strike: <Strikethrough className="h-4 w-4" />,
  pen: <Pencil className="h-4 w-4" />,
  text: <Type className="h-4 w-4" />,
  note: <StickyNote className="h-4 w-4" />,
  signature: <Signature className="h-4 w-4" />
}

const TOOL_ORDER: PdfTool[] = [
  'read',
  'highlight',
  'underline',
  'strike',
  'pen',
  'text',
  'note',
  'signature'
]

const RECT_KINDS = new Set<PdfTool>(['highlight', 'underline', 'strike'])

const FIELD_KIND_LABEL: Record<FormFieldInfo['kind'], string> = {
  text: 'Texto',
  checkbox: 'Casilla',
  radio: 'Opción',
  dropdown: 'Lista',
  optionlist: 'Lista',
  other: 'Campo'
}

export function PdfViewer({
  node,
  parentId,
  onClose,
  onSaved
}: {
  node: VfsNode
  parentId: string | null
  onClose: () => void
  onSaved: (result: SavePdfResult, replace: boolean) => void
}): JSX.Element {
  const [phase, setPhase] = useState<'loading' | 'password' | 'ready' | 'error'>('loading')
  const [loadError, setLoadError] = useState<string | null>(null)
  const [pwInput, setPwInput] = useState('')
  const [pwError, setPwError] = useState<string | null>(null)
  const [pwShow, setPwShow] = useState(false)
  const [pwBusy, setPwBusy] = useState(false)

  const originalBytesRef = useRef<Uint8Array | null>(null)
  const docsRef = useRef<PDFDocumentProxy[]>([])
  const [wasEncrypted, setWasEncrypted] = useState(false)
  const [openedPassword, setOpenedPassword] = useState('')

  const [sources, setSources] = useState<Record<string, PdfSource>>({})
  const [baseInfos, setBaseInfos] = useState<Record<string, BaseInfo[]>>({})
  const [widgets, setWidgets] = useState<Record<string, PdfWidgetInfo[]>>({})
  const [pages, setPages] = useState<PageEntry[]>([])
  const [annotations, setAnnotations] = useState<PdfAnnotation[]>([])
  const [history, setHistory] = useState<PdfAnnotation[][]>([])
  const annotationsRef = useRef<PdfAnnotation[]>([])

  const [formFields, setFormFields] = useState<FormFieldInfo[]>([])
  const [radioMaps, setRadioMaps] = useState<Record<string, Record<string, string>>>({})
  const [formValues, setFormValues] = useState<Record<string, string | boolean>>({})

  const [tool, setTool] = useState<PdfTool>('read')
  const [color, setColor] = useState('#facc15')
  const [zoom, setZoom] = useState(1.1)
  const [panel, setPanel] = useState<Panel>(null)
  const [activePage, setActivePage] = useState(0)

  const [signature, setSignature] = useState<string | null>(() => {
    try {
      return localStorage.getItem(SIGNATURE_KEY)
    } catch {
      return null
    }
  })
  const signatureRef = useRef<string | null>(signature)
  const [signatureOpen, setSignatureOpen] = useState(false)
  const pendingSigRef = useRef<{ pageKey: string; x: number; y: number } | null>(null)

  const [pointDialog, setPointDialog] = useState<PointDialog | null>(null)
  const [pointText, setPointText] = useState('')
  const [textSize, setTextSize] = useState(14)

  const [selectedPages, setSelectedPages] = useState<Set<string>>(new Set())
  const [extracting, setExtracting] = useState(false)

  const [searchQuery, setSearchQuery] = useState('')
  const [searchHits, setSearchHits] = useState<SearchHit[]>([])
  const [searching, setSearching] = useState(false)

  const [saveOpen, setSaveOpen] = useState(false)
  const [saveMode, setSaveMode] = useState<'copy' | 'replace'>('copy')
  const [saveName, setSaveName] = useState('')
  const [protectOn, setProtectOn] = useState(false)
  const [savePw, setSavePw] = useState('')
  const [savePw2, setSavePw2] = useState('')
  const [savePwShow, setSavePwShow] = useState(false)
  const [saveError, setSaveError] = useState<string | null>(null)
  const [saving, setSaving] = useState(false)

  const [notice, setNotice] = useState<{ msg: string; error: boolean } | null>(null)
  const noticeTimer = useRef<number | null>(null)

  const scrollRef = useRef<HTMLDivElement | null>(null)
  const pageEls = useRef<Map<string, HTMLDivElement>>(new Map())
  const fontBytesRef = useRef<ArrayBuffer | null>(null)
  const didFitRef = useRef(false)

  useEffect(() => {
    annotationsRef.current = annotations
  }, [annotations])

  useEffect(() => {
    signatureRef.current = signature
  }, [signature])

  const showNotice = useCallback((msg: string, error = false): void => {
    setNotice({ msg, error })
    if (noticeTimer.current) window.clearTimeout(noticeTimer.current)
    noticeTimer.current = window.setTimeout(() => setNotice(null), 3800)
  }, [])

  useEffect(() => {
    return () => {
      if (noticeTimer.current) window.clearTimeout(noticeTimer.current)
    }
  }, [])

  const registerPageRef = useCallback((key: string, el: HTMLDivElement | null): void => {
    if (el) pageEls.current.set(key, el)
    else pageEls.current.delete(key)
  }, [])

  const openDocument = useCallback(async (bytes: Uint8Array, password: string): Promise<void> => {
    const doc = await pdfjsLib.getDocument({
      data: bytes.slice(),
      useWorkerFetch: false,
      isEvalSupported: false
    }).promise
    docsRef.current.push(doc)
    const analysis = await analyzeSource('base', doc)
    const formData = await readFormData(bytes)
    const initialFormValues: Record<string, string | boolean> = {}
    for (const field of formData.fields) {
      if (
        field.kind === 'text' ||
        field.kind === 'dropdown' ||
        field.kind === 'optionlist' ||
        field.kind === 'radio'
      ) {
        initialFormValues[field.name] = String(field.value ?? '')
      } else if (field.kind === 'checkbox') {
        initialFormValues[field.name] = Boolean(field.value)
      }
    }
    const source: PdfSource = { key: 'base', bytes, doc, pageCount: doc.numPages }
    const entries: PageEntry[] = Array.from({ length: doc.numPages }, (_, i) => ({
      key: `base:${i}`,
      sourceKey: 'base',
      pageIndex: i,
      rotation: 0
    }))
    setSources({ base: source })
    setBaseInfos({ base: analysis.infos })
    setWidgets(analysis.widgets)
    setPages(entries)
    setAnnotations([])
    setHistory([])
    setFormFields(formData.fields)
    setRadioMaps(formData.radioMaps)
    setFormValues(initialFormValues)
    setOpenedPassword(password)
    setActivePage(0)
    setPhase('ready')
  }, [])

  useEffect(() => {
    let alive = true
    didFitRef.current = false
    setPhase('loading')
    setLoadError(null)
    setPwInput('')
    setPwError(null)
    setPwShow(false)
    setTool('read')
    setPanel(null)
    setSearchQuery('')
    setSearchHits([])
    setSelectedPages(new Set())
    setWasEncrypted(false)
    setOpenedPassword('')
    setSaveOpen(false)
    setPointDialog(null)
    const init = async (): Promise<void> => {
      try {
        const raw = await window.api.drive.readFile(node.id)
        if (!alive) return
        originalBytesRef.current = raw
        const info = await window.api.pdf.inspect(raw)
        let working = raw
        if (info.encrypted) {
          if (!alive) return
          setWasEncrypted(true)
          const tryEmpty = await window.api.pdf.unlock(raw, '')
          if (!alive) return
          if (tryEmpty.ok && tryEmpty.data) {
            working = tryEmpty.data
          } else {
            setPhase('password')
            return
          }
        }
        await openDocument(working, '')
      } catch (err) {
        if (!alive) return
        setLoadError(err instanceof Error ? err.message : String(err))
        setPhase('error')
      }
    }
    void init()
    return () => {
      alive = false
    }
  }, [node.id, openDocument])

  useEffect(() => {
    return () => {
      for (const doc of docsRef.current) {
        try {
          void doc.destroy()
        } catch {
          /* ignore */
        }
      }
      docsRef.current = []
    }
  }, [])

  const submitPassword = async (event: React.FormEvent): Promise<void> => {
    event.preventDefault()
    if (pwBusy) return
    const raw = originalBytesRef.current
    if (!raw) return
    setPwBusy(true)
    setPwError(null)
    try {
      const res = await window.api.pdf.unlock(raw, pwInput)
      if (!res.ok || !res.data) {
        setPwError(
          res.code === 'password'
            ? 'Contraseña incorrecta. Inténtalo de nuevo.'
            : res.error || 'No se pudo abrir el PDF'
        )
        return
      }
      await openDocument(res.data, pwInput)
    } catch (err) {
      setPwError(err instanceof Error ? err.message : String(err))
    } finally {
      setPwBusy(false)
    }
  }

  // Ajuste inicial de zoom al ancho disponible.
  useEffect(() => {
    if (phase !== 'ready' || didFitRef.current) return
    const info = baseInfos['base']?.[0]
    const el = scrollRef.current
    if (!info || !el) return
    const avail = el.clientWidth - 64
    if (avail <= 0) return
    setZoom(Math.min(2, Math.max(0.45, avail / info.width)))
    didFitRef.current = true
  }, [phase, baseInfos])

  const fitToWidth = useCallback((): void => {
    const container = scrollRef.current
    const entry = pages[activePage] ?? pages[0]
    const info = entry ? baseInfos[entry.sourceKey]?.[entry.pageIndex] : undefined
    if (!container || !info) return
    const rotated = entry.rotation === 90 || entry.rotation === 270
    const width = rotated ? info.height : info.width
    const avail = container.clientWidth - 64
    setZoom(Math.min(3, Math.max(0.3, avail / width)))
  }, [pages, activePage, baseInfos])

  const zoomBy = (factor: number): void => {
    setZoom((current) => Math.min(4, Math.max(0.3, current * factor)))
  }

  const onScroll = (): void => {
    const container = scrollRef.current
    if (!container) return
    const top = container.getBoundingClientRect().top + 140
    let current = 0
    pages.forEach((p, i) => {
      const el = pageEls.current.get(p.key)
      if (!el) return
      const r = el.getBoundingClientRect()
      if (r.top <= top) current = i
    })
    if (current !== activePage) setActivePage(current)
  }

  const jumpToPage = (key: string): void => {
    const el = pageEls.current.get(key)
    if (el) el.scrollIntoView({ behavior: 'smooth', block: 'start' })
  }

  const pushHistory = (): void => {
    const snapshot = annotationsRef.current
    setHistory((h) => [...h.slice(-39), snapshot])
  }

  const addAnnotation = (pageKey: string, ann: NewAnnotation): void => {
    pushHistory()
    const full = { ...ann, id: makeId(), pageKey } as PdfAnnotation
    annotationsRef.current = [...annotationsRef.current, full]
    setAnnotations(annotationsRef.current)
  }

  const undo = (): void => {
    if (history.length === 0) return
    const last = history[history.length - 1]
    setHistory(history.slice(0, -1))
    annotationsRef.current = last
    setAnnotations(last)
  }

  const placeSignature = async (
    pageKey: string,
    x: number,
    y: number,
    pngOverride?: string
  ): Promise<void> => {
    const png = pngOverride ?? signatureRef.current
    if (!png) {
      pendingSigRef.current = { pageKey, x, y }
      setSignatureOpen(true)
      return
    }
    const entry = pages.find((p) => p.key === pageKey)
    const info = entry ? baseInfos[entry.sourceKey]?.[entry.pageIndex] : undefined
    if (!info) return
    const img = new Image()
    const dims = await new Promise<{ w: number; h: number } | null>((resolve) => {
      img.onload = () => resolve({ w: img.naturalWidth || 1, h: img.naturalHeight || 1 })
      img.onerror = () => resolve(null)
      img.src = png
    })
    if (!dims) return
    const w = info.width * 0.24
    const h = Math.max(12, w * (dims.h / dims.w))
    const left = Math.min(Math.max(0, x - w / 2), Math.max(0, info.width - w))
    const top = Math.min(Math.max(0, y - h / 2), Math.max(0, info.height - h))
    addAnnotation(pageKey, { kind: 'signature', x: left, y: top, w, h, png })
  }

  const onPointTool = (pageKey: string, kind: 'text' | 'note' | 'signature', x: number, y: number): void => {
    if (kind === 'signature') {
      void placeSignature(pageKey, x, y)
      return
    }
    setPointDialog({ kind, pageKey, x, y })
    setPointText('')
    setTextSize(14)
  }

  const confirmPointDialog = (): void => {
    if (!pointDialog) return
    const clean = pointText.trim()
    if (!clean) return
    const { kind, pageKey, x, y } = pointDialog
    if (kind === 'text') {
      addAnnotation(pageKey, { kind: 'text', color, x, y, text: clean, size: textSize })
    } else {
      const entry = pages.find((p) => p.key === pageKey)
      const info = entry ? baseInfos[entry.sourceKey]?.[entry.pageIndex] : undefined
      const noteX = info ? Math.min(x, Math.max(0, info.width * 0.62)) : x
      addAnnotation(pageKey, { kind: 'note', x: noteX, y, text: clean })
    }
    setPointDialog(null)
    setPointText('')
  }

  const selectTool = (next: PdfTool): void => {
    setTool(next)
    if (RECT_KINDS.has(next)) setColor('#facc15')
    else if (next === 'pen' || next === 'text') setColor('#111827')
    if (next === 'signature' && !signatureRef.current) {
      pendingSigRef.current = null
      setSignatureOpen(true)
    }
  }

  const onSignatureSaved = (png: string): void => {
    try {
      localStorage.setItem(SIGNATURE_KEY, png)
    } catch {
      /* sin almacenamiento: la firma dura lo que dure el visor */
    }
    signatureRef.current = png
    setSignature(png)
    setSignatureOpen(false)
    const pending = pendingSigRef.current
    pendingSigRef.current = null
    if (pending) void placeSignature(pending.pageKey, pending.x, pending.y, png)
  }

  const onFormChange = (name: string, value: string | boolean): void => {
    setFormValues((prev) => ({ ...prev, [name]: value }))
  }

  const rotatePage = (key: string, delta: number): void => {
    setPages((prev) =>
      prev.map((p) => (p.key === key ? { ...p, rotation: (((p.rotation + delta) % 360) + 360) % 360 } : p))
    )
  }

  const movePage = (key: string, dir: -1 | 1): void => {
    setPages((prev) => {
      const index = prev.findIndex((p) => p.key === key)
      const target = index + dir
      if (index < 0 || target < 0 || target >= prev.length) return prev
      const copy = [...prev]
      const [item] = copy.splice(index, 1)
      copy.splice(target, 0, item)
      return copy
    })
  }

  const deletePage = (key: string): void => {
    if (pages.length <= 1) {
      showNotice('Debe quedar al menos una página', true)
      return
    }
    setPages((prev) => prev.filter((p) => p.key !== key))
    setAnnotations((prev) => {
      const next = prev.filter((a) => a.pageKey !== key)
      annotationsRef.current = next
      return next
    })
    setSelectedPages((prev) => {
      if (!prev.has(key)) return prev
      const next = new Set(prev)
      next.delete(key)
      return next
    })
  }

  const toggleSelectPage = (key: string): void => {
    setSelectedPages((prev) => {
      const next = new Set(prev)
      if (next.has(key)) next.delete(key)
      else next.add(key)
      return next
    })
  }

  const buildFinalBytes = useCallback(
    async (onlyPageKeys?: string[]): Promise<Uint8Array> => {
      const converters: Record<string, PageConverter> = {}
      const srcBytes: Record<string, Uint8Array> = {}
      for (const [key, src] of Object.entries(sources)) srcBytes[key] = src.bytes
      for (const entry of pages) {
        const info = baseInfos[entry.sourceKey]?.[entry.pageIndex]
        if (info) converters[entry.key] = info.converter
      }
      if (!fontBytesRef.current) fontBytesRef.current = inlineDataToArrayBuffer(fontDataUrl)
      return buildEditedPdf({
        baseSourceKey: 'base',
        sources: srcBytes,
        pages,
        annotations,
        converters,
        formValues,
        fontBytes: fontBytesRef.current,
        onlyPageKeys
      })
    },
    [sources, pages, baseInfos, annotations, formValues]
  )

  const extractSelected = async (): Promise<void> => {
    if (extracting || selectedPages.size === 0) return
    const keys = pages.filter((p) => selectedPages.has(p.key)).map((p) => p.key)
    if (keys.length === 0) return
    setExtracting(true)
    try {
      const bytes = await buildFinalBytes(keys)
      const base = node.name.replace(/\.pdf$/i, '')
      const result = await window.api.drive.savePdf({
        nodeId: node.id,
        parentId,
        name: `${base} (páginas).pdf`,
        data: bytes,
        replace: false
      })
      setSelectedPages(new Set())
      showNotice(`Páginas extraídas como ${result.name}`)
    } catch (err) {
      showNotice(err instanceof Error ? err.message : String(err), true)
    } finally {
      setExtracting(false)
    }
  }

  const addPdfs = async (): Promise<void> => {
    try {
      const picked = await window.api.pdf.pickAppendFiles()
      if (picked.length === 0) return
      const newSources: Record<string, PdfSource> = {}
      const newInfos: Record<string, BaseInfo[]> = {}
      const newEntries: PageEntry[] = []
      let added = 0
      for (const file of picked) {
        try {
          let bytes = file.data
          const info = await window.api.pdf.inspect(bytes)
          if (info.encrypted) {
            const un = await window.api.pdf.unlock(bytes, '')
            if (!un.ok || !un.data) {
              showNotice(`«${file.name}» está protegido con contraseña; no se añadió`, true)
              continue
            }
            bytes = un.data
          }
          const sourceKey = `add-${makeId()}`
          const doc = await pdfjsLib.getDocument({
            data: bytes.slice(),
            useWorkerFetch: false,
            isEvalSupported: false
          }).promise
          docsRef.current.push(doc)
          const analysis = await analyzeSource(sourceKey, doc)
          newSources[sourceKey] = { key: sourceKey, bytes, doc, pageCount: doc.numPages }
          newInfos[sourceKey] = analysis.infos
          for (let i = 0; i < doc.numPages; i++) {
            newEntries.push({
              key: `${sourceKey}:${i}`,
              sourceKey,
              pageIndex: i,
              rotation: 0
            })
          }
          added++
        } catch {
          showNotice(`No se pudo añadir «${file.name}»`, true)
        }
      }
      if (added > 0) {
        setSources((prev) => ({ ...prev, ...newSources }))
        setBaseInfos((prev) => ({ ...prev, ...newInfos }))
        setPages((prev) => [...prev, ...newEntries])
        showNotice(`${added} PDF añadido${added > 1 ? 's' : ''}`)
      }
    } catch (err) {
      showNotice(err instanceof Error ? err.message : String(err), true)
    }
  }

  const openSaveDialog = (): void => {
    const base = node.name.replace(/\.pdf$/i, '')
    setSaveMode('copy')
    setSaveName(`${base} (editado).pdf`)
    const prefill = wasEncrypted && openedPassword.length > 0
    setProtectOn(prefill)
    setSavePw(prefill ? openedPassword : '')
    setSavePw2(prefill ? openedPassword : '')
    setSavePwShow(false)
    setSaveError(null)
    setSaveOpen(true)
  }

  const switchSaveMode = (mode: 'copy' | 'replace'): void => {
    setSaveMode(mode)
    const base = node.name.replace(/\.pdf$/i, '')
    setSaveName(mode === 'replace' ? node.name : `${base} (editado).pdf`)
  }

  const doSave = async (): Promise<void> => {
    if (saving) return
    const trimmed = saveName.trim()
    if (!trimmed) {
      setSaveError('Escribe un nombre para el archivo')
      return
    }
    if (protectOn) {
      if (!savePw) {
        setSaveError('Escribe una contraseña')
        return
      }
      if (savePw !== savePw2) {
        setSaveError('Las contraseñas no coinciden')
        return
      }
    }
    setSaving(true)
    setSaveError(null)
    try {
      let bytes = await buildFinalBytes()
      if (protectOn) bytes = await window.api.pdf.protect(bytes, savePw)
      const finalName = /\.pdf$/i.test(trimmed) ? trimmed : `${trimmed}.pdf`
      const result = await window.api.drive.savePdf({
        nodeId: node.id,
        parentId,
        name: finalName,
        data: bytes,
        replace: saveMode === 'replace'
      })
      setSaveOpen(false)
      onSaved(result, saveMode === 'replace')
    } catch (err) {
      setSaveError(err instanceof Error ? err.message : String(err))
    } finally {
      setSaving(false)
    }
  }

  // Búsqueda con normalización de tildes y mayúsculas.
  const pagesSignature = useMemo(
    () => pages.map((p) => `${p.key}:${p.sourceKey}:${p.pageIndex}`).join('|'),
    [pages]
  )
  useEffect(() => {
    const q = normalizeText(searchQuery.trim())
    if (!q) {
      setSearchHits([])
      setSearching(false)
      return
    }
    let cancelled = false
    setSearching(true)
    const timer = window.setTimeout(async () => {
      const hits: SearchHit[] = []
      try {
        for (let i = 0; i < pages.length; i++) {
          if (cancelled) return
          const entry = pages[i]
          const src = sources[entry.sourceKey]
          if (!src) continue
          const page = await src.doc.getPage(entry.pageIndex + 1)
          const content = await page.getTextContent()
          const text = normalizeText(
            content.items.map((it: any) => (typeof it.str === 'string' ? it.str : '')).join(' ')
          )
          const first = text.indexOf(q)
          if (first >= 0) {
            let count = 0
            let idx = first
            while (idx >= 0) {
              count++
              idx = text.indexOf(q, idx + q.length)
            }
            const start = Math.max(0, first - 34)
            const end = Math.min(text.length, first + q.length + 54)
            const snippet =
              (start > 0 ? '…' : '') +
              text.slice(start, end) +
              (end < text.length ? '…' : '')
            hits.push({ pageKey: entry.key, pageNumber: i + 1, snippet, count })
          }
        }
      } catch {
        /* búsqueda parcial */
      }
      if (!cancelled) {
        setSearchHits(hits)
        setSearching(false)
      }
    }, 220)
    return () => {
      cancelled = true
      window.clearTimeout(timer)
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [searchQuery, pagesSignature, sources])

  // Escape: cierra el diálogo superior o el visor.
  useEffect(() => {
    const onKey = (event: KeyboardEvent): void => {
      if (event.key !== 'Escape') return
      if (signatureOpen) {
        setSignatureOpen(false)
        pendingSigRef.current = null
      } else if (pointDialog) {
        setPointDialog(null)
      } else if (saveOpen) {
        if (!saving) setSaveOpen(false)
      } else if (panel) {
        setPanel(null)
      } else if (phase === 'ready') {
        onClose()
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [signatureOpen, pointDialog, saveOpen, saving, panel, phase, onClose])

  if (phase === 'loading') {
    return (
      <div className="fixed inset-0 z-[70] flex flex-col items-center justify-center gap-3 bg-[#14171c] text-white">
        <Loader2 className="h-8 w-8 animate-spin text-white/70" />
        <p className="text-sm text-white/70">Abriendo PDF…</p>
      </div>
    )
  }

  if (phase === 'error') {
    return (
      <div className="fixed inset-0 z-[70] flex items-center justify-center bg-[#14171c]/95 p-6">
        <div className="flex max-w-md flex-col items-center gap-3 rounded-2xl bg-white/10 p-8 text-center text-white">
          <AlertTriangle className="h-9 w-9 text-amber-400" />
          <p className="text-sm font-medium">No se pudo abrir el PDF</p>
          <p className="text-xs text-white/60">{loadError}</p>
          <button
            onClick={onClose}
            className="mt-2 rounded-full bg-white/15 px-4 py-1.5 text-xs font-medium hover:bg-white/25"
          >
            Cerrar
          </button>
        </div>
      </div>
    )
  }

  if (phase === 'password') {
    return (
      <div className="fixed inset-0 z-[70] flex items-center justify-center bg-[#14171c]/95 p-4 backdrop-blur-sm">
        <form
          onSubmit={(event) => void submitPassword(event)}
          className="w-full max-w-sm rounded-2xl bg-white p-6 shadow-2xl dark:bg-[#20242b]"
        >
          <div className="mb-4 flex items-center gap-3">
            <div className="flex h-10 w-10 items-center justify-center rounded-full bg-amber-100 text-amber-600 dark:bg-amber-500/15 dark:text-amber-400">
              <Lock className="h-5 w-5" />
            </div>
            <div>
              <p className="text-sm font-semibold text-slate-800 dark:text-slate-100">
                PDF protegido con contraseña
              </p>
              <p className="ellipsis max-w-[220px] text-[11px] text-slate-500 dark:text-slate-400">
                {node.name}
              </p>
            </div>
          </div>
          <label className="mb-1 block text-[11px] font-medium text-slate-500 dark:text-slate-400">
            Contraseña
          </label>
          <div className="relative">
            <input
              autoFocus
              type={pwShow ? 'text' : 'password'}
              value={pwInput}
              onChange={(event) => setPwInput(event.target.value)}
              className="w-full rounded-xl border border-slate-200 bg-slate-50 px-3 py-2 pr-10 text-sm text-slate-800 outline-none focus:border-gd-blue focus:bg-white dark:border-white/10 dark:bg-white/5 dark:text-slate-100"
              placeholder="Escribe la contraseña del PDF"
            />
            <button
              type="button"
              onClick={() => setPwShow((v) => !v)}
              className="absolute right-2 top-1/2 -translate-y-1/2 rounded-full p-1.5 text-slate-400 hover:bg-slate-100 dark:hover:bg-white/10"
              title={pwShow ? 'Ocultar' : 'Mostrar'}
            >
              {pwShow ? <EyeOff className="h-4 w-4" /> : <Eye className="h-4 w-4" />}
            </button>
          </div>
          {pwError && <p className="mt-2 text-xs text-red-500">{pwError}</p>}
          <div className="mt-5 flex justify-end gap-2">
            <button
              type="button"
              onClick={onClose}
              className="rounded-full px-4 py-1.5 text-xs font-medium text-slate-600 hover:bg-slate-100 dark:text-slate-300 dark:hover:bg-white/10"
            >
              Cancelar
            </button>
            <button
              type="submit"
              disabled={pwBusy}
              className="inline-flex items-center gap-1.5 rounded-full bg-gd-blue px-4 py-1.5 text-xs font-medium text-white shadow-sm hover:brightness-95 disabled:opacity-50"
            >
              {pwBusy && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              Abrir
            </button>
          </div>
        </form>
      </div>
    )
  }

  const formValueText = (field: FormFieldInfo): string => {
    const value = formValues[field.name] ?? field.value
    if (field.kind === 'checkbox') return value ? 'Sí' : 'No'
    const text = String(value ?? '')
    return text.length > 28 ? `${text.slice(0, 28)}…` : text
  }

  const jumpToField = (name: string): void => {
    for (const entry of pages) {
      if ((widgets[entry.key] ?? []).some((w) => w.fieldName === name)) {
        jumpToPage(entry.key)
        return
      }
    }
    showNotice('Campo no visible en las páginas actuales', true)
  }

  const showPalette = tool === 'highlight' || tool === 'underline' || tool === 'strike' || tool === 'pen' || tool === 'text'
  const selectedCount = selectedPages.size

  return (
    <div className="fixed inset-0 z-[70] flex flex-col bg-[#16191e] text-white animate-fade-in">
      {/* Cabecera */}
      <header className="flex items-center gap-3 border-b border-white/10 bg-[#1c2026] px-4 py-2.5">
        <FileText className="h-5 w-5 shrink-0 text-rose-400" />
        <div className="min-w-0 flex-1">
          <p className="ellipsis text-sm font-medium">{node.name}</p>
          <p className="text-[11px] text-white/45">
            Página {Math.min(activePage + 1, pages.length)} de {pages.length}
            {wasEncrypted && (
              <span className="ml-2 inline-flex items-center gap-1 text-amber-400/90">
                <Lock className="h-3 w-3" /> protegido
              </span>
            )}
          </p>
        </div>
        <button
          onClick={openSaveDialog}
          className="inline-flex items-center gap-1.5 rounded-full bg-gd-blue px-3.5 py-1.5 text-xs font-medium text-white shadow-sm hover:brightness-95"
          title="Guardar PDF"
        >
          <Save className="h-4 w-4" /> Guardar
        </button>
        <button
          onClick={onClose}
          className="rounded-full p-2 text-white/75 hover:bg-white/10 hover:text-white"
          title="Cerrar"
        >
          <X className="h-5 w-5" />
        </button>
      </header>

      {/* Barra de herramientas */}
      <div className="flex flex-wrap items-center gap-1 border-b border-white/10 bg-[#1c2026] px-3 py-1.5">
        <div className="flex items-center gap-0.5 rounded-full bg-black/25 p-0.5">
          {TOOL_ORDER.map((item) => (
            <button
              key={item}
              onClick={() => selectTool(item)}
              title={TOOL_LABELS[item]}
              className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-1.5 text-[11px] font-medium transition-colors ${
                tool === item ? 'bg-gd-blue text-white' : 'text-white/70 hover:bg-white/10 hover:text-white'
              }`}
            >
              {TOOL_ICONS[item]}
              <span className="hidden xl:inline">{TOOL_LABELS[item]}</span>
            </button>
          ))}
        </div>

        <div className="mx-1 h-5 w-px bg-white/10" />

        <button
          onClick={() => setPanel((p) => (p === 'forms' ? null : 'forms'))}
          className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-1.5 text-[11px] font-medium transition-colors ${
            panel === 'forms' ? 'bg-white/15 text-white' : 'text-white/70 hover:bg-white/10 hover:text-white'
          }`}
          title="Formularios"
        >
          <ListTree className="h-4 w-4" /> <span className="hidden xl:inline">Formularios</span>
        </button>
        <button
          onClick={() => setPanel((p) => (p === 'pages' ? null : 'pages'))}
          className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-1.5 text-[11px] font-medium transition-colors ${
            panel === 'pages' ? 'bg-white/15 text-white' : 'text-white/70 hover:bg-white/10 hover:text-white'
          }`}
          title="Organizar páginas"
        >
          <FilePlus className="h-4 w-4" /> <span className="hidden xl:inline">Páginas</span>
        </button>
        <button
          onClick={() => setPanel((p) => (p === 'search' ? null : 'search'))}
          className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-1.5 text-[11px] font-medium transition-colors ${
            panel === 'search' ? 'bg-white/15 text-white' : 'text-white/70 hover:bg-white/10 hover:text-white'
          }`}
          title="Buscar"
        >
          <Search className="h-4 w-4" /> <span className="hidden xl:inline">Buscar</span>
        </button>
        <button
          onClick={undo}
          disabled={history.length === 0}
          className="inline-flex items-center gap-1.5 rounded-full px-2.5 py-1.5 text-[11px] font-medium text-white/70 transition-colors hover:bg-white/10 hover:text-white disabled:cursor-not-allowed disabled:opacity-35"
          title="Deshacer"
        >
          <Undo2 className="h-4 w-4" />
        </button>

        <div className="ml-auto flex items-center gap-1">
          <button
            onClick={() => zoomBy(0.85)}
            className="rounded-full p-1.5 text-white/75 hover:bg-white/10 hover:text-white"
            title="Alejar"
          >
            <Minus className="h-4 w-4" />
          </button>
          <span className="w-12 text-center text-[11px] tabular-nums text-white/70">
            {Math.round(zoom * 100)}%
          </span>
          <button
            onClick={() => zoomBy(1.18)}
            className="rounded-full p-1.5 text-white/75 hover:bg-white/10 hover:text-white"
            title="Acercar"
          >
            <Plus className="h-4 w-4" />
          </button>
          <button
            onClick={fitToWidth}
            className="rounded-full px-2 py-1 text-[11px] text-white/70 hover:bg-white/10 hover:text-white"
            title="Ajustar al ancho"
          >
            Ajustar
          </button>
        </div>
      </div>

      {/* Paleta de tinta */}
      {showPalette && (
        <div className="flex items-center gap-2 border-b border-white/10 bg-[#1a1d22] px-4 py-1.5">
          <span className="text-[11px] text-white/45">Tinta</span>
          {INK_PALETTE.map((item) => (
            <button
              key={item.color}
              onClick={() => setColor(item.color)}
              title={item.name}
              className={`h-5 w-5 rounded-full ring-2 ring-offset-2 ring-offset-[#1a1d22] transition-transform ${
                color === item.color ? 'scale-110 ring-white/80' : 'ring-transparent hover:scale-105'
              }`}
              style={{ backgroundColor: item.color }}
            />
          ))}
          <span className="ml-2 text-[11px] text-white/40">
            {tool === 'pen'
              ? 'Arrastra para dibujar'
              : tool === 'text'
                ? 'Haz clic en la página para escribir'
                : 'Arrastra sobre el texto para marcar'}
          </span>
        </div>
      )}

      {/* Aviso de firma */}
      {tool === 'signature' && (
        <div className="flex items-center gap-3 border-b border-white/10 bg-[#1a1d22] px-4 py-1.5">
          {signature ? (
            <>
              <img src={signature} alt="Firma" className="h-7 max-w-[110px] rounded bg-white object-contain px-1" />
              <span className="text-[11px] text-white/50">Haz clic en la página para colocar la firma</span>
            </>
          ) : (
            <span className="text-[11px] text-white/50">Dibuja tu firma para poder colocarla</span>
          )}
          <button
            onClick={() => {
              pendingSigRef.current = null
              setSignatureOpen(true)
            }}
            className="ml-auto rounded-full bg-white/10 px-3 py-1 text-[11px] font-medium text-white/80 hover:bg-white/20"
          >
            {signature ? 'Cambiar firma' : 'Dibujar firma'}
          </button>
        </div>
      )}

      {/* Visor + panel lateral */}
      <div className="relative flex min-h-0 flex-1">
        <div
          ref={scrollRef}
          onScroll={onScroll}
          className="flex-1 overflow-auto bg-[#2a2e35] px-6 py-6"
        >
          <div className="mx-auto flex w-max min-w-full flex-col items-center gap-5">
            {pages.map((entry, index) => {
              const src = sources[entry.sourceKey]
              const info = baseInfos[entry.sourceKey]?.[entry.pageIndex]
              if (!src || !info) return null
              return (
                <div key={entry.key} className="flex flex-col items-center gap-1.5">
                  <PdfPageView
                    source={src}
                    entry={entry}
                    pageNumber={index + 1}
                    converter={info.converter}
                    zoom={zoom}
                    tool={tool}
                    color={color}
                    annotations={annotations.filter((a) => a.pageKey === entry.key)}
                    widgets={entry.sourceKey === 'base' ? (widgets[entry.key] ?? []) : []}
                    formValues={formValues}
                    radioMaps={radioMaps}
                    formsInteractive={tool === 'read'}
                    onFormChange={onFormChange}
                    onCreate={(ann) => addAnnotation(entry.key, ann)}
                    onPointTool={(kind, x, y) => onPointTool(entry.key, kind, x, y)}
                    registerRef={registerPageRef}
                  />
                  <span className="text-[11px] text-white/40">
                    Página {index + 1} de {pages.length}
                  </span>
                </div>
              )
            })}
          </div>
        </div>

        {panel && (
          <aside className="flex w-[330px] shrink-0 flex-col border-l border-white/10 bg-[#1c2026]">
            {panel === 'pages' && (
              <>
                <div className="flex items-center justify-between border-b border-white/10 px-4 py-3">
                  <div>
                    <p className="text-sm font-semibold">Organizar páginas</p>
                    <p className="text-[11px] text-white/45">
                      {pages.length} página{pages.length === 1 ? '' : 's'}
                      {selectedCount > 0 ? ` · ${selectedCount} seleccionada${selectedCount === 1 ? '' : 's'}` : ''}
                    </p>
                  </div>
                  <button
                    onClick={() => setPanel(null)}
                    className="rounded-full p-1.5 text-white/60 hover:bg-white/10 hover:text-white"
                  >
                    <X className="h-4 w-4" />
                  </button>
                </div>
                <div className="flex items-center gap-2 border-b border-white/10 px-4 py-2.5">
                  <button
                    onClick={() => void addPdfs()}
                    className="inline-flex items-center gap-1.5 rounded-full bg-white/10 px-3 py-1.5 text-[11px] font-medium text-white/85 hover:bg-white/20"
                  >
                    <FilePlus className="h-3.5 w-3.5" /> Añadir PDF
                  </button>
                  <button
                    onClick={() => void extractSelected()}
                    disabled={selectedCount === 0 || extracting}
                    className="inline-flex items-center gap-1.5 rounded-full bg-white/10 px-3 py-1.5 text-[11px] font-medium text-white/85 hover:bg-white/20 disabled:cursor-not-allowed disabled:opacity-40"
                  >
                    {extracting ? (
                      <Loader2 className="h-3.5 w-3.5 animate-spin" />
                    ) : (
                      <FileDown className="h-3.5 w-3.5" />
                    )}
                    Extraer
                  </button>
                  {selectedCount > 0 && (
                    <button
                      onClick={() => setSelectedPages(new Set())}
                      className="ml-auto text-[11px] text-white/50 hover:text-white"
                    >
                      Quitar selección
                    </button>
                  )}
                </div>
                <div className="flex-1 overflow-y-auto p-3">
                  <div className="grid grid-cols-2 gap-2.5">
                    {pages.map((entry, index) => {
                      const src = sources[entry.sourceKey]
                      if (!src) return null
                      const selected = selectedPages.has(entry.key)
                      return (
                        <div
                          key={entry.key}
                          className={`overflow-hidden rounded-xl border p-1.5 transition-colors ${
                            selected ? 'border-gd-blue bg-gd-blue/15' : 'border-white/10 bg-white/5'
                          }`}
                        >
                          <div className="relative">
                            <PdfThumb source={src} entry={entry} />
                            <button
                              onClick={() => toggleSelectPage(entry.key)}
                              title="Seleccionar página"
                              className={`absolute left-1.5 top-1.5 flex h-5 w-5 items-center justify-center rounded-md border ${
                                selected
                                  ? 'border-gd-blue bg-gd-blue text-white'
                                  : 'border-slate-300 bg-white/90 text-transparent hover:border-gd-blue'
                              }`}
                            >
                              <Check className="h-3.5 w-3.5" />
                            </button>
                          </div>
                          <p className="mt-1.5 text-center text-[11px] font-medium text-white/75">
                            Página {index + 1}
                          </p>
                          <div className="mt-1 flex items-center justify-center gap-0.5">
                            <button
                              onClick={() => rotatePage(entry.key, -90)}
                              title="Girar a la izquierda"
                              className="rounded-full p-1 text-white/65 hover:bg-white/10 hover:text-white"
                            >
                              <RotateCcw className="h-3.5 w-3.5" />
                            </button>
                            <button
                              onClick={() => rotatePage(entry.key, 90)}
                              title="Girar a la derecha"
                              className="rounded-full p-1 text-white/65 hover:bg-white/10 hover:text-white"
                            >
                              <RotateCw className="h-3.5 w-3.5" />
                            </button>
                            <button
                              onClick={() => movePage(entry.key, -1)}
                              disabled={index === 0}
                              title="Subir"
                              className="rounded-full p-1 text-white/65 hover:bg-white/10 hover:text-white disabled:opacity-30"
                            >
                              <ArrowUp className="h-3.5 w-3.5" />
                            </button>
                            <button
                              onClick={() => movePage(entry.key, 1)}
                              disabled={index === pages.length - 1}
                              title="Bajar"
                              className="rounded-full p-1 text-white/65 hover:bg-white/10 hover:text-white disabled:opacity-30"
                            >
                              <ArrowDown className="h-3.5 w-3.5" />
                            </button>
                            <button
                              onClick={() => deletePage(entry.key)}
                              title="Eliminar página"
                              className="rounded-full p-1 text-rose-400/80 hover:bg-rose-500/20 hover:text-rose-300"
                            >
                              <Trash2 className="h-3.5 w-3.5" />
                            </button>
                          </div>
                        </div>
                      )
                    })}
                  </div>
                </div>
              </>
            )}

            {panel === 'forms' && (
              <>
                <div className="flex items-center justify-between border-b border-white/10 px-4 py-3">
                  <div>
                    <p className="text-sm font-semibold">Formularios</p>
                    <p className="text-[11px] text-white/45">
                      {formFields.length} campo{formFields.length === 1 ? '' : 's'} · edítalos en modo Ver
                    </p>
                  </div>
                  <button
                    onClick={() => setPanel(null)}
                    className="rounded-full p-1.5 text-white/60 hover:bg-white/10 hover:text-white"
                  >
                    <X className="h-4 w-4" />
                  </button>
                </div>
                <div className="flex-1 overflow-y-auto p-3">
                  {formFields.length === 0 ? (
                    <p className="px-2 py-6 text-center text-xs text-white/45">
                      Este PDF no tiene campos de formulario.
                    </p>
                  ) : (
                    <ul className="space-y-2">
                      {formFields.map((field) => (
                        <li
                          key={field.name}
                          className="rounded-xl border border-white/10 bg-white/5 px-3 py-2"
                        >
                          <div className="flex items-start justify-between gap-2">
                            <div className="min-w-0">
                              <p className="ellipsis text-xs font-medium text-white/85">{field.name}</p>
                              <p className="text-[11px] text-white/45">
                                {FIELD_KIND_LABEL[field.kind]}
                                {field.readOnly ? ' · solo lectura' : ''}
                              </p>
                              {field.kind !== 'other' && (
                                <p className="ellipsis mt-0.5 text-[11px] text-sky-300/90">
                                  {formValueText(field) || '—'}
                                </p>
                              )}
                            </div>
                            <button
                              onClick={() => jumpToField(field.name)}
                              className="shrink-0 rounded-full bg-white/10 px-2.5 py-1 text-[11px] text-white/80 hover:bg-white/20"
                            >
                              Ir
                            </button>
                          </div>
                        </li>
                      ))}
                    </ul>
                  )}
                </div>
              </>
            )}

            {panel === 'search' && (
              <>
                <div className="flex items-center justify-between border-b border-white/10 px-4 py-3">
                  <p className="text-sm font-semibold">Buscar en el PDF</p>
                  <button
                    onClick={() => setPanel(null)}
                    className="rounded-full p-1.5 text-white/60 hover:bg-white/10 hover:text-white"
                  >
                    <X className="h-4 w-4" />
                  </button>
                </div>
                <div className="border-b border-white/10 px-4 py-3">
                  <div className="relative">
                    <Search className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-white/35" />
                    <input
                      autoFocus
                      value={searchQuery}
                      onChange={(event) => setSearchQuery(event.target.value)}
                      placeholder="Texto a buscar…"
                      className="w-full rounded-xl border border-white/10 bg-black/25 py-2 pl-9 pr-9 text-xs text-white outline-none placeholder:text-white/35 focus:border-gd-blue"
                    />
                    {searchQuery && (
                      <button
                        onClick={() => setSearchQuery('')}
                        className="absolute right-2 top-1/2 -translate-y-1/2 rounded-full p-1 text-white/45 hover:bg-white/10 hover:text-white"
                      >
                        <X className="h-3.5 w-3.5" />
                      </button>
                    )}
                  </div>
                  {searchQuery.trim() && (
                    <p className="mt-2 text-[11px] text-white/45">
                      {searching
                        ? 'Buscando…'
                        : `${searchHits.length} página${searchHits.length === 1 ? '' : 's'} con coincidencias`}
                    </p>
                  )}
                </div>
                <div className="flex-1 overflow-y-auto p-3">
                  {searchHits.length === 0 ? (
                    <p className="px-2 py-6 text-center text-xs text-white/45">
                      {searchQuery.trim() && !searching ? 'Sin resultados.' : 'Escribe para buscar.'}
                    </p>
                  ) : (
                    <ul className="space-y-2">
                      {searchHits.map((hit) => (
                        <li key={hit.pageKey}>
                          <button
                            onClick={() => jumpToPage(hit.pageKey)}
                            className="w-full rounded-xl border border-white/10 bg-white/5 px-3 py-2 text-left hover:border-gd-blue/60 hover:bg-white/10"
                          >
                            <p className="mb-0.5 flex items-center justify-between text-[11px] font-medium text-sky-300/90">
                              <span>Página {hit.pageNumber}</span>
                              <span className="text-white/40">
                                {hit.count} coincidencia{hit.count === 1 ? '' : 's'}
                              </span>
                            </p>
                            <p className="break-words text-[11px] leading-snug text-white/65">{hit.snippet}</p>
                          </button>
                        </li>
                      ))}
                    </ul>
                  )}
                </div>
              </>
            )}
          </aside>
        )}
      </div>

      {/* Aviso flotante */}
      {notice && (
        <div className="pointer-events-none fixed bottom-5 left-1/2 z-[92] -translate-x-1/2 animate-fade-in">
          <div
            className={`rounded-full px-4 py-2 text-xs font-medium shadow-xl ${
              notice.error ? 'bg-rose-600 text-white' : 'bg-white text-slate-800'
            }`}
          >
            {notice.msg}
          </div>
        </div>
      )}

      {/* Diálogo de texto / nota */}
      {pointDialog && (
        <div
          className="fixed inset-0 z-[90] flex items-center justify-center bg-black/60 p-4 backdrop-blur-sm"
          onClick={() => setPointDialog(null)}
        >
          <div
            className="w-full max-w-md rounded-2xl bg-white p-5 shadow-2xl dark:bg-[#20242b]"
            onClick={(event) => event.stopPropagation()}
          >
            <p className="mb-3 text-sm font-semibold text-slate-800 dark:text-slate-100">
              {pointDialog.kind === 'text' ? 'Insertar texto' : 'Insertar nota'}
            </p>
            <textarea
              autoFocus
              value={pointText}
              onChange={(event) => setPointText(event.target.value)}
              rows={pointDialog.kind === 'note' ? 4 : 3}
              placeholder={pointDialog.kind === 'text' ? 'Escribe el texto…' : 'Escribe la nota…'}
              className="w-full resize-none rounded-xl border border-slate-200 bg-slate-50 px-3 py-2 text-sm text-slate-800 outline-none focus:border-gd-blue focus:bg-white dark:border-white/10 dark:bg-white/5 dark:text-slate-100"
            />
            {pointDialog.kind === 'text' && (
              <div className="mt-3 flex items-center gap-2 text-xs text-slate-500 dark:text-slate-400">
                <span>Tamaño</span>
                {[10, 12, 14, 18, 24].map((size) => (
                  <button
                    key={size}
                    onClick={() => setTextSize(size)}
                    className={`rounded-full px-2.5 py-1 text-[11px] font-medium ${
                      textSize === size
                        ? 'bg-gd-blue text-white'
                        : 'bg-slate-100 text-slate-600 hover:bg-slate-200 dark:bg-white/10 dark:text-slate-300'
                    }`}
                  >
                    {size}
                  </button>
                ))}
              </div>
            )}
            <div className="mt-4 flex justify-end gap-2">
              <button
                onClick={() => setPointDialog(null)}
                className="rounded-full px-4 py-1.5 text-xs font-medium text-slate-600 hover:bg-slate-100 dark:text-slate-300 dark:hover:bg-white/10"
              >
                Cancelar
              </button>
              <button
                onClick={confirmPointDialog}
                disabled={!pointText.trim()}
                className="rounded-full bg-gd-blue px-4 py-1.5 text-xs font-medium text-white shadow-sm hover:brightness-95 disabled:opacity-40"
              >
                Insertar
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Diálogo de guardar */}
      {saveOpen && (
        <div
          className="fixed inset-0 z-[90] flex items-center justify-center bg-black/60 p-4 backdrop-blur-sm"
          onClick={() => {
            if (!saving) setSaveOpen(false)
          }}
        >
          <div
            className="w-full max-w-md rounded-2xl bg-white p-5 shadow-2xl dark:bg-[#20242b]"
            onClick={(event) => event.stopPropagation()}
          >
            <div className="mb-4 flex items-center gap-2">
              <Save className="h-4 w-4 text-gd-blue" />
              <p className="text-sm font-semibold text-slate-800 dark:text-slate-100">Guardar PDF</p>
            </div>

            <div className="mb-3 grid grid-cols-2 gap-2">
              <button
                onClick={() => switchSaveMode('copy')}
                className={`rounded-xl border px-3 py-2 text-left text-xs transition-colors ${
                  saveMode === 'copy'
                    ? 'border-gd-blue bg-gd-blue/10 text-slate-800 dark:text-slate-100'
                    : 'border-slate-200 text-slate-600 hover:bg-slate-50 dark:border-white/10 dark:text-slate-300 dark:hover:bg-white/5'
                }`}
              >
                <span className="block font-semibold">Guardar copia</span>
                <span className="block text-[11px] opacity-70">Crea un archivo nuevo</span>
              </button>
              <button
                onClick={() => switchSaveMode('replace')}
                className={`rounded-xl border px-3 py-2 text-left text-xs transition-colors ${
                  saveMode === 'replace'
                    ? 'border-gd-blue bg-gd-blue/10 text-slate-800 dark:text-slate-100'
                    : 'border-slate-200 text-slate-600 hover:bg-slate-50 dark:border-white/10 dark:text-slate-300 dark:hover:bg-white/5'
                }`}
              >
                <span className="block font-semibold">Reemplazar original</span>
                <span className="block text-[11px] opacity-70">El original va a la papelera</span>
              </button>
            </div>

            <label className="mb-1 block text-[11px] font-medium text-slate-500 dark:text-slate-400">
              Nombre del archivo
            </label>
            <input
              value={saveName}
              onChange={(event) => setSaveName(event.target.value)}
              className="w-full rounded-xl border border-slate-200 bg-slate-50 px-3 py-2 text-sm text-slate-800 outline-none focus:border-gd-blue focus:bg-white dark:border-white/10 dark:bg-white/5 dark:text-slate-100"
            />
            {saveMode === 'replace' && (
              <p className="mt-1.5 text-[11px] text-amber-600 dark:text-amber-400">
                El original se moverá a la papelera solo si la subida termina bien.
              </p>
            )}

            <div className="mt-4 flex items-center justify-between rounded-xl border border-slate-200 px-3 py-2.5 dark:border-white/10">
              <div className="flex items-center gap-2">
                <ShieldCheck className="h-4 w-4 text-slate-500 dark:text-slate-400" />
                <div>
                  <p className="text-xs font-medium text-slate-800 dark:text-slate-100">
                    Proteger con contraseña
                  </p>
                  <p className="text-[11px] text-slate-500 dark:text-slate-400">Cifrado AES-256</p>
                </div>
              </div>
              <button
                onClick={() => setProtectOn((v) => !v)}
                className={`inline-flex h-5 w-10 items-center rounded-full px-0.5 transition-colors ${
                  protectOn ? 'bg-gd-blue' : 'bg-slate-300 dark:bg-white/15'
                }`}
                role="switch"
                aria-checked={protectOn}
              >
                <span
                  className={`h-4 w-4 transform rounded-full bg-white shadow transition-transform ${
                    protectOn ? 'translate-x-5' : 'translate-x-0'
                  }`}
                />
              </button>
            </div>

            {protectOn && (
              <div className="mt-3 space-y-2">
                <div className="relative">
                  <input
                    type={savePwShow ? 'text' : 'password'}
                    value={savePw}
                    onChange={(event) => setSavePw(event.target.value)}
                    placeholder="Contraseña"
                    className="w-full rounded-xl border border-slate-200 bg-slate-50 px-3 py-2 pr-10 text-sm text-slate-800 outline-none focus:border-gd-blue focus:bg-white dark:border-white/10 dark:bg-white/5 dark:text-slate-100"
                  />
                  <button
                    type="button"
                    onClick={() => setSavePwShow((v) => !v)}
                    className="absolute right-2 top-1/2 -translate-y-1/2 rounded-full p-1.5 text-slate-400 hover:bg-slate-100 dark:hover:bg-white/10"
                    title={savePwShow ? 'Ocultar' : 'Mostrar'}
                  >
                    {savePwShow ? <EyeOff className="h-4 w-4" /> : <Eye className="h-4 w-4" />}
                  </button>
                </div>
                <input
                  type={savePwShow ? 'text' : 'password'}
                  value={savePw2}
                  onChange={(event) => setSavePw2(event.target.value)}
                  placeholder="Repetir contraseña"
                  className="w-full rounded-xl border border-slate-200 bg-slate-50 px-3 py-2 text-sm text-slate-800 outline-none focus:border-gd-blue focus:bg-white dark:border-white/10 dark:bg-white/5 dark:text-slate-100"
                />
              </div>
            )}
            {!protectOn && wasEncrypted && (
              <p className="mt-2 text-[11px] text-slate-500 dark:text-slate-400">
                La copia se guardará sin contraseña.
              </p>
            )}

            {saveError && <p className="mt-3 text-xs text-red-500">{saveError}</p>}

            <div className="mt-5 flex justify-end gap-2">
              <button
                onClick={() => setSaveOpen(false)}
                disabled={saving}
                className="rounded-full px-4 py-1.5 text-xs font-medium text-slate-600 hover:bg-slate-100 disabled:opacity-40 dark:text-slate-300 dark:hover:bg-white/10"
              >
                Cancelar
              </button>
              <button
                onClick={() => void doSave()}
                disabled={saving}
                className="inline-flex items-center gap-1.5 rounded-full bg-gd-blue px-4 py-1.5 text-xs font-medium text-white shadow-sm hover:brightness-95 disabled:opacity-50"
              >
                {saving ? (
                  <>
                    <Loader2 className="h-3.5 w-3.5 animate-spin" /> Guardando…
                  </>
                ) : (
                  <>
                    <Save className="h-3.5 w-3.5" /> Guardar
                  </>
                )}
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Pad de firma */}
      {signatureOpen && (
        <PdfSignaturePad
          existing={signature}
          onCancel={() => {
            setSignatureOpen(false)
            pendingSigRef.current = null
          }}
          onSave={onSignatureSaved}
        />
      )}
    </div>
  )
}
