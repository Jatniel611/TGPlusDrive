package com.tgplusdrive.app.ui.docx

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tgplusdrive.app.data.DriveNode
import com.tgplusdrive.app.docx.DocxAlign
import com.tgplusdrive.app.docx.DocxBlock
import com.tgplusdrive.app.docx.DocxDocument
import com.tgplusdrive.app.docx.DocxImage
import com.tgplusdrive.app.docx.DocxParser
import com.tgplusdrive.app.docx.DocxRun
import com.tgplusdrive.app.docx.DocxTableCell
import com.tgplusdrive.app.docx.plainText
import com.tgplusdrive.app.ui.icons.LucideChevronLeft
import com.tgplusdrive.app.ui.icons.LucideChevronRight
import com.tgplusdrive.app.ui.icons.LucideFileText
import com.tgplusdrive.app.ui.icons.LucideSearch
import com.tgplusdrive.app.ui.icons.LucideX
import com.tgplusdrive.app.ui.pdf.PdfUiColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.Normalizer
import java.util.Locale

/**
 * Visor nativo de .docx (solo lectura) con la misma paleta oscura del visor
 * de PDF. El contenido se muestra como una hoja clara desplazable con títulos,
 * párrafos, listas, tablas, imágenes y búsqueda con resaltado y salto.
 */
@Composable
fun DocxViewer(
    node: DriveNode,
    file: File,
    onClose: () -> Unit,
    onOpenExternal: () -> Unit
) {
    var doc by remember(file.absolutePath) { mutableStateOf<DocxDocument?>(null) }
    var loading by remember(file.absolutePath) { mutableStateOf(true) }
    var loadError by remember(file.absolutePath) { mutableStateOf<String?>(null) }
    var searchOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(file.absolutePath, file.lastModified()) {
        loading = true
        loadError = null
        doc = null
        val result = withContext(Dispatchers.IO) { runCatching { DocxParser.parse(file) } }
        result.onSuccess {
            doc = it
            loading = false
        }.onFailure {
            loadError = it.message ?: "No se pudo leer el documento."
            loading = false
        }
    }

    val blockTexts = remember(doc) { doc?.blocks?.map { it.plainText() }.orEmpty() }
    val searchIndex = remember(blockTexts) { buildSearchIndex(blockTexts) }
    val matches = remember(query, searchIndex) {
        val q = DocxParser.normalizeForSearch(query.trim())
        if (q.isEmpty()) emptyList() else findMatches(q, searchIndex)
    }
    var matchIndex by remember(query) { mutableIntStateOf(0) }
    val rangesByBlock = remember(matches) {
        matches.groupBy({ it.blockIndex }, { it.start until it.end })
    }
    val activeMatch = matches.getOrNull(matchIndex.coerceIn(0, (matches.size - 1).coerceAtLeast(0)))

    fun jumpTo(index: Int) {
        if (matches.isEmpty()) return
        val i = ((index % matches.size) + matches.size) % matches.size
        matchIndex = i
        val target = matches[i].blockIndex.coerceIn(0, (blockTexts.size - 1).coerceAtLeast(0))
        scope.launch { listState.animateScrollToItem(target) }
    }

    BackHandler(enabled = searchOpen) { searchOpen = false }

    Box(Modifier.fillMaxSize().background(PdfUiColors.bg)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            // ---------------------------------------------------- barra superior
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                DocxIconButton(LucideX, "Cerrar", onClick = onClose)
                Column(Modifier.weight(1f).padding(start = 2.dp)) {
                    Text(
                        text = node.name,
                        color = PdfUiColors.text,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            append("DOCX · solo lectura")
                            doc?.let { d ->
                                val headings = d.blocks.count { it is DocxBlock.Heading }
                                append(" · ${d.blocks.size} bloques")
                                if (headings > 0) append(" · $headings títulos")
                            }
                        },
                        color = PdfUiColors.muted,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                DocxIconButton(
                    icon = if (searchOpen) LucideX else LucideSearch,
                    label = if (searchOpen) "Cerrar búsqueda" else "Buscar",
                    enabled = doc != null
                ) { searchOpen = !searchOpen }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(PdfUiColors.surfaceAlt.copy(alpha = 0.9f))
                        .clickable(enabled = file.exists()) { onOpenExternal() }
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                ) {
                    Text("Abrir fuera", color = PdfUiColors.text, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                }
            }

            if (searchOpen && doc != null) {
                DocxSearchPanel(
                    query = query,
                    onQueryChange = { query = it },
                    matches = matches,
                    matchIndex = matchIndex,
                    blockTexts = blockTexts,
                    onPick = { idx -> jumpTo(idx) },
                    onPrev = { jumpTo(matchIndex - 1) },
                    onNext = { jumpTo(matchIndex + 1) },
                    onSearchAction = { if (matches.isNotEmpty()) jumpTo(0) },
                    onClose = { searchOpen = false }
                )
            }

            // ---------------------------------------------------------- contenido
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                when {
                    loading -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp)
                        Spacer(Modifier.height(12.dp))
                        Text("Abriendo documento.", color = PdfUiColors.muted, fontSize = 12.sp)
                    }
                    loadError != null -> Column(
                        modifier = Modifier.padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("No se pudo abrir el documento", color = PdfUiColors.text, fontWeight = FontWeight.SemiBold)
                        Text(loadError.orEmpty(), color = PdfUiColors.muted, fontSize = 12.sp, textAlign = TextAlign.Center)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            DocxTextButton("Abrir fuera", onClick = onOpenExternal)
                            DocxTextButton("Cerrar", onClick = onClose)
                        }
                    }
                    doc == null || doc?.blocks.isNullOrEmpty() -> Column(
                        modifier = Modifier.padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("Documento vacío", color = PdfUiColors.text, fontWeight = FontWeight.SemiBold)
                        Text(
                            "No se encontró contenido visible en este .docx.",
                            color = PdfUiColors.muted,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            DocxTextButton("Abrir fuera", onClick = onOpenExternal)
                            DocxTextButton("Cerrar", onClick = onClose)
                        }
                    }
                    else -> {
                        val document = doc!!
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(PaperColor)
                        ) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                itemsIndexed(document.blocks, key = { index, _ -> index }) { index, block ->
                                    val highlights = rangesByBlock[index].orEmpty()
                                    val active = if (activeMatch?.blockIndex == index) {
                                        activeMatch.start until activeMatch.end
                                    } else null
                                    BlockView(block, highlights, active, compact = false)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ================================================================ estilos

private val PaperColor = Color(0xFFF8FAFC)
private val TextColor = Color(0xFF0F172A)
private val MutedTextColor = Color(0xFF475569)
private val LinkColor = Color(0xFF2563EB)
private val QuoteBg = Color(0xFFEFF6FF)
private val QuoteBorder = Color(0xFFBFDBFE)
private val CodeBg = Color(0xFFEEF2F7)
private val TableHeader = Color(0xFFE2E8F0)
private val TableBorder = Color(0xFFCBD5E1)
private val SearchHighlight = Color(0x80FDE68A)
private val ActiveHighlight = Color(0xFFFDE047)
private val DividerColor = Color(0xFFE2E8F0)

@Composable
private fun BlockView(
    block: DocxBlock,
    highlights: List<IntRange>,
    active: IntRange?,
    compact: Boolean
) {
    when (block) {
        is DocxBlock.Heading -> {
            val base = when (block.level) {
                1 -> if (compact) 17f else 21f
                2 -> if (compact) 15f else 17f
                3 -> if (compact) 13.5f else 14.5f
                else -> if (compact) 12.5f else 13f
            }
            val annotated = buildRuns(
                runs = block.runs,
                linkColor = LinkColor,
                highlights = highlights,
                active = active,
                forceBold = true,
                ignoreRunSize = true,
                monoAll = false,
                italicAll = false
            )
            Column(Modifier.fillMaxWidth()) {
                Text(
                    text = annotated,
                    color = Color(0xFF0B1220),
                    fontSize = base.sp,
                    lineHeight = (base * 1.3f).sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth()
                )
                if (block.level <= 2) {
                    Spacer(Modifier.height(5.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(if (block.level == 1) 1.5.dp else 1.dp)
                            .background(DividerColor)
                    )
                }
            }
        }

        is DocxBlock.Paragraph -> {
            val base = if (compact) 12f else 13.5f
            val annotated = buildRuns(
                runs = block.runs,
                linkColor = LinkColor,
                highlights = highlights,
                active = active,
                forceBold = false,
                ignoreRunSize = compact,
                monoAll = block.code,
                italicAll = block.quote && !block.code
            )
            val textAlign = when (block.align) {
                DocxAlign.Center -> TextAlign.Center
                DocxAlign.Right -> TextAlign.Right
                DocxAlign.Justify -> TextAlign.Justify
                DocxAlign.Left -> TextAlign.Start
            }
            val textColor = if (block.quote) MutedTextColor else TextColor
            val body: @Composable (Modifier) -> Unit = { modifier ->
                Text(
                    text = annotated,
                    color = textColor,
                    fontSize = base.sp,
                    lineHeight = (base * 1.48f).sp,
                    textAlign = textAlign,
                    fontFamily = if (block.code) FontFamily.Monospace else null,
                    modifier = modifier
                )
            }
            val marker = block.listMarker
            val level = block.listLevel
            when {
                block.code -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(CodeBg)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    body(Modifier.fillMaxWidth())
                }

                block.quote -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(QuoteBg)
                        .border(1.dp, QuoteBorder, RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    body(Modifier.fillMaxWidth())
                }

                marker != null -> Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = if (compact) 0.dp else ((level ?: 0).coerceIn(0, 8) * 14).dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Text(
                        text = marker,
                        color = if (block.listOrdered) TextColor else MutedTextColor,
                        fontSize = base.sp,
                        lineHeight = (base * 1.48f).sp,
                        fontWeight = if (block.listOrdered) FontWeight.Medium else FontWeight.Normal,
                        maxLines = 1,
                        modifier = Modifier.widthIn(min = if (block.listOrdered) 24.dp else 16.dp).padding(end = 6.dp)
                    )
                    body(Modifier.weight(1f))
                }

                else -> body(Modifier.fillMaxWidth())
            }
        }

        is DocxBlock.ImageBlock -> DocxImageView(block.image)

        is DocxBlock.Table -> DocxTableView(block)

        DocxBlock.PageBreak -> Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(Modifier.weight(1f).height(1.dp).background(TableBorder))
            Text("Salto de página", color = MutedTextColor, fontSize = 9.sp)
            Box(Modifier.weight(1f).height(1.dp).background(TableBorder))
        }
    }
}

@Composable
private fun DocxTableView(table: DocxBlock.Table) {
    if (table.rows.isEmpty()) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .border(1.dp, TableBorder, RoundedCornerShape(8.dp))
    ) {
        table.rows.forEach { row ->
            val header = row.any { it.header }
            Row(Modifier.fillMaxWidth()) {
                row.forEach { cell ->
                    DocxTableCellView(cell, header)
                }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.DocxTableCellView(
    cell: DocxTableCell,
    rowHeader: Boolean
) {
    val weight = cell.colSpan.coerceAtLeast(1).toFloat()
    Box(
        modifier = Modifier
            .weight(weight)
            .background(if (rowHeader || cell.header) TableHeader else Color.Transparent)
            .border(0.5.dp, TableBorder)
            .padding(horizontal = 6.dp, vertical = 5.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            if (cell.blocks.isEmpty()) {
                Spacer(Modifier.height(2.dp))
            } else {
                cell.blocks.forEach { child ->
                    BlockView(child, emptyList(), null, compact = true)
                }
            }
        }
    }
}

@Composable
private fun DocxImageView(image: DocxImage) {
    val bitmap by produceState<Bitmap?>(initialValue = DocxImageCache.get(image), image) {
        if (value == null) {
            value = withContext(Dispatchers.IO) { DocxImageCache.decode(image) }
        }
    }
    val bmp = bitmap
    if (bmp == null) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFFE2E8F0)),
            contentAlignment = Alignment.Center
        ) {
            Text("Imagen no disponible", color = MutedTextColor, fontSize = 11.sp)
        }
        return
    }
    val ratio = (bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat()).coerceIn(0.3f, 4f)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(ratio)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White)
        )
    }
}

@Composable
private fun buildRuns(
    runs: List<DocxRun>,
    linkColor: Color,
    highlights: List<IntRange>,
    active: IntRange?,
    forceBold: Boolean,
    ignoreRunSize: Boolean,
    monoAll: Boolean,
    italicAll: Boolean
): AnnotatedString {
    return buildAnnotatedString {
        for (run in runs) {
            val start = length
            append(run.text)
            val end = length
            if (end > start) {
                val decoration = when {
                    run.underline && run.strike -> TextDecoration.combine(
                        listOf(TextDecoration.Underline, TextDecoration.LineThrough)
                    )
                    run.underline -> TextDecoration.Underline
                    run.strike -> TextDecoration.LineThrough
                    else -> null
                }
                val style = SpanStyle(
                    color = if (run.link != null) linkColor else Color.Unspecified,
                    fontWeight = if (forceBold || run.bold) FontWeight.Bold else null,
                    fontStyle = if (italicAll || run.italic) FontStyle.Italic else null,
                    textDecoration = decoration,
                    fontFamily = if (run.code || monoAll) FontFamily.Monospace else null,
                    fontSize = if (!ignoreRunSize && run.sizeSp != null) run.sizeSp.sp else TextUnit.Unspecified
                )
                addStyle(style, start, end)
            }
        }
        for (range in highlights) {
            val s = range.first.coerceIn(0, length)
            val e = (range.last + 1).coerceIn(0, length)
            if (s < e) {
                val isActive = active != null && active.first == range.first && active.last == range.last
                addStyle(
                    SpanStyle(background = if (isActive) ActiveHighlight else SearchHighlight),
                    s,
                    e
                )
            }
        }
    }
}

// ================================================================ búsqueda

private data class DocxSearchMatch(val blockIndex: Int, val start: Int, val end: Int)

private class SearchIndex(
    val normalized: List<String>,
    val maps: List<IntArray>
)

private fun normalizeWithMap(text: String): Pair<String, IntArray> {
    val normalized = StringBuilder()
    val map = ArrayList<Int>(text.length + 1)
    for (i in text.indices) {
        val ch = text[i]
        val decomposed = Normalizer.normalize(ch.toString(), Normalizer.Form.NFD)
        for (c in decomposed) {
            if (Character.getType(c) == Character.NON_SPACING_MARK.toInt()) continue
            normalized.append(c.lowercaseChar())
            map.add(i)
        }
    }
    map.add(text.length)
    return normalized.toString() to map.toIntArray()
}

private fun buildSearchIndex(blockTexts: List<String>): SearchIndex {
    val normalized = ArrayList<String>(blockTexts.size)
    val maps = ArrayList<IntArray>(blockTexts.size)
    for (text in blockTexts) {
        val (norm, map) = normalizeWithMap(text)
        normalized.add(norm)
        maps.add(map)
    }
    return SearchIndex(normalized, maps)
}

private fun findMatches(queryNorm: String, index: SearchIndex): List<DocxSearchMatch> {
    if (queryNorm.isEmpty()) return emptyList()
    val out = ArrayList<DocxSearchMatch>()
    for (blockIndex in index.normalized.indices) {
        val text = index.normalized[blockIndex]
        val map = index.maps[blockIndex]
        var from = 0
        while (from <= text.length - queryNorm.length) {
            val found = text.indexOf(queryNorm, from)
            if (found < 0) break
            val origStart = map[found.coerceIn(0, map.lastIndex)]
            val origEnd = map[(found + queryNorm.length).coerceIn(0, map.lastIndex)]
            if (origEnd > origStart) {
                out.add(DocxSearchMatch(blockIndex, origStart, origEnd))
                if (out.size >= 400) return out
            }
            from = found + queryNorm.length.coerceAtLeast(1)
        }
    }
    return out
}

@Composable
private fun DocxSearchPanel(
    query: String,
    onQueryChange: (String) -> Unit,
    matches: List<DocxSearchMatch>,
    matchIndex: Int,
    blockTexts: List<String>,
    onPick: (Int) -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSearchAction: () -> Unit,
    onClose: () -> Unit
) {
    val trimmed = query.trim()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(PdfUiColors.surface)
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                placeholder = { Text("Buscar en el documento", color = PdfUiColors.subtle, fontSize = 13.sp) },
                leadingIcon = {
                    Icon(LucideSearch, contentDescription = null, tint = PdfUiColors.muted, modifier = Modifier.size(18.dp))
                },
                textStyle = TextStyle(color = PdfUiColors.text, fontSize = 13.sp),
                colors = docxFieldColors(),
                shape = RoundedCornerShape(12.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearchAction() }),
                modifier = Modifier.weight(1f)
            )
            DocxIconButton(LucideX, "Cerrar búsqueda", onClick = onClose)
        }
        Box(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            when {
                trimmed.length < 2 -> Text(
                    "Escribe al menos 2 letras para buscar.",
                    color = PdfUiColors.muted,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
                matches.isEmpty() -> Text(
                    "Sin resultados en este documento.",
                    color = PdfUiColors.muted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
                else -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            "${matchIndex.coerceIn(0, matches.size - 1) + 1} de ${matches.size}",
                            color = PdfUiColors.text,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        DocxIconButton(LucideChevronLeft, "Anterior", size = 30, onClick = onPrev)
                        DocxIconButton(LucideChevronRight, "Siguiente", size = 30, onClick = onNext)
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 168.dp)
                    ) {
                        itemsIndexed(matches) { idx, match ->
                            val text = blockTexts.getOrNull(match.blockIndex).orEmpty()
                            val from = (match.start - 32).coerceAtLeast(0)
                            val to = (match.end + 44).coerceAtMost(text.length)
                            val snippet = buildString {
                                if (from > 0) append("…")
                                append(text.substring(from, to).replace('\n', ' ').replace('\t', ' '))
                                if (to < text.length) append("…")
                            }
                            val selected = idx == matchIndex
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) PdfUiColors.surfaceAlt.copy(alpha = 0.65f) else Color.Transparent)
                                    .clickable { onPick(idx) }
                                    .padding(horizontal = 6.dp, vertical = 7.dp)
                            ) {
                                Text(
                                    "Bloque ${match.blockIndex + 1}",
                                    color = Color(0xFF60A5FA),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    snippet,
                                    color = PdfUiColors.text,
                                    fontSize = 12.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ================================================================ controles

@Composable
private fun DocxIconButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    size: Int = 34,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(PdfUiColors.surfaceAlt.copy(alpha = if (enabled) 0.9f else 0.35f))
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (enabled) PdfUiColors.text else PdfUiColors.subtle.copy(alpha = 0.55f),
            modifier = Modifier.size((size * 0.5f).dp)
        )
    }
}

@Composable
private fun DocxTextButton(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(PdfUiColors.surfaceAlt)
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 9.dp)
    ) {
        Text(text, color = PdfUiColors.text, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun docxFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = PdfUiColors.text,
    unfocusedTextColor = PdfUiColors.text,
    disabledTextColor = PdfUiColors.muted,
    cursorColor = Color(0xFF60A5FA),
    focusedBorderColor = Color(0xFF60A5FA),
    unfocusedBorderColor = PdfUiColors.border,
    disabledBorderColor = PdfUiColors.border.copy(alpha = 0.5f),
    focusedPlaceholderColor = PdfUiColors.subtle,
    unfocusedPlaceholderColor = PdfUiColors.subtle,
    focusedContainerColor = Color.Transparent,
    unfocusedContainerColor = Color.Transparent,
    disabledContainerColor = Color.Transparent
)

private object DocxImageCache {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    private fun key(image: DocxImage): String =
        "${image.width}x${image.height}:${image.bytes.contentHashCode()}"

    fun get(image: DocxImage): Bitmap? = cache.get(key(image))

    fun decode(image: DocxImage): Bitmap? {
        val key = key(image)
        cache.get(key)?.let { return it }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(image.bytes, 0, image.bytes.size, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
        while (maxDim / sample > 1400) sample *= 2
        val bitmap = runCatching {
            BitmapFactory.decodeByteArray(
                image.bytes,
                0,
                image.bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        }.getOrNull()
        if (bitmap != null) cache.put(key, bitmap)
        return bitmap
    }
}
