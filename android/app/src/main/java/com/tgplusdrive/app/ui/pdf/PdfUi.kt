package com.tgplusdrive.app.ui.pdf

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.tgplusdrive.app.ui.icons.LucideHand
import com.tgplusdrive.app.ui.icons.LucideHighlighter
import com.tgplusdrive.app.ui.icons.LucidePenLine
import com.tgplusdrive.app.ui.icons.LucideSignature
import com.tgplusdrive.app.ui.icons.LucideStickyNote
import com.tgplusdrive.app.ui.icons.LucideStrikethrough
import com.tgplusdrive.app.ui.icons.LucideType
import com.tgplusdrive.app.ui.icons.LucideUnderline

/** Paleta oscura del visor de PDF (coherente con el visor de video/audio). */
internal object PdfUiColors {
    val bg = Color(0xFF0B1220)
    val surface = Color(0xFF111827)
    val surfaceAlt = Color(0xFF1E293B)
    val surfaceHigh = Color(0xFF273449)
    val border = Color(0xFF334155)
    val text = Color(0xFFF1F5F9)
    val muted = Color(0xFFA8B4C7)
    val subtle = Color(0xFF7C8BA1)
    val danger = Color(0xFFF87171)
    val warning = Color(0xFFFBBF24)
}

/** Herramienta activa del visor. `Read` también permite rellenar formularios. */
internal enum class PdfTool { Read, Highlight, Underline, Strike, Pen, Text, Note, Signature }

internal val PdfDrawingTools = setOf(PdfTool.Highlight, PdfTool.Underline, PdfTool.Strike, PdfTool.Pen)
internal val PdfTapTools = setOf(PdfTool.Text, PdfTool.Note, PdfTool.Signature)

internal fun PdfTool.icon(): ImageVector = when (this) {
    PdfTool.Read -> LucideHand
    PdfTool.Highlight -> LucideHighlighter
    PdfTool.Underline -> LucideUnderline
    PdfTool.Strike -> LucideStrikethrough
    PdfTool.Pen -> LucidePenLine
    PdfTool.Text -> LucideType
    PdfTool.Note -> LucideStickyNote
    PdfTool.Signature -> LucideSignature
}

internal fun PdfTool.label(): String = when (this) {
    PdfTool.Read -> "Ver"
    PdfTool.Highlight -> "Resaltar"
    PdfTool.Underline -> "Subrayar"
    PdfTool.Strike -> "Tachar"
    PdfTool.Pen -> "Lápiz"
    PdfTool.Text -> "Texto"
    PdfTool.Note -> "Nota"
    PdfTool.Signature -> "Firma"
}

internal fun PdfTool.hint(hasSignature: Boolean): String = when (this) {
    PdfTool.Read -> ""
    PdfTool.Highlight -> "Desliza el dedo sobre el texto para resaltarlo"
    PdfTool.Underline -> "Arrastra de izquierda a derecha debajo del texto"
    PdfTool.Strike -> "Arrastra sobre el texto para tacharlo"
    PdfTool.Pen -> "Dibuja con el dedo sobre la página"
    PdfTool.Text -> "Toca la página donde quieras añadir texto"
    PdfTool.Note -> "Toca la página para colocar una nota"
    PdfTool.Signature -> if (hasSignature) "Toca la página para colocar la firma" else "Elige o dibuja una firma"
}

internal data class PdfInkColor(val name: String, val argb: Int)

internal val PdfInkPalette: List<PdfInkColor> = listOf(
    PdfInkColor("Amarillo", 0xFFFACC15.toInt()),
    PdfInkColor("Azul", 0xFF2563EB.toInt()),
    PdfInkColor("Rojo", 0xFFDC2626.toInt()),
    PdfInkColor("Negro", 0xFF111827.toInt()),
    PdfInkColor("Verde", 0xFF059669.toInt()),
    PdfInkColor("Naranja", 0xFFEA580C.toInt()),
    PdfInkColor("Morado", 0xFF7C3AED.toInt())
)

internal fun PdfTool.usesColor(): Boolean =
    this == PdfTool.Highlight || this == PdfTool.Underline ||
        this == PdfTool.Strike || this == PdfTool.Pen || this == PdfTool.Text

internal fun PdfTool.strokeWidthPt(): Float = when (this) {
    PdfTool.Highlight -> 14f
    PdfTool.Pen -> 2.4f
    PdfTool.Underline -> 1.6f
    PdfTool.Strike -> 1.8f
    else -> 2f
}

internal fun PdfTool.strokeAlpha(): Float = if (this == PdfTool.Highlight) 0.36f else 1f

internal fun PdfTool.strokeArgb(inkArgb: Int, highlightArgb: Int): Int =
    if (this == PdfTool.Highlight) highlightArgb else inkArgb

internal fun fieldTypeLabel(type: com.tgplusdrive.app.pdf.PdfFieldType): String = when (type) {
    com.tgplusdrive.app.pdf.PdfFieldType.Text -> "Texto"
    com.tgplusdrive.app.pdf.PdfFieldType.Checkbox -> "Casilla"
    com.tgplusdrive.app.pdf.PdfFieldType.Radio -> "Opción única"
    com.tgplusdrive.app.pdf.PdfFieldType.Choice -> "Lista"
    com.tgplusdrive.app.pdf.PdfFieldType.Button -> "Botón"
    com.tgplusdrive.app.pdf.PdfFieldType.Other -> "Campo"
}

internal fun fieldValueLabel(field: com.tgplusdrive.app.pdf.PdfFieldInfo): String = when (field.type) {
    com.tgplusdrive.app.pdf.PdfFieldType.Checkbox -> if (field.checked) "Marcado" else "Sin marcar"
    com.tgplusdrive.app.pdf.PdfFieldType.Radio,
    com.tgplusdrive.app.pdf.PdfFieldType.Choice -> {
        val selected = field.options.firstOrNull { it.value == field.value }
        selected?.label ?: field.value.takeIf { it.isNotBlank() } ?: "(sin seleccionar)"
    }
    com.tgplusdrive.app.pdf.PdfFieldType.Text -> field.value.takeIf { it.isNotBlank() } ?: "(vacío)"
    else -> field.value.takeIf { it.isNotBlank() } ?: "(sin valor)"
}

/** Estado de zoom/desplazamiento compartido entre la barra inferior y la página. */
internal class PdfZoomState {
    var zoom by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)

    fun reset() {
        zoom = 1f
        offset = Offset.Zero
    }
}
