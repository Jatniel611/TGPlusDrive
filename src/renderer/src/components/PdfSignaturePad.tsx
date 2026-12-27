import { useEffect, useRef, useState } from 'react'
import { Eraser, X } from 'lucide-react'

const W = 560
const H = 190

export function PdfSignaturePad({
  existing,
  onCancel,
  onSave
}: {
  existing: string | null
  onCancel: () => void
  onSave: (png: string) => void
}): JSX.Element {
  const canvasRef = useRef<HTMLCanvasElement | null>(null)
  const drawing = useRef(false)
  const last = useRef<{ x: number; y: number } | null>(null)
  const [hasInk, setHasInk] = useState(false)

  useEffect(() => {
    const canvas = canvasRef.current
    if (!canvas) return
    const ctx = canvas.getContext('2d')
    if (!ctx) return
    ctx.clearRect(0, 0, W, H)
    ctx.lineCap = 'round'
    ctx.lineJoin = 'round'
    ctx.strokeStyle = '#111827'
    ctx.lineWidth = 2.8
  }, [])

  const pointOf = (event: React.PointerEvent<HTMLCanvasElement>): { x: number; y: number } => {
    const canvas = canvasRef.current!
    const rect = canvas.getBoundingClientRect()
    return {
      x: ((event.clientX - rect.left) / rect.width) * W,
      y: ((event.clientY - rect.top) / rect.height) * H
    }
  }

  const down = (event: React.PointerEvent<HTMLCanvasElement>): void => {
    event.preventDefault()
    const ctx = canvasRef.current?.getContext('2d')
    if (!ctx) return
    try {
      event.currentTarget.setPointerCapture(event.pointerId)
    } catch {
      /* puntero sintético o ya liberado */
    }
    drawing.current = true
    const pt = pointOf(event)
    last.current = pt
    ctx.beginPath()
    ctx.fillStyle = '#111827'
    ctx.arc(pt.x, pt.y, 1.6, 0, Math.PI * 2)
    ctx.fill()
    setHasInk(true)
  }

  const move = (event: React.PointerEvent<HTMLCanvasElement>): void => {
    if (!drawing.current) return
    const ctx = canvasRef.current?.getContext('2d')
    const prev = last.current
    if (!ctx || !prev) return
    const pt = pointOf(event)
    ctx.beginPath()
    ctx.moveTo(prev.x, prev.y)
    ctx.lineTo(pt.x, pt.y)
    ctx.stroke()
    last.current = pt
  }

  const up = (event: React.PointerEvent<HTMLCanvasElement>): void => {
    if (!drawing.current) return
    drawing.current = false
    last.current = null
    try {
      event.currentTarget.releasePointerCapture(event.pointerId)
    } catch {
      /* ignore */
    }
  }

  const clear = (): void => {
    const ctx = canvasRef.current?.getContext('2d')
    if (!ctx) return
    ctx.clearRect(0, 0, W, H)
    setHasInk(false)
  }

  const save = (): void => {
    const canvas = canvasRef.current
    if (!canvas || !hasInk) return
    const ctx = canvas.getContext('2d')
    if (!ctx) return
    const data = ctx.getImageData(0, 0, W, H).data
    let minX = W
    let minY = H
    let maxX = -1
    let maxY = -1
    for (let y = 0; y < H; y++) {
      for (let x = 0; x < W; x++) {
        if (data[(y * W + x) * 4 + 3] > 8) {
          if (x < minX) minX = x
          if (x > maxX) maxX = x
          if (y < minY) minY = y
          if (y > maxY) maxY = y
        }
      }
    }
    if (maxX < minX || maxY < minY) return
    const pad = 8
    minX = Math.max(0, minX - pad)
    minY = Math.max(0, minY - pad)
    maxX = Math.min(W - 1, maxX + pad)
    maxY = Math.min(H - 1, maxY + pad)
    const cropW = maxX - minX + 1
    const cropH = maxY - minY + 1
    const out = document.createElement('canvas')
    out.width = cropW
    out.height = cropH
    const octx = out.getContext('2d')
    if (!octx) return
    octx.drawImage(canvas, minX, minY, cropW, cropH, 0, 0, cropW, cropH)
    onSave(out.toDataURL('image/png'))
  }

  return (
    <div
      className="fixed inset-0 z-[95] flex items-center justify-center bg-black/60 p-4 backdrop-blur-sm"
      onClick={onCancel}
    >
      <div
        className="w-full max-w-xl overflow-hidden rounded-2xl bg-white shadow-2xl dark:bg-[#20242b]"
        onClick={(event) => event.stopPropagation()}
      >
        <div className="flex items-center justify-between border-b border-slate-100 px-5 py-3 dark:border-white/10">
          <div>
            <p className="text-sm font-semibold text-slate-800 dark:text-slate-100">Firma</p>
            <p className="text-[11px] text-slate-500 dark:text-slate-400">
              Dibuja tu firma con el ratón o el lápiz
            </p>
          </div>
          <button
            onClick={onCancel}
            className="rounded-full p-1.5 text-slate-500 hover:bg-slate-100 dark:hover:bg-white/10"
          >
            <X className="h-4 w-4" />
          </button>
        </div>
        <div className="p-4">
          {existing && (
            <div className="mb-3 rounded-xl border border-slate-200 bg-slate-50 p-3 dark:border-white/10 dark:bg-white/5">
              <p className="mb-1 text-[11px] text-slate-500 dark:text-slate-400">Firma guardada</p>
              <img src={existing} alt="Firma" className="mx-auto max-h-20 object-contain" />
            </div>
          )}
          <div className="overflow-hidden rounded-xl border-2 border-dashed border-slate-300 bg-white">
            <canvas
              ref={canvasRef}
              width={W}
              height={H}
              className="block w-full touch-none"
              style={{ aspectRatio: `${W} / ${H}`, cursor: 'crosshair' }}
              onPointerDown={down}
              onPointerMove={move}
              onPointerUp={up}
              onPointerCancel={up}
            />
          </div>
          <div className="mt-4 flex items-center justify-between gap-2">
            <button
              onClick={clear}
              className="inline-flex items-center gap-1.5 rounded-full px-3 py-1.5 text-xs text-slate-600 hover:bg-slate-100 dark:text-slate-300 dark:hover:bg-white/10"
            >
              <Eraser className="h-4 w-4" /> Limpiar
            </button>
            <div className="flex items-center gap-2">
              <button
                onClick={onCancel}
                className="rounded-full px-4 py-1.5 text-xs font-medium text-slate-600 hover:bg-slate-100 dark:text-slate-300 dark:hover:bg-white/10"
              >
                Cancelar
              </button>
              <button
                onClick={save}
                disabled={!hasInk}
                className="rounded-full bg-gd-blue px-4 py-1.5 text-xs font-medium text-white shadow-sm transition-colors hover:brightness-95 disabled:cursor-not-allowed disabled:opacity-40"
              >
                Usar esta firma
              </button>
            </div>
          </div>
        </div>
      </div>
    </div>
  )
}
