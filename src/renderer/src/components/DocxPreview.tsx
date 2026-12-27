import { useEffect, useMemo, useState } from 'react'
import DOMPurify from 'dompurify'
import { AlertTriangle, FileText, Loader2 } from 'lucide-react'
import type { VfsNode } from '@shared/types'

/**
 * Vista previa integrada de .docx (solo lectura).
 *
 * El proceso principal convierte el documento a HTML con Mammoth (las imágenes
 * viajan como data URI) y aquí se sanea con DOMPurify antes de pintarlo.
 */
export function DocxPreview({ node }: { node: VfsNode }): JSX.Element {
  const [html, setHtml] = useState<string | null>(null)
  const [messages, setMessages] = useState<string[]>([])
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    let alive = true
    setHtml(null)
    setError(null)
    setMessages([])
    window.api.drive
      .docxPreview(node.id)
      .then((res) => {
        if (!alive) return
        setHtml(res.html)
        setMessages(res.messages)
      })
      .catch((err) => {
        if (!alive) return
        setError(err instanceof Error ? err.message : String(err))
      })
    return () => {
      alive = false
    }
  }, [node.id])

  const clean = useMemo(() => {
    if (html === null) return ''
    return DOMPurify.sanitize(html, {
      USE_PROFILES: { html: true },
      ADD_ATTR: ['target', 'rel']
    })
  }, [html])

  if (error) {
    return (
      <div className="flex h-full w-full items-center justify-center">
        <div className="flex max-w-md flex-col items-center gap-3 rounded-2xl bg-white/10 p-8 text-center text-white">
          <AlertTriangle className="h-9 w-9 text-amber-400" />
          <p className="text-sm font-medium">No se pudo abrir el documento</p>
          <p className="text-xs text-white/60">{error}</p>
        </div>
      </div>
    )
  }

  if (html === null) {
    return (
      <div className="flex h-full w-full flex-col items-center justify-center gap-3 text-white/70">
        <Loader2 className="h-8 w-8 animate-spin" />
        <span className="text-xs">Abriendo documento…</span>
      </div>
    )
  }

  const empty = clean.replace(/<[^>]*>/g, '').trim().length === 0 && !/data:image/i.test(clean)

  return (
    <div className="flex h-full w-full justify-center overflow-hidden">
      <div className="docx-scroll h-full w-full max-w-[920px] overflow-y-auto rounded-2xl bg-white shadow-2xl ring-1 ring-black/10">
        <div className="flex items-center gap-2 border-b border-slate-200 px-8 py-4 text-slate-500">
          <FileText className="h-4 w-4" />
          <span className="text-[11px] font-medium uppercase tracking-wide">
            Documento de Word · solo lectura
          </span>
        </div>
        {empty ? (
          <div className="flex flex-col items-center gap-2 px-8 py-16 text-center text-slate-500">
            <FileText className="h-10 w-10 text-slate-300" />
            <p className="text-sm font-medium text-slate-600">Documento vacío</p>
            <p className="text-xs">No se encontró contenido visible en este .docx.</p>
          </div>
        ) : (
          <article
            className="docx-content mx-auto max-w-[780px] px-8 py-8 text-slate-800 sm:px-12 sm:py-10"
            dangerouslySetInnerHTML={{ __html: clean }}
          />
        )}
        {messages.length > 0 && (
          <div className="border-t border-slate-100 px-8 py-3 text-[11px] text-slate-400">
            {messages.slice(0, 3).join(' · ')}
          </div>
        )}
      </div>
    </div>
  )
}
