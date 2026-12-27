import { useEffect, useState } from 'react'
import { AlertTriangle, FileText, Loader2 } from 'lucide-react'
import type { TextPreviewResult, VfsNode } from '@shared/types'

/**
 * Vista previa integrada de texto plano (.txt, .md, código, CSV...).
 *
 * El proceso principal lee solo el comienzo del archivo (streaming si es
 * grande), detecta BOM UTF-8/UTF-16 y descarta binarios; aquí solo se pinta.
 */
export function TextPreview({ node }: { node: VfsNode }): JSX.Element {
  const [result, setResult] = useState<TextPreviewResult | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    let alive = true
    setResult(null)
    setError(null)
    window.api.drive
      .textPreview(node.id)
      .then((res) => {
        if (alive) setResult(res)
      })
      .catch((err) => {
        if (alive) setError(err instanceof Error ? err.message : String(err))
      })
    return () => {
      alive = false
    }
  }, [node.id])

  if (error) {
    return (
      <div className="flex h-full w-full items-center justify-center">
        <div className="flex max-w-md flex-col items-center gap-3 rounded-2xl bg-white/10 p-8 text-center text-white">
          <AlertTriangle className="h-9 w-9 text-amber-400" />
          <p className="text-sm font-medium">No se pudo abrir el archivo</p>
          <p className="text-xs text-white/60">{error}</p>
        </div>
      </div>
    )
  }

  if (result === null) {
    return (
      <div className="flex h-full w-full flex-col items-center justify-center gap-3 text-white/70">
        <Loader2 className="h-8 w-8 animate-spin" />
        <span className="text-xs">Abriendo archivo.</span>
      </div>
    )
  }

  const empty = result.text.length === 0

  return (
    <div className="flex h-full w-full justify-center overflow-hidden">
      <div className="flex h-full w-full max-w-[960px] flex-col overflow-hidden rounded-2xl bg-white shadow-2xl ring-1 ring-black/10">
        <div className="flex items-center gap-2 border-b border-slate-200 px-6 py-3 text-slate-500">
          <FileText className="h-4 w-4" />
          <span className="text-[11px] font-medium uppercase tracking-wide">
            Texto plano · solo lectura
          </span>
        </div>
        {result.truncated && (
          <div className="border-b border-amber-200 bg-amber-50 px-6 py-2 text-[11px] text-amber-700">
            Vista previa limitada a los primeros caracteres. Descarga el archivo para verlo
            completo.
          </div>
        )}
        {empty ? (
          <div className="flex flex-1 flex-col items-center justify-center gap-2 px-8 py-16 text-center text-slate-500">
            <FileText className="h-10 w-10 text-slate-300" />
            <p className="text-sm font-medium text-slate-600">Archivo vacío</p>
          </div>
        ) : (
          <pre className="docx-scroll min-h-0 flex-1 overflow-auto whitespace-pre-wrap break-words px-6 py-5 font-mono text-[13px] leading-relaxed text-slate-800">
            {result.text}
          </pre>
        )}
      </div>
    </div>
  )
}
