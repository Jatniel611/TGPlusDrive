package com.tgplusdrive.app.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Log
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

// ---------------------------------------------------------------- modelos

data class PdfRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun contains(x: Float, y: Float, pad: Float = 0f): Boolean =
        x >= left - pad && x <= right + pad && y >= top - pad && y <= bottom + pad
}

data class PdfPageInfo(
    val index: Int,
    /** Ancho visible en puntos (ya aplicada la rotación intrínseca de la página). */
    val widthPt: Float,
    /** Alto visible en puntos (ya aplicada la rotación intrínseca de la página). */
    val heightPt: Float,
    /** Rotación intrínseca en grados (0, 90, 180 o 270). */
    val rotation: Int
)

enum class PdfFieldType { Text, Checkbox, Radio, Choice, Button, Other }

data class PdfFieldOption(val label: String, val value: String)

data class PdfFieldWidget(val pageIndex: Int, val rect: PdfRect)

data class PdfFieldInfo(
    val name: String,
    val type: PdfFieldType,
    val value: String,
    val checked: Boolean,
    val options: List<PdfFieldOption>,
    val readOnly: Boolean,
    val multiline: Boolean = false,
    val widgets: List<PdfFieldWidget> = emptyList(),
    /** Nombre legible (nombre alternativo/tooltip si el PDF lo trae). */
    val label: String = name
) {
    val pageIndex: Int get() = widgets.firstOrNull()?.pageIndex ?: -1
}

data class PdfDocumentInfo(
    val pages: List<PdfPageInfo>,
    val fields: List<PdfFieldInfo>,
    val encrypted: Boolean = false
) {
    val pageCount: Int get() = pages.size
}

// ------------------------------------------------------------ coordenadas

/**
 * Traduce entre las coordenadas normalizadas de la página tal como se ve
 * (0..1, origen arriba-izquierda, con la rotación intrínseca ya aplicada) y
 * el espacio de usuario PDF (puntos, origen abajo-izquierda).
 */
class PageMap(private val crop: PDRectangle, val rotation: Int) {
    private val cropW: Float = crop.width.coerceAtLeast(1f)
    private val cropH: Float = crop.height.coerceAtLeast(1f)
    private val lowerX: Float = crop.lowerLeftX
    private val lowerY: Float = crop.lowerLeftY
    private val swapped: Boolean = rotation == 90 || rotation == 270
    val visualW: Float = if (swapped) cropH else cropW
    val visualH: Float = if (swapped) cropW else cropH

    fun visualPointsToPdf(vx: Float, vy: Float): FloatArray {
        val u: Float
        val v: Float
        when (rotation) {
            90 -> {
                u = vy
                v = vx
            }
            180 -> {
                u = cropW - vx
                v = vy
            }
            270 -> {
                u = cropW - vy
                v = cropH - vx
            }
            else -> {
                u = vx
                v = cropH - vy
            }
        }
        return floatArrayOf(lowerX + u, lowerY + v)
    }

    /** (x, y) normalizado en la página visible -> (X, Y) en espacio PDF. */
    fun toPdf(x: Float, y: Float): FloatArray = visualPointsToPdf(x * visualW, y * visualH)

    /** (X, Y) en espacio PDF -> (x, y) normalizado en la página visible. */
    fun toVisualNorm(px: Float, py: Float): FloatArray {
        val u = px - lowerX
        val v = py - lowerY
        val vx: Float
        val vy: Float
        when (rotation) {
            90 -> {
                vx = v
                vy = u
            }
            180 -> {
                vx = cropW - u
                vy = v
            }
            270 -> {
                vx = cropH - v
                vy = cropW - u
            }
            else -> {
                vx = u
                vy = cropH - v
            }
        }
        return floatArrayOf(vx / visualW, vy / visualH)
    }

    /** Rectángulo normalizado -> rectángulo PDF alineado a ejes [minX, minY, maxX, maxY]. */
    fun visualRectToPdf(l: Float, t: Float, r: Float, b: Float): FloatArray {
        val vx0 = l * visualW
        val vx1 = r * visualW
        val vy0 = t * visualH
        val vy1 = b * visualH
        val p1 = visualPointsToPdf(vx0, vy0)
        val p2 = visualPointsToPdf(vx1, vy0)
        val p3 = visualPointsToPdf(vx0, vy1)
        val p4 = visualPointsToPdf(vx1, vy1)
        val minX = min(min(p1[0], p2[0]), min(p3[0], p4[0]))
        val maxX = max(max(p1[0], p2[0]), max(p3[0], p4[0]))
        val minY = min(min(p1[1], p2[1]), min(p3[1], p4[1]))
        val maxY = max(max(p1[1], p2[1]), max(p3[1], p4[1]))
        return floatArrayOf(minX, minY, maxX, maxY)
    }
}

private fun normalizeRotation(value: Int): Int {
    val r = ((value % 360) + 360) % 360
    return ((r + 45) / 90 * 90) % 360
}

fun pageMap(page: PDPage): PageMap {
    val crop = runCatching { page.getCropBox() }.getOrNull()
        ?.takeIf { it.width > 0f && it.height > 0f }
        ?: runCatching { page.getMediaBox() }.getOrNull()
        ?: PDRectangle(612f, 792f)
    val rotation = normalizeRotation(runCatching { page.getRotation() }.getOrDefault(0))
    return PageMap(crop, rotation)
}

// ---------------------------------------------------------------- motor

object PdfEngine {
    private const val TAG = "PdfEngine"
    @Volatile
    private var ready = false
    @Volatile
    private var fontBytes: ByteArray? = null

    fun init(context: Context) {
        if (ready) return
        synchronized(this) {
            if (ready) return
            PDFBoxResourceLoader.init(context.applicationContext)
            fontBytes = runCatching {
                context.applicationContext.assets.open("fonts/NotoSans-Regular.ttf")
                    .use { it.readBytes() }
            }.getOrNull()
            ready = true
        }
    }

    fun friendlyError(error: Throwable): String = when (error) {
        is InvalidPasswordException ->
            "Este PDF está protegido con contraseña."
        else -> error.message?.takeIf { it.isNotBlank() } ?: "Error al procesar el PDF"
    }

    private fun memorySettings(context: Context): MemoryUsageSetting {
        val tempDir = File(context.cacheDir, "pdf-tmp").apply { mkdirs() }
        return MemoryUsageSetting.setupMixed(24L * 1024L * 1024L).setTempDir(tempDir)
    }

    fun load(file: File, context: Context, password: String? = null): PDDocument {
        init(context)
        val settings = memorySettings(context)
        return if (password == null) {
            PDDocument.load(file, settings)
        } else {
            PDDocument.load(file, password, settings)
        }
    }

    /**
     * Protege el documento con contraseña de usuario (AES-256) antes de guardarlo.
     * Se usa la misma contraseña como propietario y se permiten todas las acciones
     * para que el archivo se pueda leer y editar tras introducir la contraseña.
     */
    fun applyPassword(doc: PDDocument, password: String) {
        if (password.isEmpty()) throw IllegalArgumentException("La contraseña no puede estar vacía")
        val permissions = AccessPermission.getOwnerAccessPermission()
        val policy = StandardProtectionPolicy(password, password, permissions)
        policy.setEncryptionKeyLength(256)
        policy.setPreferAES(true)
        doc.protect(policy)
    }

    // ------------------------------------------------------------ metadatos

    fun readInfo(file: File, context: Context): PdfDocumentInfo {
        val doc = load(file, context)
        try {
            val pages = ArrayList<PdfPageInfo>()
            val count = doc.getNumberOfPages()
            for (i in 0 until count) {
                val map = pageMap(doc.getPage(i))
                pages.add(PdfPageInfo(i, map.visualW, map.visualH, map.rotation))
            }
            return PdfDocumentInfo(pages, readFields(doc))
        } finally {
            runCatching { doc.close() }
        }
    }

    private fun readFields(doc: PDDocument): List<PdfFieldInfo> {
        val form: PDAcroForm = runCatching { doc.getDocumentCatalog()?.getAcroForm() }.getOrNull()
            ?: return emptyList()
        val fields: List<PDField> = runCatching { form.getFieldTree().toList() }
            .getOrElse { runCatching { form.getFields() }.getOrDefault(emptyList()) }
        val out = ArrayList<PdfFieldInfo>()
        for (field in fields) {
            val name = runCatching { field.getFullyQualifiedName() }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: runCatching { field.getPartialName() }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: continue
            val widgets = ArrayList<PdfFieldWidget>()
            val rawWidgets = runCatching { field.getWidgets() }.getOrDefault(emptyList())
            for (widget in rawWidgets) {
                val pageIndex = widgetPageIndex(doc, widget)
                if (pageIndex < 0) continue
                val rect = widgetRect(doc, widget, pageIndex) ?: continue
                widgets.add(PdfFieldWidget(pageIndex, rect))
            }
            val readOnly = runCatching { field.isReadOnly }.getOrDefault(false)
            val label = runCatching { field.getAlternateFieldName() }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: name
            when (field) {
                is PDTextField -> out.add(
                    PdfFieldInfo(
                        name = name,
                        type = PdfFieldType.Text,
                        value = runCatching { field.getValue() }.getOrNull().orEmpty(),
                        checked = false,
                        options = emptyList(),
                        readOnly = readOnly,
                        multiline = runCatching { field.isMultiline }.getOrDefault(false),
                        widgets = widgets,
                        label = label
                    )
                )
                is PDCheckBox -> out.add(
                    PdfFieldInfo(
                        name = name,
                        type = PdfFieldType.Checkbox,
                        value = "",
                        checked = runCatching { field.isChecked }.getOrDefault(false),
                        options = emptyList(),
                        readOnly = readOnly,
                        widgets = widgets,
                        label = label
                    )
                )
                is PDRadioButton -> out.add(
                    PdfFieldInfo(
                        name = name,
                        type = PdfFieldType.Radio,
                        value = radioSelectedValue(field),
                        checked = false,
                        options = buttonOptions(field),
                        readOnly = readOnly,
                        widgets = widgets,
                        label = label
                    )
                )
                is PDChoice -> {
                    val display = runCatching { field.getOptionsDisplayValues() }.getOrNull().orEmpty()
                    val export = runCatching { field.getOptionsExportValues() }.getOrNull().orEmpty()
                    val options = display.mapIndexed { idx, label ->
                        PdfFieldOption(label, export.getOrNull(idx) ?: label)
                    }
                    out.add(
                        PdfFieldInfo(
                            name = name,
                            type = PdfFieldType.Choice,
                            value = runCatching { field.getValue() }.getOrNull()?.firstOrNull().orEmpty(),
                            checked = false,
                            options = options,
                            readOnly = readOnly,
                            widgets = widgets,
                            label = label
                        )
                    )
                }
                is PDButton -> {
                    if (!runCatching { field.isPushButton }.getOrDefault(true)) {
                        out.add(
                            PdfFieldInfo(
                                name = name,
                                type = PdfFieldType.Radio,
                                value = radioSelectedValue(field),
                                checked = false,
                                options = buttonOptions(field),
                                readOnly = readOnly,
                                widgets = widgets,
                                label = label
                            )
                        )
                    }
                }
                else -> Unit
            }
        }
        return out
    }

    private fun radioSelectedValue(field: PDButton): String {
        val selected = if (field is PDRadioButton) {
            runCatching { field.getSelectedExportValues() }.getOrNull().orEmpty()
                .firstOrNull { it.isNotBlank() && it != "Off" }
        } else null
        if (selected != null) return selected
        val raw = runCatching { field.getValueAsString() }.getOrNull().orEmpty()
        return if (raw == "Off") "" else raw
    }

    private fun buttonOptions(field: PDButton): List<PdfFieldOption> {
        val export = runCatching { field.getExportValues() }.getOrNull().orEmpty()
            .filter { it.isNotBlank() }
        val on = runCatching { field.getOnValues() }.getOrNull().orEmpty()
            .filter { it.isNotBlank() && it != "Off" }
        val raw = if (export.isNotEmpty()) export else on.toList()
        return raw.distinct().map { PdfFieldOption(it, it) }
    }

    private fun widgetPageIndex(doc: PDDocument, widget: com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget): Int {
        val direct = runCatching { widget.getPage() }.getOrNull()
        if (direct != null) {
            val idx = runCatching { doc.getPages().indexOf(direct) }.getOrDefault(-1)
            if (idx >= 0) return idx
        }
        for (i in 0 until doc.getNumberOfPages()) {
            val anns = runCatching { doc.getPage(i).getAnnotations() }.getOrNull() ?: continue
            if (anns.any { it.getCOSObject() === widget.getCOSObject() }) return i
        }
        return -1
    }

    private fun widgetRect(doc: PDDocument, widget: com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget, pageIndex: Int): PdfRect? {
        val rect = runCatching { widget.getRectangle() }.getOrNull() ?: return null
        val map = pageMap(doc.getPage(pageIndex))
        val corners = arrayOf(
            rect.lowerLeftX to rect.lowerLeftY,
            rect.upperRightX to rect.lowerLeftY,
            rect.lowerLeftX to rect.upperRightY,
            rect.upperRightX to rect.upperRightY
        )
        var minX = 1f
        var minY = 1f
        var maxX = 0f
        var maxY = 0f
        for ((x, y) in corners) {
            val n = map.toVisualNorm(x, y)
            minX = min(minX, n[0])
            minY = min(minY, n[1])
            maxX = max(maxX, n[0])
            maxY = max(maxY, n[1])
        }
        minX = minX.coerceIn(0f, 1f)
        minY = minY.coerceIn(0f, 1f)
        maxX = maxX.coerceIn(0f, 1f)
        maxY = maxY.coerceIn(0f, 1f)
        if (maxX - minX < 0.001f || maxY - minY < 0.001f) return null
        return PdfRect(minX, minY, maxX, maxY)
    }

    // ------------------------------------------------------------- fuentes

    private fun loadFont(doc: PDDocument): PDFont {
        val bytes = fontBytes
        if (bytes != null) {
            runCatching { PDType0Font.load(doc, ByteArrayInputStream(bytes), true) }
                .getOrNull()
                ?.let { return it }
        }
        return PDType1Font.HELVETICA
    }

    private fun supportsGlyph(font: PDFont, codePoint: Int): Boolean = when (font) {
        is PDType0Font -> runCatching { font.hasGlyph(codePoint) }.getOrDefault(false)
        is PDType1Font -> runCatching {
            font.hasGlyph(String(Character.toChars(codePoint)))
        }.getOrDefault(false)
        else -> codePoint in 32..126
    }

    private fun sanitizeForFont(font: PDFont, text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val count = Character.charCount(cp)
            when {
                cp == '\n'.code -> out.append('\n')
                cp == '\t'.code -> out.append(' ')
                cp == '\r'.code -> Unit
                cp == ' '.code -> out.append(' ')
                supportsGlyph(font, cp) -> out.appendCodePoint(cp)
                else -> out.append('?')
            }
            i += count
        }
        return out.toString()
    }

    private fun textWidth(font: PDFont, text: String, size: Float): Float =
        runCatching { font.getStringWidth(text) / 1000f * size }
            .getOrDefault(text.length * size * 0.55f)

    private fun wrapText(font: PDFont, text: String, size: Float, maxWidth: Float): List<String> {
        val result = ArrayList<String>()
        val paragraphs = text.replace("\r\n", "\n").split('\n')
        val width = maxWidth.coerceAtLeast(size)
        for (para in paragraphs) {
            if (para.isBlank()) {
                result.add("")
                continue
            }
            val words = para.trim().split(Regex("\\s+"))
            val line = StringBuilder()
            fun flush() {
                if (line.isNotEmpty()) {
                    result.add(line.toString())
                    line.setLength(0)
                }
            }
            for (word in words) {
                val candidate = if (line.isEmpty()) word else "$line $word"
                if (textWidth(font, candidate, size) <= width) {
                    line.setLength(0)
                    line.append(candidate)
                } else {
                    flush()
                    if (textWidth(font, word, size) <= width) {
                        line.append(word)
                    } else {
                        val chunk = StringBuilder()
                        for (ch in word) {
                            val test = chunk.toString() + ch
                            if (chunk.isNotEmpty() && textWidth(font, test, size) > width) {
                                result.add(chunk.toString())
                                chunk.setLength(0)
                            }
                            chunk.append(ch)
                        }
                        if (chunk.isNotEmpty()) line.append(chunk)
                    }
                }
            }
            flush()
        }
        if (result.isEmpty()) result.add("")
        return result
    }

    private fun fontAscent(font: PDFont, size: Float): Float {
        val ascent = runCatching { font.getFontDescriptor()?.getAscent() }.getOrNull()
        val fraction = if (ascent != null && ascent > 0f) ascent / 1000f else 0.8f
        return fraction * size
    }

    // --------------------------------------------------------- anotaciones

    fun drawInk(doc: PDDocument, pageIndex: Int, points: List<Float>, color: Int, widthPt: Float, alpha: Float) {
        if (points.size < 2 || pageIndex !in 0 until doc.getNumberOfPages()) return
        val page = doc.getPage(pageIndex)
        val map = pageMap(page)
        PDPageContentStream(
            doc, page, PDPageContentStream.AppendMode.APPEND, true, true
        ).use { cs ->
            cs.saveGraphicsState()
            if (alpha < 0.999f) {
                val gs = PDExtendedGraphicsState()
                gs.setStrokingAlphaConstant(alpha)
                gs.setNonStrokingAlphaConstant(alpha)
                cs.setGraphicsStateParameters(gs)
            }
            val r = Color.red(color) / 255f
            val g = Color.green(color) / 255f
            val b = Color.blue(color) / 255f
            cs.setStrokingColor(r, g, b)
            cs.setNonStrokingColor(r, g, b)
            cs.setLineWidth(widthPt.coerceAtLeast(0.5f))
            cs.setLineCapStyle(1)
            cs.setLineJoinStyle(1)
            val first = map.toPdf(points[0], points[1])
            cs.moveTo(first[0], first[1])
            if (points.size == 2) {
                cs.lineTo(first[0] + 0.01f, first[1])
            } else {
                var i = 2
                while (i + 1 < points.size) {
                    val p = map.toPdf(points[i], points[i + 1])
                    cs.lineTo(p[0], p[1])
                    i += 2
                }
            }
            cs.stroke()
            cs.restoreGraphicsState()
        }
    }

    private fun drawTextLines(
        cs: PDPageContentStream,
        map: PageMap,
        font: PDFont,
        size: Float,
        lines: List<String>,
        leftVisual: Float,
        firstBaselineVisual: Float,
        lineHeight: Float,
        color: Int
    ) {
        val angle = Math.toRadians(map.rotation.toDouble())
        val cosA = cos(angle).toFloat()
        val sinA = sin(angle).toFloat()
        cs.setNonStrokingColor(
            Color.red(color) / 255f,
            Color.green(color) / 255f,
            Color.blue(color) / 255f
        )
        cs.beginText()
        cs.setFont(font, size)
        lines.forEachIndexed { index, line ->
            if (line.isEmpty()) return@forEachIndexed
            val p = map.visualPointsToPdf(leftVisual, firstBaselineVisual + index * lineHeight)
            cs.setTextMatrix(Matrix(cosA, sinA, -sinA, cosA, p[0], p[1]))
            cs.showText(line)
        }
        cs.endText()
    }

    fun drawText(doc: PDDocument, pageIndex: Int, text: String, nx: Float, ny: Float, color: Int, sizePt: Float) {
        if (pageIndex !in 0 until doc.getNumberOfPages()) return
        val page = doc.getPage(pageIndex)
        val map = pageMap(page)
        val font = loadFont(doc)
        val clean = sanitizeForFont(font, text).trim()
        if (clean.isBlank()) return
        val size = sizePt.coerceIn(6f, 96f)
        val startX = nx.coerceIn(0.02f, 0.82f)
        val startY = ny.coerceIn(0.02f, 0.94f)
        val maxWidth = ((0.97f - startX) * map.visualW).coerceAtLeast(map.visualW * 0.12f)
        val lines = wrapText(font, clean, size, maxWidth)
        val lineHeight = size * 1.32f
        val totalHeight = lines.size * lineHeight
        val topVisual = (startY * map.visualH).coerceAtMost((map.visualH - totalHeight - 4f).coerceAtLeast(2f))
        val leftVisual = startX * map.visualW
        val ascent = fontAscent(font, size)
        PDPageContentStream(
            doc, page, PDPageContentStream.AppendMode.APPEND, true, true
        ).use { cs ->
            drawTextLines(cs, map, font, size, lines, leftVisual, topVisual + ascent, lineHeight, color)
        }
    }

    fun drawNote(doc: PDDocument, pageIndex: Int, text: String, nx: Float, ny: Float) {
        if (pageIndex !in 0 until doc.getNumberOfPages()) return
        val page = doc.getPage(pageIndex)
        val map = pageMap(page)
        val font = loadFont(doc)
        val clean = sanitizeForFont(font, text).trim()
        if (clean.isBlank()) return
        val fontSize = (min(map.visualW, map.visualH) * 0.021f).coerceIn(8.5f, 18f)
        val pad = fontSize * 0.65f
        val maxTextWidth = (map.visualW * 0.34f).coerceAtLeast(48f)
        val lines = wrapText(font, clean, fontSize, maxTextWidth)
        val lineHeight = fontSize * 1.35f
        val widest = lines.maxOfOrNull { textWidth(font, it, fontSize) } ?: 0f
        val boxW = min(maxTextWidth, max(widest, fontSize * 2f)) + pad * 2f
        val boxH = lines.size * lineHeight + pad * 2f
        val leftV = (nx * map.visualW).coerceIn(0f, (map.visualW - boxW).coerceAtLeast(0f))
        val topV = (ny * map.visualH).coerceIn(0f, (map.visualH - boxH).coerceAtLeast(0f))
        val rect = map.visualRectToPdf(
            leftV / map.visualW,
            topV / map.visualH,
            (leftV + boxW) / map.visualW,
            (topV + boxH) / map.visualH
        )
        PDPageContentStream(
            doc, page, PDPageContentStream.AppendMode.APPEND, true, true
        ).use { cs ->
            cs.saveGraphicsState()
            val gs = PDExtendedGraphicsState()
            gs.setNonStrokingAlphaConstant(0.93f)
            gs.setStrokingAlphaConstant(0.93f)
            cs.setGraphicsStateParameters(gs)
            cs.setNonStrokingColor(0xFE / 255f, 0xF0 / 255f, 0x8A / 255f)
            cs.addRect(rect[0], rect[1], rect[2] - rect[0], rect[3] - rect[1])
            cs.fill()
            cs.restoreGraphicsState()
            cs.saveGraphicsState()
            cs.setStrokingColor(0xCA / 255f, 0x8A / 255f, 0x04 / 255f)
            cs.setLineWidth(1f)
            cs.addRect(rect[0], rect[1], rect[2] - rect[0], rect[3] - rect[1])
            cs.stroke()
            cs.restoreGraphicsState()
            drawTextLines(
                cs, map, font, fontSize, lines,
                leftVisual = leftV + pad,
                firstBaselineVisual = topV + pad + fontAscent(font, fontSize),
                lineHeight = lineHeight,
                color = 0xFF713F12.toInt()
            )
        }
    }

    fun drawSignature(doc: PDDocument, pageIndex: Int, png: ByteArray, left: Float, top: Float, right: Float, bottom: Float) {
        if (pageIndex !in 0 until doc.getNumberOfPages()) return
        val page = doc.getPage(pageIndex)
        val map = pageMap(page)
        val vx0 = left.coerceIn(0f, 1f) * map.visualW
        val vx1 = right.coerceIn(0f, 1f) * map.visualW
        val vy0 = top.coerceIn(0f, 1f) * map.visualH
        val vy1 = bottom.coerceIn(0f, 1f) * map.visualH
        if (vx1 <= vx0 || vy1 <= vy0) return
        val image = PDImageXObject.createFromByteArray(doc, png, "firma.png")
        // El cuadrado unidad de la imagen (origen abajo-izquierda) se mapea a las
        // esquinas visibles inferior-izquierda, inferior-derecha y superior-izquierda.
        val pBL = map.visualPointsToPdf(vx0, vy1)
        val pBR = map.visualPointsToPdf(vx1, vy1)
        val pTL = map.visualPointsToPdf(vx0, vy0)
        val matrix = Matrix(
            pBR[0] - pBL[0], pBR[1] - pBL[1],
            pTL[0] - pBL[0], pTL[1] - pBL[1],
            pBL[0], pBL[1]
        )
        PDPageContentStream(
            doc, page, PDPageContentStream.AppendMode.APPEND, true, true
        ).use { cs ->
            cs.drawImage(image, matrix)
        }
    }

    // --------------------------------------------------------- formularios

    private fun findField(doc: PDDocument, name: String): PDField? {
        val form = doc.getDocumentCatalog()?.getAcroForm() ?: return null
        runCatching { form.getField(name) }.getOrNull()?.let { return it }
        return runCatching {
            form.getFieldTree().toList().firstOrNull {
                runCatching { it.getFullyQualifiedName() }.getOrNull() == name
            }
        }.getOrNull()
    }

    fun setFieldValue(doc: PDDocument, name: String, value: String) {
        val field = findField(doc, name) ?: throw IllegalStateException("Campo no encontrado")
        if (runCatching { field.isReadOnly }.getOrDefault(false)) {
            throw IllegalStateException("El campo es de solo lectura")
        }
        when (field) {
            is PDCheckBox -> if (value == "1") field.check() else field.unCheck()
            is PDTextField -> field.setValue(value)
            is PDRadioButton -> setRadioValue(field, value)
            is PDChoice -> field.setValue(value)
            is PDButton -> if (!field.isPushButton) setRadioValue(field, value) else throw IllegalStateException("Este campo no se puede editar")
            else -> throw IllegalStateException("Este campo no se puede editar")
        }
    }

    private fun setRadioValue(field: PDButton, value: String) {
        val export = runCatching { field.getExportValues() }.getOrNull().orEmpty()
        val on = runCatching { field.getOnValues() }.getOrNull().orEmpty()
        val accepted = if (export.isNotEmpty()) export else on.toList()
        val match = accepted.firstOrNull { it == value }
            ?: export.getOrNull(on.indexOf(value).takeIf { it >= 0 } ?: -1)
            ?: on.firstOrNull { it == value }
            ?: throw IllegalStateException("Opción no válida para este campo")
        field.setValue(match)
    }

    // ------------------------------------------------------------- páginas

    fun rotatePage(doc: PDDocument, pageIndex: Int, delta: Int) {
        if (pageIndex !in 0 until doc.getNumberOfPages()) throw IllegalStateException("Página no válida")
        val page = doc.getPage(pageIndex)
        val current = normalizeRotation(page.getRotation())
        page.setRotation(normalizeRotation(current + delta))
    }

    fun deletePage(doc: PDDocument, pageIndex: Int) {
        if (pageIndex !in 0 until doc.getNumberOfPages()) throw IllegalStateException("Página no válida")
        if (doc.getNumberOfPages() <= 1) throw IllegalStateException("El PDF debe tener al menos una página")
        doc.getPages().remove(pageIndex)
    }

    /**
     * Reordena las páginas en el propio documento (sin reconstruirlo) para
     * conservar formularios, anotaciones y recursos enlazados a cada página.
     */
    fun reorderPages(doc: PDDocument, order: List<Int>) {
        val n = doc.getNumberOfPages()
        if (n <= 0) throw IllegalStateException("El PDF no tiene páginas")
        val seen = BooleanArray(n)
        val refs = ArrayList<PDPage>(n)
        for (index in order) {
            if (index in 0 until n && !seen[index]) {
                seen[index] = true
                refs.add(doc.getPage(index))
            }
        }
        // Si la lista no trae todas las páginas, se conservan al final.
        for (i in 0 until n) {
            if (!seen[i]) refs.add(doc.getPage(i))
        }
        if (refs.size != n) throw IllegalStateException("No se pudieron reordenar las páginas")
        val pages = doc.getPages()
        for (i in n - 1 downTo 0) pages.remove(i)
        for (page in refs) pages.add(page)
    }

    /**
     * Añade las páginas de otros PDF al final del documento abierto.
     * Los documentos de origen deben seguir abiertos hasta que el destino se
     * guarde: PDFBox comparte recursos perezosos y, si se cierran antes, el
     * guardado falla con "COSStream has been closed and cannot be read".
     */
    fun appendDocuments(doc: PDDocument, sources: List<PDDocument>): Int {
        var added = 0
        for (src in sources) {
            for (i in 0 until src.getNumberOfPages()) {
                doc.importPage(src.getPage(i))
                added++
            }
        }
        if (added == 0) throw IllegalStateException("No se encontraron páginas para añadir")
        return added
    }

    fun extractPages(file: File, context: Context, indices: List<Int>, outFile: File) {
        if (indices.isEmpty()) throw IllegalStateException("Selecciona al menos una página")
        outFile.parentFile?.mkdirs()
        val src = load(file, context)
        val out = PDDocument(memorySettings(context))
        var ok = false
        try {
            for (index in indices) {
                if (index !in 0 until src.getNumberOfPages()) continue
                out.importPage(src.getPage(index))
            }
            if (out.getNumberOfPages() == 0) throw IllegalStateException("No hay páginas para extraer")
            out.save(outFile)
            ok = true
        } finally {
            runCatching { out.close() }
            runCatching { src.close() }
            if (!ok) runCatching { outFile.delete() }
        }
    }

    // --------------------------------------------------------------- texto

    fun extractTexts(file: File, context: Context): List<String> {
        val doc = load(file, context)
        try {
            val count = doc.getNumberOfPages()
            val out = ArrayList<String>(count)
            val stripper = PDFTextStripper()
            stripper.setSortByPosition(true)
            for (i in 1..count) {
                stripper.setStartPage(i)
                stripper.setEndPage(i)
                val text = runCatching { stripper.getText(doc) }.getOrDefault("")
                out.add(text)
            }
            return out
        } finally {
            runCatching { doc.close() }
        }
    }
}

internal fun replaceFileAtomic(tmp: File, target: File) {
    if (target.exists()) runCatching { target.delete() }
    if (!tmp.renameTo(target)) {
        tmp.inputStream().use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        runCatching { tmp.delete() }
    }
}

// ------------------------------------------------------------- sesión PDF

/**
 * Sesión de edición de un PDF: mantiene una copia de trabajo propia en la
 * caché, un PdfRenderer para dibujar páginas y un historial corto de deshacer.
 * Todas las ediciones se aplican sobre la copia de trabajo con PdfBox; el
 * archivo original de la nube no se toca hasta que el usuario guarda.
 */
class PdfSession(
    context: Context,
    private val originalFile: File,
    val nodeId: String
) {
    private val appContext = context.applicationContext
    private val sessionId = UUID.randomUUID().toString().take(8)
    val workDir = File(appContext.cacheDir, "pdf/$nodeId/$sessionId").apply { mkdirs() }
    val workFile = File(workDir, "trabajo.pdf")
    private val mutex = Mutex()

    private var renderer: PdfRenderer? = null
    private var pfd: ParcelFileDescriptor? = null

    @Volatile
    var info: PdfDocumentInfo? = null
        private set

    @Volatile
    var version: Int = 0
        private set

    private val undoFiles = ArrayDeque<File>()
    private var undoCounter = 0
    private var undoBytes = 0L

    val canUndo: Boolean get() = synchronized(undoFiles) { undoFiles.isNotEmpty() }

    suspend fun open(password: String? = null): PdfDocumentInfo = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                PdfEngine.init(appContext)
                workDir.mkdirs()
                val oldRoot = File(appContext.cacheDir, "pdf")
                runCatching {
                    oldRoot.listFiles()?.forEach { nodeDir ->
                        nodeDir.listFiles()?.forEach { sessionDir ->
                            if (sessionDir != workDir && System.currentTimeMillis() - sessionDir.lastModified() > 86_400_000L) {
                                sessionDir.deleteRecursively()
                            }
                        }
                        if (nodeDir.listFiles().isNullOrEmpty() && System.currentTimeMillis() - nodeDir.lastModified() > 86_400_000L) {
                            nodeDir.deleteRecursively()
                        }
                    }
                }
                runCatching {
                    File(appContext.cacheDir, "upload-pdf").listFiles()?.forEach { dir ->
                        if (System.currentTimeMillis() - dir.lastModified() > 86_400_000L) dir.deleteRecursively()
                    }
                    File(appContext.cacheDir, "pdf-import").listFiles()?.forEach { file ->
                        if (System.currentTimeMillis() - file.lastModified() > 86_400_000L) file.delete()
                    }
                }
                originalFile.inputStream().use { input ->
                    workFile.outputStream().use { output -> input.copyTo(output) }
                }
                // Si el PDF está cifrado, se descifra la copia de trabajo para
                // poder renderizarla con PdfRenderer y editarla con PdfBox. El
                // original no se modifica.
                val source = PdfEngine.load(workFile, appContext, password)
                var decrypted: File? = null
                var wasEncrypted = false
                try {
                    if (source.isEncrypted) {
                        wasEncrypted = true
                        source.setAllSecurityToBeRemoved(true)
                        val tmp = File(workDir, "decrypted-${UUID.randomUUID()}.pdf")
                        source.save(tmp)
                        decrypted = tmp
                    }
                } finally {
                    runCatching { source.close() }
                }
                if (decrypted != null) replaceFileAtomic(decrypted, workFile)
                val loaded = PdfEngine.readInfo(workFile, appContext).copy(encrypted = wasEncrypted)
                info = loaded
                openRendererLocked()
                version++
                loaded
            } catch (e: Throwable) {
                closeRendererLocked()
                runCatching { workDir.deleteRecursively() }
                throw e
            }
        }
    }

    private fun openRendererLocked() {
        closeRendererLocked()
        val fd = ParcelFileDescriptor.open(workFile, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            renderer = PdfRenderer(fd)
            pfd = fd
        } catch (e: Throwable) {
            runCatching { fd.close() }
            throw e
        }
    }

    private fun closeRendererLocked() {
        runCatching { renderer?.close() }
        renderer = null
        runCatching { pfd?.close() }
        pfd = null
    }

    suspend fun renderPage(index: Int, maxDimPx: Int = 1800): Bitmap? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val r = renderer ?: return@withLock null
            if (index < 0 || index >= r.pageCount) return@withLock null
            val pageInfo = info?.pages?.getOrNull(index)
            val page = runCatching { r.openPage(index) }.getOrNull() ?: return@withLock null
            try {
                val wPt = pageInfo?.widthPt?.takeIf { it > 0f } ?: page.width.toFloat()
                val hPt = pageInfo?.heightPt?.takeIf { it > 0f } ?: page.height.toFloat()
                val maxSide = max(wPt, hPt).coerceAtLeast(1f)
                val target = maxDimPx.coerceIn(96, 2400).toFloat()
                val scalePx = target / maxSide
                val wPx = (wPt * scalePx).roundToInt().coerceIn(48, 4096)
                val hPx = (hPt * scalePx).roundToInt().coerceIn(48, 4096)
                val bitmap = Bitmap.createBitmap(wPx, hPx, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap
            } catch (e: Throwable) {
                Log.w("PdfSession", "No se pudo renderizar la página $index", e)
                null
            } finally {
                runCatching { page.close() }
            }
        }
    }

    /** Miniatura ligera para el organizador de páginas. */
    suspend fun renderThumbnail(index: Int): Bitmap? = renderPage(index, maxDimPx = 360)

    // ------------------------------------------------------------- deshacer

    private fun snapshotForUndoLocked(): File? {
        val size = workFile.length()
        if (size <= 0L || size > 40L * 1024L * 1024L) return null
        while (undoFiles.size >= MAX_UNDO_FILES) {
            val old = undoFiles.removeFirstOrNull() ?: break
            undoBytes -= old.length()
            runCatching { old.delete() }
        }
        while (undoBytes + size > MAX_UNDO_BYTES && undoFiles.isNotEmpty()) {
            val old = undoFiles.removeFirstOrNull() ?: break
            undoBytes -= old.length()
            runCatching { old.delete() }
        }
        val dest = File(workDir, "undo-${undoCounter++}.pdf")
        return runCatching {
            workFile.copyTo(dest, overwrite = true)
            dest
        }.getOrNull()
    }

    private fun commitUndoSnapshotLocked(snapshot: File?) {
        if (snapshot == null || !snapshot.exists()) return
        undoFiles.addLast(snapshot)
        undoBytes += snapshot.length()
        if (undoBytes < 0) undoBytes = 0
    }

    private suspend fun <T> inMutation(reloadInfo: Boolean, block: () -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            closeRendererLocked()
            val snapshot = snapshotForUndoLocked()
            try {
                val result = block()
                commitUndoSnapshotLocked(snapshot)
                if (reloadInfo) info = PdfEngine.readInfo(workFile, appContext)
                openRendererLocked()
                version++
                result
            } catch (e: Throwable) {
                runCatching { snapshot?.delete() }
                runCatching { openRendererLocked() }
                throw e
            }
        }
    }

    private suspend fun <T> editDoc(reloadInfo: Boolean, block: (PDDocument) -> T): T = inMutation(reloadInfo) {
        val doc = PdfEngine.load(workFile, appContext)
        var closed = false
        try {
            val result = block(doc)
            val tmp = File(workDir, "tmp-${UUID.randomUUID()}.pdf")
            doc.save(tmp)
            runCatching { doc.close() }
            closed = true
            replaceFileAtomic(tmp, workFile)
            result
        } finally {
            if (!closed) runCatching { doc.close() }
        }
    }

    suspend fun undo(): PdfDocumentInfo? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val snapshot = undoFiles.removeLastOrNull() ?: return@withLock null
            undoBytes -= snapshot.length()
            if (undoBytes < 0) undoBytes = 0
            closeRendererLocked()
            try {
                replaceFileAtomic(snapshot, workFile)
                val loaded = PdfEngine.readInfo(workFile, appContext)
                info = loaded
                openRendererLocked()
                version++
                loaded
            } catch (e: Throwable) {
                runCatching { openRendererLocked() }
                throw e
            }
        }
    }

    // ------------------------------------------------------------ ediciones

    suspend fun addInk(pageIndex: Int, points: List<Float>, color: Int, widthPt: Float, alpha: Float) {
        editDoc(reloadInfo = false) { doc ->
            PdfEngine.drawInk(doc, pageIndex, points, color, widthPt, alpha)
        }
    }

    suspend fun addText(pageIndex: Int, text: String, nx: Float, ny: Float, color: Int, sizePt: Float) {
        editDoc(reloadInfo = false) { doc ->
            PdfEngine.drawText(doc, pageIndex, text, nx, ny, color, sizePt)
        }
    }

    suspend fun addNote(pageIndex: Int, text: String, nx: Float, ny: Float) {
        editDoc(reloadInfo = false) { doc ->
            PdfEngine.drawNote(doc, pageIndex, text, nx, ny)
        }
    }

    suspend fun addSignature(pageIndex: Int, png: ByteArray, left: Float, top: Float, right: Float, bottom: Float) {
        editDoc(reloadInfo = false) { doc ->
            PdfEngine.drawSignature(doc, pageIndex, png, left, top, right, bottom)
        }
    }

    private suspend fun editInfo(block: (PDDocument) -> Unit): PdfDocumentInfo {
        editDoc(reloadInfo = true, block = block)
        return info ?: PdfEngine.readInfo(workFile, appContext)
    }

    suspend fun setFieldValue(name: String, value: String): PdfDocumentInfo =
        editInfo { doc -> PdfEngine.setFieldValue(doc, name, value) }

    suspend fun rotatePage(pageIndex: Int, delta: Int): PdfDocumentInfo =
        editInfo { doc -> PdfEngine.rotatePage(doc, pageIndex, delta) }

    suspend fun deletePage(pageIndex: Int): PdfDocumentInfo =
        editInfo { doc -> PdfEngine.deletePage(doc, pageIndex) }

    suspend fun reorderPages(order: List<Int>): PdfDocumentInfo =
        editInfo { doc -> PdfEngine.reorderPages(doc, order) }

    suspend fun appendPdfs(files: List<File>): Pair<PdfDocumentInfo, Int> {
        val added = inMutation(reloadInfo = true) {
            val doc = PdfEngine.load(workFile, appContext)
            val sources = ArrayList<PDDocument>()
            var docClosed = false
            try {
                for (file in files) {
                    if (file.exists()) sources.add(PdfEngine.load(file, appContext))
                }
                val count = PdfEngine.appendDocuments(doc, sources)
                val tmp = File(workDir, "tmp-${UUID.randomUUID()}.pdf")
                doc.save(tmp)
                runCatching { doc.close() }
                docClosed = true
                sources.forEach { runCatching { it.close() } }
                replaceFileAtomic(tmp, workFile)
                count
            } finally {
                if (!docClosed) runCatching { doc.close() }
                sources.forEach { runCatching { it.close() } }
            }
        }
        return (info ?: PdfEngine.readInfo(workFile, appContext)) to added
    }

    suspend fun extractPages(indices: List<Int>, outFile: File): File = withContext(Dispatchers.IO) {
        mutex.withLock {
            PdfEngine.extractPages(workFile, appContext, indices, outFile)
            outFile
        }
    }

    suspend fun extractTexts(): List<String> = withContext(Dispatchers.IO) {
        mutex.withLock {
            PdfEngine.extractTexts(workFile, appContext)
        }
    }

    suspend fun exportCopy(name: String, password: String? = null): File = withContext(Dispatchers.IO) {
        mutex.withLock {
            val dir = File(appContext.cacheDir, "upload-pdf/${UUID.randomUUID()}").apply { mkdirs() }
            val safeName = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "documento.pdf" }
            val dest = File(dir, safeName)
            if (password.isNullOrEmpty()) {
                workFile.copyTo(dest, overwrite = true)
            } else {
                val doc = PdfEngine.load(workFile, appContext)
                try {
                    PdfEngine.applyPassword(doc, password)
                    doc.save(dest)
                } catch (e: Throwable) {
                    runCatching { dest.delete() }
                    throw e
                } finally {
                    runCatching { doc.close() }
                }
            }
            dest
        }
    }

    fun close() {
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                mutex.withLock { closeRendererLocked() }
            }
            runCatching { workDir.deleteRecursively() }
            runCatching {
                val parent = workDir.parentFile
                if (parent != null && parent.listFiles().isNullOrEmpty()) parent.delete()
            }
        }
    }

    companion object {
        private const val MAX_UNDO_FILES = 3
        private const val MAX_UNDO_BYTES = 60L * 1024L * 1024L
    }
}
