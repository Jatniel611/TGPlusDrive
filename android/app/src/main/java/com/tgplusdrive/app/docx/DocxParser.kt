package com.tgplusdrive.app.docx

import android.graphics.BitmapFactory
import android.util.Log
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.ByteArrayInputStream
import java.io.File
import java.io.StringReader
import java.text.Normalizer
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Parser nativo de .docx (solo lectura) para Android.
 *
 * Lee el ZIP con `java.util.zip` y el XML con el parser del sistema (sin
 * dependencias externas ni WebView). Soporta estilos/páginas de título,
 * listas (numeradas y viñetas), negrita/cursiva/subrayado/tachado, alineación,
 * citas, código, enlaces, tablas (incluidas celdas combinadas y encabezados),
 * imágenes incrustadas, saltos de página y saltos de línea.
 */
enum class DocxAlign { Left, Center, Right, Justify }

data class DocxRun(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val code: Boolean = false,
    val link: String? = null,
    val sizeSp: Float? = null
)

sealed class DocxBlock {
    data class Heading(val level: Int, val runs: List<DocxRun>) : DocxBlock()
    data class Paragraph(
        val runs: List<DocxRun>,
        val align: DocxAlign = DocxAlign.Left,
        val listLevel: Int? = null,
        val listOrdered: Boolean = false,
        val listMarker: String? = null,
        val quote: Boolean = false,
        val code: Boolean = false
    ) : DocxBlock()

    data class ImageBlock(val image: DocxImage) : DocxBlock()
    data class Table(val rows: List<List<DocxTableCell>>) : DocxBlock()
    data object PageBreak : DocxBlock()
}

data class DocxImage(val bytes: ByteArray, val width: Int, val height: Int) {
    override fun equals(other: Any?): Boolean =
        other is DocxImage && width == other.width && height == other.height && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int =
        ((bytes.contentHashCode() * 31 + width) * 31 + height)
}

data class DocxTableCell(
    val blocks: List<DocxBlock>,
    val colSpan: Int = 1,
    val header: Boolean = false
)

data class DocxDocument(val title: String?, val blocks: List<DocxBlock>)

/** Texto plano por bloque (para la búsqueda del visor). */
fun DocxBlock.plainText(): String = when (this) {
    is DocxBlock.Heading -> runs.joinToString("") { it.text }
    is DocxBlock.Paragraph -> runs.joinToString("") { it.text }
    is DocxBlock.Table -> rows.joinToString("\n") { row ->
        row.joinToString("  ") { cell ->
            cell.blocks.joinToString(" ") { it.plainText() }
        }
    }
    is DocxBlock.ImageBlock -> "[Imagen]"
    DocxBlock.PageBreak -> ""
}

object DocxParser {
    private const val MAX_BLOCKS = 6000
    private const val MAX_IMAGE_COUNT = 60
    private const val MAX_IMAGE_BYTES = 32L * 1024 * 1024
    private const val MAX_SINGLE_IMAGE = 12 * 1024 * 1024

    fun parse(file: File): DocxDocument {
        ZipFile(file).use { zip ->
            val entries = HashMap<String, ZipEntry>()
            val all = zip.entries()
            while (all.hasMoreElements()) {
                val entry = all.nextElement()
                if (!entry.isDirectory) entries[entry.name.replace('\\', '/')] = entry
            }
            return Parser(zip, entries).parse()
        }
    }

    fun normalizeForSearch(text: String): String {
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
        val out = StringBuilder(decomposed.length)
        for (ch in decomposed) {
            if (Character.getType(ch) == Character.NON_SPACING_MARK.toInt()) continue
            out.append(ch.lowercaseChar())
        }
        return out.toString()
    }

    private data class Rel(val target: String, val external: Boolean)

    private data class StyleDef(
        val id: String,
        val name: String,
        val basedOn: String?,
        val outlineLvl: Int?,
        val bold: Boolean?,
        val italic: Boolean?,
        val underline: Boolean?,
        val strike: Boolean?,
        val sizeHalfPt: Int?,
        val numId: String?,
        val numIlvl: Int?
    )

    private data class ResolvedStyle(
        val name: String = "",
        val outlineLvl: Int? = null,
        val bold: Boolean? = null,
        val italic: Boolean? = null,
        val underline: Boolean? = null,
        val strike: Boolean? = null,
        val sizeHalfPt: Int? = null,
        val numId: String? = null,
        val numIlvl: Int? = null
    )

    private data class RunFmt(
        val bold: Boolean = false,
        val italic: Boolean = false,
        val underline: Boolean = false,
        val strike: Boolean = false,
        val sizeHalfPt: Int? = null,
        val code: Boolean = false
    )

    private data class NumLevel(val fmt: String, val start: Int, val text: String)

    private data class RPr(
        val bold: Boolean?,
        val italic: Boolean?,
        val underline: Boolean?,
        val strike: Boolean?,
        val sizeHalfPt: Int?
    )

    private class Parser(private val zip: ZipFile, private val entries: Map<String, ZipEntry>) {
        private val styles = HashMap<String, StyleDef>()
        private val rels = HashMap<String, Rel>()
        private val numToAbstract = HashMap<String, String>()
        private val abstractLevels = HashMap<String, Map<Int, NumLevel>>()
        private val counters = HashMap<String, Int>()
        private var imageCount = 0
        private var imageBytes = 0L

        fun parse(): DocxDocument {
            loadStyles()
            loadRels()
            loadNumbering()
            val bytes = readEntry("word/document.xml")
                ?: throw IllegalStateException("El archivo no parece un documento de Word (.docx) válido.")
            val document = parseXml(bytes)
                ?: throw IllegalStateException("No se pudo leer el contenido del documento.")
            val body = document.documentElement?.child("body")
                ?: throw IllegalStateException("El documento de Word está vacío.")
            val blocks = ArrayList<DocxBlock>()
            collectBlocks(body, blocks, 0)
            val trimmed = trimBlocks(blocks)
            return DocxDocument(title = firstTitle(trimmed), blocks = trimmed)
        }

        private fun firstTitle(blocks: List<DocxBlock>): String? {
            val heading = blocks.firstOrNull { it is DocxBlock.Heading } as? DocxBlock.Heading
            if (heading != null) {
                val text = heading.runs.joinToString("") { it.text }.trim()
                if (text.isNotEmpty()) return text
            }
            return null
        }

        private fun trimBlocks(input: List<DocxBlock>): List<DocxBlock> {
            val out = ArrayList<DocxBlock>()
            for (block in input) {
                if (block is DocxBlock.PageBreak && out.lastOrNull() is DocxBlock.PageBreak) continue
                out.add(block)
                if (out.size >= MAX_BLOCKS) break
            }
            while (out.isNotEmpty() && out.first() is DocxBlock.PageBreak) out.removeAt(0)
            while (out.isNotEmpty() && out.last() is DocxBlock.PageBreak) out.removeAt(out.size - 1)
            return out
        }

        // ------------------------------------------------------------ recursos

        private fun readEntry(name: String): ByteArray? {
            val entry = entries[name] ?: return null
            return runCatching { zip.getInputStream(entry).use { it.readBytes() } }.getOrNull()
        }

        private fun parseXml(bytes: ByteArray): Document? {
            return runCatching {
                val factory = DocumentBuilderFactory.newInstance()
                factory.isNamespaceAware = true
                runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
                runCatching { factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
                runCatching { factory.isXIncludeAware = false }
                runCatching { factory.isExpandEntityReferences = false }
                val builder = factory.newDocumentBuilder()
                runCatching { builder.setEntityResolver { _, _ -> InputSource(StringReader("")) } }
                builder.parse(ByteArrayInputStream(bytes))
            }.onFailure { Log.w("DocxParser", "XML no válido", it) }.getOrNull()
        }

        private fun loadRels() {
            val bytes = readEntry("word/_rels/document.xml.rels") ?: return
            val doc = parseXml(bytes) ?: return
            val root = doc.documentElement ?: return
            for (rel in root.elementChildren()) {
                if (rel.localName != "Relationship") continue
                val id = rel.attr("Id") ?: continue
                val target = rel.attr("Target") ?: continue
                val external = rel.attr("TargetMode").equals("External", ignoreCase = true)
                rels[id] = Rel(target, external)
            }
        }

        private fun loadStyles() {
            val bytes = readEntry("word/styles.xml") ?: return
            val doc = parseXml(bytes) ?: return
            val root = doc.documentElement ?: return
            for (style in root.elementChildren()) {
                if (style.localName != "style") continue
                val id = style.attr("styleId") ?: continue
                val name = style.child("name")?.attr("val")?.trim().orEmpty()
                val basedOn = style.child("basedOn")?.attr("val")
                val pPr = style.child("pPr")
                val rPr = style.child("rPr")
                val pPrRPr = pPr?.child("rPr")
                val r1 = parseRPr(rPr)
                val r2 = parseRPr(pPrRPr)
                val numPr = pPr?.child("numPr")
                styles[id] = StyleDef(
                    id = id,
                    name = name,
                    basedOn = basedOn,
                    outlineLvl = pPr?.child("outlineLvl")?.attr("val")?.toIntOrNull(),
                    bold = r2.bold ?: r1.bold,
                    italic = r2.italic ?: r1.italic,
                    underline = r2.underline ?: r1.underline,
                    strike = r2.strike ?: r1.strike,
                    sizeHalfPt = r2.sizeHalfPt ?: r1.sizeHalfPt,
                    numId = numPr?.child("numId")?.attr("val"),
                    numIlvl = numPr?.child("ilvl")?.attr("val")?.toIntOrNull()
                )
            }
        }

        private fun loadNumbering() {
            val bytes = readEntry("word/numbering.xml") ?: return
            val doc = parseXml(bytes) ?: return
            val root = doc.documentElement ?: return
            for (child in root.elementChildren()) {
                when (child.localName) {
                    "abstractNum" -> {
                        val id = child.attr("abstractNumId") ?: continue
                        val levels = HashMap<Int, NumLevel>()
                        for (lvl in child.childrenNamed("lvl")) {
                            val ilvl = lvl.attr("ilvl")?.toIntOrNull() ?: continue
                            val start = lvl.child("start")?.attr("val")?.toIntOrNull() ?: 1
                            val fmt = lvl.child("numFmt")?.attr("val")?.lowercase(Locale.ROOT) ?: "decimal"
                            val text = lvl.child("lvlText")?.attr("val").orEmpty()
                            levels[ilvl] = NumLevel(fmt, start, text)
                        }
                        abstractLevels[id] = levels
                    }
                    "num" -> {
                        val numId = child.attr("numId") ?: continue
                        val abstractId = child.child("abstractNumId")?.attr("val") ?: continue
                        numToAbstract[numId] = abstractId
                    }
                }
            }
        }

        private fun resolvedStyle(id: String?): ResolvedStyle {
            if (id == null) return ResolvedStyle()
            val chain = ArrayList<StyleDef>()
            val seen = HashSet<String>()
            var current: String? = id
            while (current != null && seen.add(current)) {
                val def = styles[current] ?: break
                chain.add(def)
                current = def.basedOn
            }
            if (chain.isEmpty()) return ResolvedStyle()
            var bold: Boolean? = null
            var italic: Boolean? = null
            var underline: Boolean? = null
            var strike: Boolean? = null
            var size: Int? = null
            var outline: Int? = null
            var numId: String? = null
            var numIlvl: Int? = null
            for (def in chain.asReversed()) {
                def.bold?.let { bold = it }
                def.italic?.let { italic = it }
                def.underline?.let { underline = it }
                def.strike?.let { strike = it }
                def.sizeHalfPt?.let { size = it }
                def.outlineLvl?.let { outline = it }
                def.numId?.let { numId = it }
                def.numIlvl?.let { numIlvl = it }
            }
            return ResolvedStyle(
                name = chain.first().name,
                outlineLvl = outline,
                bold = bold,
                italic = italic,
                underline = underline,
                strike = strike,
                sizeHalfPt = size,
                numId = numId,
                numIlvl = numIlvl
            )
        }

        // ------------------------------------------------------------ bloques

        private fun collectBlocks(container: Element, out: MutableList<DocxBlock>, depth: Int) {
            if (depth > 12) return
            for (child in container.elementChildren()) {
                when (child.localName ?: child.nodeName.substringAfter(':')) {
                    "p" -> processParagraph(child, out)
                    "tbl" -> out.add(parseTable(child, depth))
                    "sdt" -> child.child("sdtContent")?.let { collectBlocks(it, out, depth + 1) }
                    "sdtContent", "ins", "customXml", "moveTo" -> collectBlocks(child, out, depth + 1)
                    "AlternateContent" -> pickAlternateBlock(child, out, depth)
                    else -> {}
                }
            }
        }

        private fun pickAlternateBlock(el: Element, out: MutableList<DocxBlock>, depth: Int) {
            val before = out.size
            for (branch in el.elementChildren()) {
                collectBlocks(branch, out, depth + 1)
                if (out.size > before) return
            }
        }

        private fun processParagraph(p: Element, out: MutableList<DocxBlock>) {
            val pPr = p.child("pPr")
            val style = resolvedStyle(pPr?.child("pStyle")?.attr("val"))
            val heading = headingLevel(style.name, pPr?.child("outlineLvl")?.attr("val")?.toIntOrNull() ?: style.outlineLvl)
            val align = when (pPr?.child("jc")?.attr("val")?.lowercase(Locale.ROOT)) {
                "center" -> DocxAlign.Center
                "right", "end" -> DocxAlign.Right
                "both", "distribute" -> DocxAlign.Justify
                else -> DocxAlign.Left
            }
            val styleName = DocxParser.normalizeForSearch(style.name)
            val quote = styleName.contains("quote") || styleName.contains("cita")
            val isCode = styleName.contains("code") || styleName.contains("codigo") || styleName == "pre" || styleName.contains("source")
            val numPr = pPr?.child("numPr")
            val numId = numPr?.child("numId")?.attr("val") ?: style.numId
            val ilvl = (numPr?.child("ilvl")?.attr("val")?.toIntOrNull() ?: style.numIlvl ?: 0).coerceIn(0, 8)
            val listInfo = if (numId != null && numId != "0") buildListMarker(numId, ilvl) else null

            val base = RunFmt(
                bold = style.bold ?: (heading != null),
                italic = style.italic ?: false,
                underline = style.underline ?: false,
                strike = style.strike ?: false,
                sizeHalfPt = style.sizeHalfPt,
                code = isCode
            )

            val runs = ArrayList<DocxRun>()
            var markerUsed = false

            fun flush() {
                if (runs.isEmpty()) return
                val filtered = runs.filter { it.text.isNotEmpty() }
                runs.clear()
                if (filtered.isEmpty() || filtered.all { it.text.isBlank() }) return
                if (heading != null) {
                    val normalized = filtered.map { it.copy(bold = true, sizeSp = null) }
                    out.add(DocxBlock.Heading(heading.coerceIn(1, 6), normalized))
                } else {
                    val useMarker = if (!markerUsed) listInfo else null
                    if (useMarker != null) markerUsed = true
                    out.add(
                        DocxBlock.Paragraph(
                            runs = filtered,
                            align = align,
                            listLevel = useMarker?.second ?: listInfo?.second,
                            listOrdered = useMarker?.third ?: false,
                            listMarker = useMarker?.first,
                            quote = quote,
                            code = isCode
                        )
                    )
                }
            }

            for (child in p.elementChildren()) {
                when (child.localName ?: child.nodeName.substringAfter(':')) {
                    "pPr", "bookmarkStart", "bookmarkEnd", "proofErr" -> {}
                    else -> collectInline(
                        child,
                        base,
                        null,
                        runs,
                        onImage = { image ->
                            flush()
                            out.add(DocxBlock.ImageBlock(image))
                        },
                        onBreak = {
                            flush()
                            out.add(DocxBlock.PageBreak)
                        }
                    )
                }
            }
            flush()
        }

        private fun collectInline(
            el: Element,
            base: RunFmt,
            link: String?,
            runs: MutableList<DocxRun>,
            onImage: (DocxImage) -> Unit,
            onBreak: () -> Unit
        ) {
            when (val name = el.localName ?: el.nodeName.substringAfter(':')) {
                "r" -> collectRun(el, base, link, runs, onImage, onBreak)
                "hyperlink" -> {
                    val rid = el.attr("id")
                    val href = rid?.let { rels[it]?.takeIf { r -> r.external || r.target.startsWith("http", true) }?.target }
                        ?: el.attr("anchor")?.let { "#$it" }
                    for (c in el.elementChildren()) collectInline(c, base, href, runs, onImage, onBreak)
                }
                "fldSimple", "ins", "smartTag", "customXml", "moveTo", "sdtContent" -> {
                    for (c in el.elementChildren()) collectInline(c, base, link, runs, onImage, onBreak)
                }
                "sdt" -> el.child("sdtContent")?.let { content ->
                    for (c in content.elementChildren()) collectInline(c, base, link, runs, onImage, onBreak)
                }
                "del", "moveFrom", "instrText", "delText", "rPr" -> {}
                else -> {
                    for (c in el.elementChildren()) collectInline(c, base, link, runs, onImage, onBreak)
                }
            }
        }

        private fun collectRun(
            r: Element,
            base: RunFmt,
            link: String?,
            runs: MutableList<DocxRun>,
            onImage: (DocxImage) -> Unit,
            onBreak: () -> Unit
        ) {
            val fmt = mergeRunFmt(base, r.child("rPr"))
            fun addText(text: String) {
                if (text.isEmpty()) return
                runs.add(
                    DocxRun(
                        text = text,
                        bold = fmt.bold,
                        italic = fmt.italic,
                        underline = fmt.underline,
                        strike = fmt.strike,
                        code = fmt.code,
                        link = link,
                        sizeSp = fmt.sizeHalfPt?.let { half -> ((half / 2f) * 1.333f).coerceIn(8f, 34f) }
                    )
                )
            }
            for (child in r.elementChildren()) {
                when (child.localName ?: child.nodeName.substringAfter(':')) {
                    "t" -> addText(child.textContent.orEmpty())
                    "tab" -> addText("\t")
                    "br" -> {
                        val type = child.attr("type")?.lowercase(Locale.ROOT)
                        if (type == "page") onBreak() else addText("\n")
                    }
                    "cr" -> addText("\n")
                    "noBreakHyphen" -> addText("\u2011")
                    "sym" -> {
                        val code = child.attr("char")?.toIntOrNull(16)
                        if (code != null && code in 0x20..0xFFFF) addText(code.toChar().toString())
                    }
                    "drawing", "pict", "object", "AlternateContent" -> {
                        val images = ArrayList<DocxImage>()
                        extractImages(child, images)
                        for (image in images) onImage(image)
                    }
                    "rPr", "instrText", "delText" -> {}
                    else -> {}
                }
            }
        }

        private fun mergeRunFmt(base: RunFmt, rPr: Element?): RunFmt {
            if (rPr == null) return base
            val cs = resolvedStyle(rPr.child("rStyle")?.attr("val"))
            val p = parseRPr(rPr)
            return base.copy(
                bold = p.bold ?: cs.bold ?: base.bold,
                italic = p.italic ?: cs.italic ?: base.italic,
                underline = p.underline ?: cs.underline ?: base.underline,
                strike = p.strike ?: cs.strike ?: base.strike,
                sizeHalfPt = p.sizeHalfPt ?: cs.sizeHalfPt ?: base.sizeHalfPt
            )
        }

        private fun parseRPr(rPr: Element?): RPr {
            if (rPr == null) return RPr(null, null, null, null, null)
            val bold = rPr.child("b")?.let { it.onOff() }
            val italic = rPr.child("i")?.let { it.onOff() }
            val underline = rPr.child("u")?.let { el ->
                val v = el.attr("val")?.lowercase(Locale.ROOT)
                v != "none"
            }
            val strike = rPr.child("strike")?.let { it.onOff() } ?: rPr.child("dstrike")?.let { it.onOff() }
            val size = rPr.child("sz")?.attr("val")?.toIntOrNull()
            return RPr(bold, italic, underline, strike, size)
        }

        private fun extractImages(el: Element, out: MutableList<DocxImage>) {
            when (val name = el.localName ?: el.nodeName.substringAfter(':')) {
                "drawing" -> parseDrawing(el)?.let { out.add(it) }
                "pict" -> parseVmlImage(el)?.let { out.add(it) }
                "AlternateContent" -> {
                    for (branch in el.elementChildren()) {
                        val before = out.size
                        for (c in branch.elementChildren()) extractImages(c, out)
                        if (out.size > before) return
                    }
                }
                "object", "Choice", "Fallback", "Group", "Shape", "textbox", "txbxContent" -> {
                    for (c in el.elementChildren()) extractImages(c, out)
                }
                else -> {}
            }
        }

        private fun parseDrawing(drawing: Element): DocxImage? {
            val blip = findFirst(drawing, "blip") ?: return null
            val rid = blip.attr("embed") ?: blip.attr("link") ?: return null
            return imageFromRel(rid)
        }

        private fun parseVmlImage(pict: Element): DocxImage? {
            val data = findFirst(pict, "imagedata") ?: return null
            val rid = data.attr("id") ?: data.attr("embed") ?: return null
            return imageFromRel(rid)
        }

        private fun imageFromRel(rid: String): DocxImage? {
            val rel = rels[rid] ?: return null
            if (rel.external) return null
            val path = resolvePart(rel.target)
            val bytes = readEntry(path) ?: readEntry(rel.target.replace("../", "")) ?: return null
            if (bytes.isEmpty() || bytes.size > MAX_SINGLE_IMAGE) return null
            val ext = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
            if (ext in setOf("emf", "wmf", "svg", "tif", "tiff")) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            if (imageCount >= MAX_IMAGE_COUNT || imageBytes + bytes.size > MAX_IMAGE_BYTES) return null
            imageCount += 1
            imageBytes += bytes.size
            return DocxImage(bytes, bounds.outWidth, bounds.outHeight)
        }

        private fun resolvePathSegment(target: String): String {
            var t = target.replace('\\', '/')
            if (t.startsWith("/")) t = t.removePrefix("/")
            else if (!t.startsWith("word/")) t = "word/$t"
            val parts = ArrayList<String>()
            for (segment in t.split('/')) {
                when (segment) {
                    "", "." -> {}
                    ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                    else -> parts.add(segment)
                }
            }
            return parts.joinToString("/")
        }

        private fun resolvePart(target: String): String = resolvePathSegment(target)

        private fun parseTable(tbl: Element, depth: Int): DocxBlock.Table {
            val rows = ArrayList<List<DocxTableCell>>()
            for (tr in tbl.childrenNamed("tr")) {
                val header = tr.child("trPr")?.child("tblHeader")?.onOff() ?: false
                val cells = ArrayList<DocxTableCell>()
                for (tc in tr.childrenNamed("tc")) {
                    val tcPr = tc.child("tcPr")
                    val span = tcPr?.child("gridSpan")?.attr("val")?.toIntOrNull()?.coerceIn(1, 20) ?: 1
                    val vMerge = tcPr?.child("vMerge")
                    val blocks = ArrayList<DocxBlock>()
                    if (vMerge == null || vMerge.attr("val")?.lowercase(Locale.ROOT) == "restart") {
                        collectBlocks(tc, blocks, depth + 1)
                    }
                    cells.add(DocxTableCell(blocks, span, header))
                }
                if (cells.isNotEmpty()) rows.add(cells)
            }
            return DocxBlock.Table(rows)
        }

        // ------------------------------------------------------------ listas

        private fun buildListMarker(numId: String, ilvl: Int): Triple<String, Int, Boolean> {
            val abstractId = numToAbstract[numId]
            val levels = abstractId?.let { abstractLevels[it] }
            val level = levels?.get(ilvl)
            val fmt = level?.fmt?.lowercase(Locale.ROOT) ?: "bullet"
            val ordered = fmt != "bullet" && fmt != "none"
            if (!ordered) {
                val bullet = when (ilvl) {
                    0 -> "•"
                    1 -> "◦"
                    else -> "▪"
                }
                return Triple(bullet, ilvl, false)
            }
            val key = "$numId:$ilvl"
            val start = level?.start ?: 1
            val count = (counters[key] ?: (start - 1)) + 1
            counters[key] = count
            // Reiniciar niveles más profundos al avanzar en este nivel.
            for (deeper in (ilvl + 1)..8) counters.remove("$numId:$deeper")
            val template = level?.text?.trim().orEmpty()
            val marker = if (template.isEmpty()) {
                "${formatListNumber(count, fmt)}."
            } else {
                var result = template
                for (slot in 1..9) {
                    val lvl = slot - 1
                    val token = "%$slot"
                    if (result.contains(token)) {
                        val lvlFmt = levels?.get(lvl)?.fmt ?: fmt
                        val value = when {
                            lvl == ilvl -> count
                            lvl < ilvl -> counters["$numId:$lvl"] ?: (levels?.get(lvl)?.start ?: 1)
                            else -> 1
                        }
                        result = result.replace(token, formatListNumber(value, lvlFmt))
                    }
                }
                result.ifBlank { "${formatListNumber(count, fmt)}." }
            }
            return Triple(marker, ilvl, true)
        }

        private fun formatListNumber(value: Int, fmt: String): String {
            return when (fmt.lowercase(Locale.ROOT)) {
                "decimalzero" -> value.toString().padStart(2, '0')
                "lowerletter" -> letterNumber(value, upper = false)
                "upperletter" -> letterNumber(value, upper = true)
                "lowerroman" -> romanNumber(value).lowercase(Locale.ROOT)
                "upperroman" -> romanNumber(value)
                "decimal" -> value.toString()
                "none" -> ""
                else -> value.toString()
            }
        }

        private fun letterNumber(value: Int, upper: Boolean): String {
            if (value <= 0) return if (upper) "A" else "a"
            var n = value
            val sb = StringBuilder()
            while (n > 0) {
                val rem = (n - 1) % 26
                sb.insert(0, ((if (upper) 'A' else 'a') + rem))
                n = (n - 1) / 26
            }
            return sb.toString()
        }

        private fun romanNumber(value: Int): String {
            if (value <= 0 || value > 3999) return value.toString()
            val values = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
            val symbols = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
            var n = value
            val sb = StringBuilder()
            for (i in values.indices) {
                while (n >= values[i]) {
                    sb.append(symbols[i])
                    n -= values[i]
                }
            }
            return sb.toString()
        }

        private fun headingLevel(name: String, outlineLvl: Int?): Int? {
            val normalized = DocxParser.normalizeForSearch(name).trim()
            Regex("^(?:heading|titulo)\\s*([1-6])\\b").find(normalized)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
                return it
            }
            if (normalized == "title" || normalized == "titulo") return 1
            if (normalized == "subtitle" || normalized == "subtitulo") return 2
            if (normalized.contains("heading") || normalized.contains("titulo")) {
                Regex("([1-6])").find(normalized)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
            }
            outlineLvl?.let { if (it in 0..5) return it + 1 }
            return null
        }
    }
}

// ---------------------------------------------------------------- DOM helpers

private fun Element.elementChildren(): List<Element> {
    val list = ArrayList<Element>()
    var child = firstChild
    while (child != null) {
        if (child.nodeType == Node.ELEMENT_NODE) list.add(child as Element)
        child = child.nextSibling
    }
    return list
}

private fun Element.localNameSafe(): String = localName ?: nodeName.substringAfter(':')

private fun Element.child(local: String): Element? {
    var child = firstChild
    while (child != null) {
        if (child.nodeType == Node.ELEMENT_NODE) {
            val el = child as Element
            if (el.localNameSafe() == local) return el
        }
        child = child.nextSibling
    }
    return null
}

private fun Element.childrenNamed(local: String): List<Element> =
    elementChildren().filter { it.localNameSafe() == local }

private fun Element.attr(local: String): String? {
    val attrs = attributes ?: return null
    for (i in 0 until attrs.length) {
        val a = attrs.item(i)
        val name = a.localName ?: a.nodeName.substringAfter(':')
        if (name == local) return a.nodeValue
    }
    return null
}

private fun Element.onOff(): Boolean {
    val v = attr("val")?.lowercase(Locale.ROOT)
    return v == null || (v != "0" && v != "false" && v != "off" && v != "none")
}

private fun findFirst(el: Element, local: String): Element? {
    if (el.localNameSafe() == local) return el
    for (child in el.elementChildren()) {
        val found = findFirst(child, local)
        if (found != null) return found
    }
    return null
}
