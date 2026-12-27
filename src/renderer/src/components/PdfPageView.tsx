import { useCallback, useEffect, useRef, useState } from 'react'
import type { RenderTask } from 'pdfjs-dist'
import type {
  BaseRect,
  NewAnnotation,
  PageConverter,
  PageEntry,
  PdfAnnotation,
  PdfSource,
  PdfTool,
  PdfWidgetInfo,
  Pt
} from '../pdf/types'

interface Props {
  source: PdfSource
  entry: PageEntry
  pageNumber: number
  converter: PageConverter
  zoom: number
  tool: PdfTool
  color: string
  annotations: PdfAnnotation[]
  widgets: PdfWidgetInfo[]
  formValues: Record<string, string | boolean>
  radioMaps: Record<string, Record<string, string>>
  formsInteractive: boolean
  onFormChange: (name: string, value: string | boolean) => void
  onCreate: (annotation: NewAnnotation) => void
  onPointTool: (kind: 'text' | 'note' | 'signature', x: number, y: number) => void
  registerRef: (key: string, el: HTMLDivElement | null) => void
}

const RECT_TOOLS = new Set(['highlight', 'underline', 'strike'])

function normalizeRect(a: Pt, b: Pt): BaseRect {
  return {
    x: Math.min(a.x, b.x),
    y: Math.min(a.y, b.y),
    w: Math.abs(b.x - a.x),
    h: Math.abs(b.y - a.y)
  }
}

function localPoint(
  el: HTMLElement,
  rotation: number,
  baseW: number,
  baseH: number,
  zoom: number,
  clientX: number,
  clientY: number
): Pt {
  const rect = el.getBoundingClientRect()
  const cx = rect.left + rect.width / 2
  const cy = rect.top + rect.height / 2
  const sx = (clientX - cx) / zoom
  const sy = (clientY - cy) / zoom
  const rad = (rotation * Math.PI) / 180
  const c = Math.cos(rad)
  const s = Math.sin(rad)
  const ux = c * sx + s * sy
  const uy = -s * sx + c * sy
  return {
    x: Math.min(baseW, Math.max(0, ux + baseW / 2)),
    y: Math.min(baseH, Math.max(0, uy + baseH / 2))
  }
}

function AnnotationOverlay({
  annotations,
  draft,
  baseW
}: {
  annotations: PdfAnnotation[]
  draft: { rect?: BaseRect; points?: Pt[]; color: string } | null
  baseW: number
}): JSX.Element {
  return (
    <>
      <svg className="pointer-events-none absolute inset-0 h-full w-full overflow-visible">
        {annotations.map((ann) => {
          if (ann.kind === 'highlight') {
            return (
              <rect
                key={ann.id}
                x={ann.rect.x}
                y={ann.rect.y}
                width={ann.rect.w}
                height={ann.rect.h}
                fill={ann.color}
                fillOpacity={0.35}
              />
            )
          }
          if (ann.kind === 'underline' || ann.kind === 'strike') {
            const y = ann.kind === 'underline' ? ann.rect.y + ann.rect.h - 1 : ann.rect.y + ann.rect.h / 2
            return (
              <line
                key={ann.id}
                x1={ann.rect.x}
                y1={y}
                x2={ann.rect.x + ann.rect.w}
                y2={y}
                stroke={ann.color}
                strokeWidth={1.6}
                strokeOpacity={0.9}
                strokeLinecap="round"
              />
            )
          }
          if (ann.kind === 'pen') {
            if (ann.points.length < 2) return null
            return (
              <polyline
                key={ann.id}
                points={ann.points.map((p) => `${p.x},${p.y}`).join(' ')}
                fill="none"
                stroke={ann.color}
                strokeWidth={ann.width}
                strokeOpacity={0.95}
                strokeLinecap="round"
                strokeLinejoin="round"
              />
            )
          }
          return null
        })}
        {draft?.rect && (
          <rect
            x={draft.rect.x}
            y={draft.rect.y}
            width={draft.rect.w}
            height={draft.rect.h}
            fill={draft.color}
            fillOpacity={0.25}
            stroke={draft.color}
            strokeWidth={1}
            strokeDasharray="4 3"
          />
        )}
        {draft?.points && draft.points.length >= 2 && (
          <polyline
            points={draft.points.map((p) => `${p.x},${p.y}`).join(' ')}
            fill="none"
            stroke={draft.color}
            strokeWidth={2.2}
            strokeOpacity={0.95}
            strokeLinecap="round"
            strokeLinejoin="round"
          />
        )}
      </svg>
      {annotations.map((ann) => {
        if (ann.kind === 'text') {
          const maxWidth = Math.max(ann.size * 2, Math.min(baseW * 0.9, baseW - ann.x - 6))
          return (
            <div
              key={ann.id}
              className="pointer-events-none absolute whitespace-pre-wrap"
              style={{
                left: ann.x,
                top: ann.y,
                maxWidth,
                color: ann.color,
                fontSize: ann.size,
                lineHeight: 1.32,
                overflowWrap: 'anywhere'
              }}
            >
              {ann.text}
            </div>
          )
        }
        if (ann.kind === 'note') {
          return (
            <div
              key={ann.id}
              className="pointer-events-none absolute whitespace-pre-wrap rounded-[2px] border border-amber-600/80 bg-yellow-200/95 px-1.5 py-1 text-amber-900 shadow-sm"
              style={{
                left: ann.x,
                top: ann.y,
                maxWidth: '34%',
                fontSize: 'clamp(8px, 1.1vw, 13px)',
                lineHeight: 1.35
              }}
            >
              {ann.text}
            </div>
          )
        }
        if (ann.kind === 'signature') {
          return (
            <img
              key={ann.id}
              src={ann.png}
              alt=""
              draggable={false}
              className="pointer-events-none absolute select-none object-contain"
              style={{ left: ann.x, top: ann.y, width: ann.w, height: ann.h }}
            />
          )
        }
        return null
      })}
    </>
  )
}

function WidgetView({
  widget,
  pageKey,
  formValues,
  radioMaps,
  interactive,
  onFormChange
}: {
  widget: PdfWidgetInfo
  pageKey: string
  formValues: Record<string, string | boolean>
  radioMaps: Record<string, Record<string, string>>
  interactive: boolean
  onFormChange: (name: string, value: string | boolean) => void
}): JSX.Element | null {
  const { rect, fieldName, kind } = widget
  if (!fieldName || rect.w < 2 || rect.h < 2) return null
  const disabled = widget.readOnly || !interactive
  const fontSize = Math.max(8, Math.min(16, rect.h * 0.62))
  const baseInput =
    'h-full w-full box-border rounded-[2px] border border-sky-500/70 bg-sky-100/40 px-1 text-slate-900 outline-none focus:border-sky-600 focus:bg-white disabled:border-transparent disabled:bg-transparent'

  if (kind === 'checkbox') {
    const checked =
      typeof formValues[fieldName] === 'boolean'
        ? (formValues[fieldName] as boolean)
        : Boolean(widget.initialChecked)
    const size = Math.max(10, Math.min(18, Math.min(rect.w, rect.h)))
    return (
      <div
        className="absolute flex items-center justify-center"
        style={{ left: rect.x, top: rect.y, width: rect.w, height: rect.h }}
        onPointerDown={(e) => e.stopPropagation()}
        onClick={(e) => e.stopPropagation()}
      >
        <input
          type="checkbox"
          checked={checked}
          disabled={disabled}
          onChange={(e) => onFormChange(fieldName, e.target.checked)}
          style={{ width: size, height: size, accentColor: '#2563eb' }}
        />
      </div>
    )
  }

  if (kind === 'radio') {
    const map = radioMaps[fieldName] ?? {}
    const option = (widget.buttonValue && map[widget.buttonValue]) || widget.buttonValue || ''
    const raw =
      typeof formValues[fieldName] === 'string'
        ? (formValues[fieldName] as string)
        : (map[widget.initialValue ?? ''] ?? widget.initialValue ?? '')
    const checked = raw !== '' && raw === option
    const size = Math.max(10, Math.min(18, Math.min(rect.w, rect.h)))
    return (
      <div
        className="absolute flex items-center justify-center"
        style={{ left: rect.x, top: rect.y, width: rect.w, height: rect.h }}
        onPointerDown={(e) => e.stopPropagation()}
        onClick={(e) => e.stopPropagation()}
      >
        <input
          type="radio"
          name={`${pageKey}:${fieldName}`}
          checked={checked}
          disabled={disabled}
          onChange={() => onFormChange(fieldName, option)}
          style={{ width: size, height: size, accentColor: '#2563eb' }}
        />
      </div>
    )
  }

  if (kind === 'dropdown' || kind === 'optionlist') {
    const current =
      typeof formValues[fieldName] === 'string'
        ? (formValues[fieldName] as string)
        : (widget.initialValue ?? '')
    const hasCurrent = widget.options.some((o) => o.exportValue === current)
    return (
      <div
        className="absolute"
        style={{ left: rect.x, top: rect.y, width: rect.w, height: rect.h }}
        onPointerDown={(e) => e.stopPropagation()}
        onClick={(e) => e.stopPropagation()}
      >
        <select
          className={baseInput}
          style={{ fontSize }}
          value={current}
          disabled={disabled}
          onChange={(e) => onFormChange(fieldName, e.target.value)}
        >
          {!hasCurrent && <option value={current}>{current || '—'}</option>}
          {widget.options.map((opt, i) => (
            <option key={`${opt.exportValue}-${i}`} value={opt.exportValue}>
              {opt.displayValue || opt.exportValue}
            </option>
          ))}
        </select>
      </div>
    )
  }

  if (kind === 'text') {
    const value =
      typeof formValues[fieldName] === 'string'
        ? (formValues[fieldName] as string)
        : (widget.initialValue ?? '')
    return (
      <div
        className="absolute"
        style={{ left: rect.x, top: rect.y, width: rect.w, height: rect.h }}
        onPointerDown={(e) => e.stopPropagation()}
        onClick={(e) => e.stopPropagation()}
      >
        {widget.multiline ? (
          <textarea
            className={`${baseInput} resize-none py-0.5 leading-tight`}
            style={{ fontSize }}
            value={value}
            disabled={disabled}
            onChange={(e) => onFormChange(fieldName, e.target.value)}
          />
        ) : (
          <input
            type="text"
            className={baseInput}
            style={{ fontSize }}
            value={value}
            disabled={disabled}
            onChange={(e) => onFormChange(fieldName, e.target.value)}
          />
        )}
      </div>
    )
  }

  return null
}

export function PdfPageView(props: Props): JSX.Element {
  const {
    source,
    entry,
    pageNumber,
    converter,
    zoom,
    tool,
    color,
    annotations,
    widgets,
    formValues,
    radioMaps,
    formsInteractive,
    onFormChange,
    onCreate,
    onPointTool,
    registerRef
  } = props
  const baseW = converter.baseWidth
  const baseH = converter.baseHeight
  const rotation = ((entry.rotation % 360) + 360) % 360
  const swapped = rotation === 90 || rotation === 270
  const boxW = (swapped ? baseH : baseW) * zoom
  const boxH = (swapped ? baseW : baseH) * zoom

  const wrapRef = useRef<HTMLDivElement | null>(null)
  const innerRef = useRef<HTMLDivElement | null>(null)
  const canvasRef = useRef<HTMLCanvasElement | null>(null)
  const [visible, setVisible] = useState(false)
  const [rendered, setRendered] = useState(false)
  const dragRef = useRef<{ mode: 'rect' | 'pen'; start: Pt; points: Pt[] } | null>(null)
  const [draft, setDraft] = useState<{ rect?: BaseRect; points?: Pt[]; color: string } | null>(null)

  useEffect(() => {
    const el = wrapRef.current
    if (!el) return
    const observer = new IntersectionObserver(
      (entries) => {
        for (const item of entries) {
          if (item.isIntersecting) setVisible(true)
        }
      },
      { rootMargin: '700px 0px' }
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
        const dpr = Math.min(window.devicePixelRatio || 1, 2)
        const viewport = page.getViewport({ scale: zoom * dpr, rotation: page.rotate })
        const off = document.createElement('canvas')
        off.width = Math.max(1, Math.floor(viewport.width))
        off.height = Math.max(1, Math.floor(viewport.height))
        const ctx = off.getContext('2d')
        if (!ctx) return
        const renderTask = page.render({ canvasContext: ctx, viewport })
        task = renderTask
        await renderTask.promise
        if (cancelled) return
        const target = canvasRef.current
        if (!target) return
        target.width = off.width
        target.height = off.height
        const tctx = target.getContext('2d')
        if (!tctx) return
        tctx.drawImage(off, 0, 0)
        setRendered(true)
      } catch (err) {
        if ((err as { name?: string })?.name !== 'RenderingCancelledException') {
          // Página ilegible: se deja el hueco en blanco.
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
  }, [visible, zoom, source, entry.pageIndex])

  useEffect(() => {
    setRendered(false)
  }, [source, entry.pageIndex])

  const registerWrap = useCallback(
    (el: HTMLDivElement | null) => {
      wrapRef.current = el
      registerRef(entry.key, el)
    },
    [entry.key, registerRef]
  )

  const getPoint = (clientX: number, clientY: number): Pt => {
    const el = innerRef.current
    if (!el) return { x: 0, y: 0 }
    return localPoint(el, rotation, baseW, baseH, zoom, clientX, clientY)
  }

  const onPointerDown = (event: React.PointerEvent<HTMLDivElement>): void => {
    if (event.button !== 0 || tool === 'read') return
    if (tool === 'text' || tool === 'note' || tool === 'signature') return
    const pt = getPoint(event.clientX, event.clientY)
    try {
      event.currentTarget.setPointerCapture(event.pointerId)
    } catch {
      /* puntero sintético o ya liberado */
    }
    if (RECT_TOOLS.has(tool)) {
      dragRef.current = { mode: 'rect', start: pt, points: [] }
      setDraft({ rect: { x: pt.x, y: pt.y, w: 0, h: 0 }, color })
    } else if (tool === 'pen') {
      dragRef.current = { mode: 'pen', start: pt, points: [pt] }
      setDraft({ points: [pt], color })
    }
  }

  const onPointerMove = (event: React.PointerEvent<HTMLDivElement>): void => {
    const drag = dragRef.current
    if (!drag) return
    const pt = getPoint(event.clientX, event.clientY)
    if (drag.mode === 'rect') {
      setDraft({ rect: normalizeRect(drag.start, pt), color })
    } else {
      const last = drag.points[drag.points.length - 1]
      if (!last || Math.hypot(pt.x - last.x, pt.y - last.y) >= 1.2) {
        drag.points.push(pt)
        setDraft({ points: [...drag.points], color })
      }
    }
  }

  const finishDrag = (event: React.PointerEvent<HTMLDivElement>): void => {
    const drag = dragRef.current
    if (!drag) return
    dragRef.current = null
    setDraft(null)
    try {
      event.currentTarget.releasePointerCapture(event.pointerId)
    } catch {
      /* ignore */
    }
    if (drag.mode === 'rect') {
      const end = getPoint(event.clientX, event.clientY)
      const rect = normalizeRect(drag.start, end)
      if (tool === 'highlight') {
        if (rect.w < 3 || rect.h < 3) return
        onCreate({ kind: tool, color, rect })
      } else if (tool === 'underline' || tool === 'strike') {
        if (rect.w < 3) return
        // Un trazo casi horizontal (h≈0) sigue siendo válido: la línea se dibuja en el borde.
        if (rect.h < 1) rect.h = 1
        onCreate({ kind: tool, color, rect })
      }
    } else if (tool === 'pen') {
      if (drag.points.length < 2) return
      onCreate({ kind: 'pen', color, width: 2.2, points: drag.points })
    }
  }

  const onClick = (event: React.MouseEvent<HTMLDivElement>): void => {
    if (tool !== 'text' && tool !== 'note' && tool !== 'signature') return
    const pt = getPoint(event.clientX, event.clientY)
    onPointTool(tool, pt.x, pt.y)
  }

  const cursor =
    tool === 'read'
      ? 'default'
      : tool === 'text'
        ? 'text'
        : tool === 'signature'
          ? 'copy'
          : 'crosshair'

  return (
    <div
      ref={registerWrap}
      data-page-key={entry.key}
      className="relative mx-auto"
      style={{ width: boxW, height: boxH }}
    >
      <div
        ref={innerRef}
        className="absolute origin-center select-none bg-white shadow-[0_10px_35px_-12px_rgba(0,0,0,0.55)] ring-1 ring-black/10"
        style={{
          width: baseW,
          height: baseH,
          left: (boxW - baseW) / 2,
          top: (boxH - baseH) / 2,
          transform: `rotate(${rotation}deg) scale(${zoom})`,
          cursor
        }}
        onPointerDown={onPointerDown}
        onPointerMove={onPointerMove}
        onPointerUp={finishDrag}
        onPointerCancel={finishDrag}
        onClick={onClick}
      >
        {!rendered && (
          <div className="absolute inset-0 flex items-center justify-center bg-white text-[11px] text-slate-400">
            Página {pageNumber}
          </div>
        )}
        <canvas
          ref={canvasRef}
          className="block h-full w-full"
          style={{ width: baseW, height: baseH }}
        />
        <AnnotationOverlay annotations={annotations} draft={draft} baseW={baseW} />
        {widgets.map((widget) => (
          <WidgetView
            key={widget.id}
            widget={widget}
            pageKey={entry.key}
            formValues={formValues}
            radioMaps={radioMaps}
            interactive={formsInteractive && source.key === 'base'}
            onFormChange={onFormChange}
          />
        ))}
      </div>
    </div>
  )
}
