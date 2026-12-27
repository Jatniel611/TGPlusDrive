package com.tgplusdrive.app.ui.pdf

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tgplusdrive.app.data.DriveNode
import com.tgplusdrive.app.pdf.PdfDocumentInfo
import com.tgplusdrive.app.pdf.PdfEngine
import com.tgplusdrive.app.pdf.PdfFieldInfo
import com.tgplusdrive.app.pdf.PdfFieldType
import com.tgplusdrive.app.pdf.PdfRect
import com.tgplusdrive.app.pdf.PdfSession
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tgplusdrive.app.ui.icons.LucideArrowDown
import com.tgplusdrive.app.ui.icons.LucideArrowUp
import com.tgplusdrive.app.ui.icons.LucideCheck
import com.tgplusdrive.app.ui.icons.LucideChevronLeft
import com.tgplusdrive.app.ui.icons.LucideChevronRight
import com.tgplusdrive.app.ui.icons.LucideDownload
import com.tgplusdrive.app.ui.icons.LucideEye
import com.tgplusdrive.app.ui.icons.LucideFilePlus
import com.tgplusdrive.app.ui.icons.LucideFiles
import com.tgplusdrive.app.ui.icons.LucideKeyRound
import com.tgplusdrive.app.ui.icons.LucideMoreVertical
import com.tgplusdrive.app.ui.icons.LucideRotateCcw
import com.tgplusdrive.app.ui.icons.LucideRotateCw
import com.tgplusdrive.app.ui.icons.LucideSave
import com.tgplusdrive.app.ui.icons.LucideSearch
import com.tgplusdrive.app.ui.icons.LucideTextCursorInput
import com.tgplusdrive.app.ui.icons.LucideTrash2
import com.tgplusdrive.app.ui.icons.LucideUndo2
import com.tgplusdrive.app.ui.icons.LucideX
import com.tgplusdrive.app.ui.icons.LucideZoomIn
import com.tgplusdrive.app.ui.icons.LucideZoomOut
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.Normalizer
import java.util.UUID
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Visor y editor de PDF integrado (sin WebView):
 *  - Fase 1: zoom, desplazamiento, búsqueda, salto de página y rotación de vista.
 *  - Fase 2: resaltar, subrayar, tachar, lápiz, texto, notas y firma, con deshacer.
 *  - Fase 3: formularios AcroForm y organizador de páginas (rotar, borrar,
 *    reordenar, extraer y combinar varios PDF).
 * Todo se edita sobre una copia de trabajo; el archivo de Telegram solo cambia
 * cuando el usuario pulsa Guardar copia o Reemplazar original.
 */
@Composable
fun PdfViewer(
    node: DriveNode,
    file: File,
    onClose: () -> Unit,
    onDownload: () -> Unit,
    onOpenExternal: () -> Unit,
    onSavePdf: suspend (File, String, Boolean) -> Result<Unit>,
    onReplaced: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var session by remember(node.id) { mutableStateOf<PdfSession?>(null) }
    var info by remember(node.id) { mutableStateOf<PdfDocumentInfo?>(null) }
    var loading by remember(node.id) { mutableStateOf(true) }
    var loadError by remember(node.id) { mutableStateOf<String?>(null) }
    var version by remember(node.id) { mutableIntStateOf(0) }
    var busyLabel by remember(node.id) { mutableStateOf<String?>(null) }
    var canUndo by remember(node.id) { mutableStateOf(false) }

    var pageIndex by remember(node.id) { mutableIntStateOf(0) }
    var viewRotation by remember(node.id) { mutableIntStateOf(0) }
    var bitmap by remember(node.id) { mutableStateOf<Bitmap?>(null) }
    var rendering by remember(node.id) { mutableStateOf(false) }
    var canvasSize by remember(node.id) { mutableStateOf(IntSize.Zero) }
    var zoom by remember(node.id) { mutableStateOf(1f) }
    var pan by remember(node.id) { mutableStateOf(Offset.Zero) }

    var tool by remember(node.id) { mutableStateOf(PdfTool.Read) }
    var inkColor by remember(node.id) { mutableIntStateOf(PdfInkPalette[2].argb) }
    var highlightColor by remember(node.id) { mutableIntStateOf(PdfInkPalette[0].argb) }
    var liveStroke by remember(node.id) { mutableStateOf<List<Offset>?>(null) }

    var searchOpen by remember(node.id) { mutableStateOf(false) }
    var searchQuery by remember(node.id) { mutableStateOf("") }
    var searchLoading by remember(node.id) { mutableStateOf(false) }
    var searchRan by remember(node.id) { mutableStateOf(false) }
    var searchResults by remember(node.id) { mutableStateOf<List<PdfSearchHit>>(emptyList()) }

    var jumpDialog by remember(node.id) { mutableStateOf(false) }
    var saveDialog by remember(node.id) { mutableStateOf(false) }
    var menuOpen by remember(node.id) { mutableStateOf(false) }
    var organizerOpen by remember(node.id) { mutableStateOf(false) }
    var fieldsSheetOpen by remember(node.id) { mutableStateOf(false) }
    var activeField by remember(node.id) { mutableStateOf<PdfFieldInfo?>(null) }
    var pendingText by remember(node.id) { mutableStateOf<PendingMark?>(null) }
    var pendingNote by remember(node.id) { mutableStateOf<PendingMark?>(null) }
    var signaturePng by remember(node.id) { mutableStateOf<ByteArray?>(null) }
    var signaturePadOpen by remember(node.id) { mutableStateOf(false) }
    var passwordDialog by remember(node.id) { mutableStateOf(false) }
    var passwordError by remember(node.id) { mutableStateOf<String?>(null) }
    var passwordNeeded by remember(node.id) { mutableStateOf(false) }
    var passwordBusy by remember(node.id) { mutableStateOf(false) }
    var openPassword by remember(node.id) { mutableStateOf<String?>(null) }

    val density = LocalDensity.current.density

    fun notify(text: String) {
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    }

    val baseName = node.name.substringBeforeLast('.', node.name)
        .replace(Regex("[\\\\/:*?\"<>|]"), "_")
        .ifBlank { "documento" }
    val originalName = if (node.name.lowercase().endsWith(".pdf")) node.name else "$baseName.pdf"

    // Firma guardada de sesiones anteriores (se conserva en filesDir).
    LaunchedEffect(node.id) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching { File(context.filesDir, "pdf_signature.png").takeIf { it.exists() }?.readBytes() }.getOrNull()
        }
        if (loaded != null && loaded.isNotEmpty()) signaturePng = loaded
    }

    // Abrir la sesión de trabajo (copia en caché + PdfRenderer). Si el PDF está
    // cifrado, PdfSession descifra la copia de trabajo tras recibir la contraseña.
    suspend fun openSession(password: String?) {
        loading = true
        if (password != null) {
            passwordBusy = true
            passwordError = null
        }
        session?.close()
        session = null
        val s = PdfSession(context, file, node.id)
        runCatching { s.open(password) }
            .onSuccess { loaded ->
                session = s
                info = loaded
                openPassword = password
                passwordNeeded = false
                passwordError = null
                passwordDialog = false
                loadError = null
                pageIndex = 0
                viewRotation = 0
                zoom = 1f
                pan = Offset.Zero
                bitmap = null
                canUndo = s.canUndo
                version++
                loading = false
                passwordBusy = false
            }
            .onFailure { error ->
                s.close()
                if (error is InvalidPasswordException) {
                    passwordNeeded = true
                    passwordError = if (password != null) "Contraseña incorrecta. Inténtalo de nuevo." else null
                    loadError = passwordError ?: "Este PDF está protegido con contraseña."
                    passwordDialog = true
                } else {
                    passwordNeeded = false
                    passwordError = null
                    loadError = PdfEngine.friendlyError(error)
                }
                loading = false
                passwordBusy = false
            }
    }

    LaunchedEffect(node.id, file.absolutePath) {
        openPassword = null
        passwordNeeded = false
        passwordError = null
        passwordDialog = false
        passwordBusy = false
        loadError = null
        openSession(null)
    }
    DisposableEffect(node.id, file.absolutePath) {
        onDispose {
            session?.close()
        }
    }

    // Renderizar la página actual cuando cambia la página o el documento.
    LaunchedEffect(session, pageIndex, version, loading) {
        val s = session ?: return@LaunchedEffect
        if (loading || loadError != null) return@LaunchedEffect
        rendering = true
        val v = version
        val rendered = s.renderPage(pageIndex)
        if (v == version) {
            if (rendered != null) bitmap = rendered
            rendering = false
        }
    }

    // Mantener el desplazamiento dentro de los límites de la página.
    val bmp = bitmap
    LaunchedEffect(canvasSize, viewRotation, bmp, zoom, pageIndex) {
        val current = bmp ?: return@LaunchedEffect
        if (canvasSize.width <= 0 || canvasSize.height <= 0) return@LaunchedEffect
        val geo = PageGeometry(
            canvasSize.width.toFloat(), canvasSize.height.toFloat(),
            current.width.toFloat(), current.height.toFloat(),
            viewRotation, zoom, pan.x, pan.y
        )
        val clamped = geo.clampPan(pan, zoom)
        if (clamped != pan) pan = clamped
    }

    fun runSession(label: String?, block: suspend (PdfSession) -> PdfDocumentInfo?) {
        val s = session ?: return
        if (busyLabel != null) return
        if (label != null) busyLabel = label
        scope.launch {
            val result = runCatching { block(s) }
            result.onSuccess { newInfo ->
                if (newInfo != null) {
                    val structural = info?.pages != newInfo.pages
                    info = newInfo
                    if (structural) bitmap = null
                }
                version++
                canUndo = s.canUndo
                val count = info?.pageCount ?: 0
                if (pageIndex > count - 1) pageIndex = (count - 1).coerceAtLeast(0)
            }.onFailure { error ->
                notify(PdfEngine.friendlyError(error))
            }
            if (label != null) busyLabel = null
        }
    }

    fun undoLast() {
        val s = session ?: return
        if (busyLabel != null) return
        busyLabel = "Deshaciendo…"
        scope.launch {
            runCatching { s.undo() }
                .onSuccess { loaded ->
                    if (loaded != null) {
                        val structural = info?.pages != loaded.pages
                        info = loaded
                        if (structural) bitmap = null
                    }
                    version++
                    canUndo = s.canUndo
                    val count = info?.pageCount ?: 0
                    if (pageIndex > count - 1) pageIndex = (count - 1).coerceAtLeast(0)
                }
                .onFailure { error -> notify(PdfEngine.friendlyError(error)) }
            busyLabel = null
        }
    }

    fun goToPage(index: Int) {
        val count = info?.pageCount ?: 0
        if (count <= 0) return
        val target = index.coerceIn(0, count - 1)
        if (target != pageIndex) {
            pageIndex = target
            bitmap = null
        }
        zoom = 1f
        pan = Offset.Zero
    }

    fun setZoom(newZoom: Float) {
        val z = newZoom.coerceIn(1f, 6f)
        zoom = z
        val current = bitmap
        if (current != null && canvasSize.width > 0) {
            val geo = PageGeometry(
                canvasSize.width.toFloat(), canvasSize.height.toFloat(),
                current.width.toFloat(), current.height.toFloat(),
                viewRotation, z, pan.x, pan.y
            )
            pan = geo.clampPan(pan, z)
        }
    }

    fun rotateView() {
        viewRotation = (viewRotation + 90) % 360
        zoom = 1f
        pan = Offset.Zero
    }

    fun savePdfToCloud(rawName: String, replace: Boolean, protectWith: String?) {
        val s = session ?: return
        if (busyLabel != null) return
        var finalName = rawName.trim().ifBlank { if (replace) originalName else "$baseName (editado).pdf" }
        if (!finalName.lowercase().endsWith(".pdf")) finalName = "$finalName.pdf"
        saveDialog = false
        busyLabel = if (replace) "Reemplazando PDF…" else "Guardando copia…"
        scope.launch {
            val result = runCatching {
                val exported = s.exportCopy(finalName, protectWith)
                try {
                    onSavePdf(exported, finalName, replace).getOrThrow()
                } finally {
                    exported.parentFile?.deleteRecursively()
                }
            }
            busyLabel = null
            result.onSuccess {
                val suffix = if (!protectWith.isNullOrEmpty()) " (protegido con contraseña)" else ""
                if (replace) {
                    notify("Subiendo reemplazo de «${node.name}»$suffix")
                    onReplaced()
                } else {
                    notify("Copia en cola de subida: $finalName$suffix")
                }
            }.onFailure { error ->
                notify("No se pudo guardar: ${PdfEngine.friendlyError(error)}")
            }
        }
    }

    fun extractPagesToCloud(indices: List<Int>) {
        val s = session ?: return
        if (indices.isEmpty() || busyLabel != null) return
        val outName = "$baseName (páginas).pdf"
        busyLabel = "Extrayendo páginas…"
        scope.launch {
            val result = runCatching {
                val dir = File(context.cacheDir, "upload-pdf/${UUID.randomUUID()}").apply { mkdirs() }
                val out = File(dir, outName)
                try {
                    s.extractPages(indices.sorted(), out)
                    onSavePdf(out, outName, false).getOrThrow()
                } finally {
                    dir.deleteRecursively()
                }
            }
            busyLabel = null
            result.onSuccess { notify("Páginas extraídas: copia en cola de subida") }
                .onFailure { error -> notify("No se pudo extraer: ${PdfEngine.friendlyError(error)}") }
        }
    }

    fun rotatePageAt(index: Int, delta: Int) {
        runSession("Rotando página…") { s -> s.rotatePage(index, delta) }
    }

    fun movePage(from: Int, to: Int) {
        val count = info?.pages?.size ?: return
        if (from !in 0 until count || to !in 0 until count || from == to) return
        val order = MutableList(count) { it }
        val moved = order.removeAt(from)
        order.add(to, moved)
        if (pageIndex == from) pageIndex = to
        else if (from < pageIndex && to >= pageIndex) pageIndex -= 1
        else if (from > pageIndex && to <= pageIndex) pageIndex += 1
        bitmap = null
        runSession("Reordenando páginas…") { s -> s.reorderPages(order) }
    }

    fun deletePageAt(index: Int) {
        val count = info?.pages?.size ?: return
        if (count <= 1) {
            notify("El PDF debe tener al menos una página")
            return
        }
        if (index < pageIndex) pageIndex = (pageIndex - 1).coerceAtLeast(0)
        bitmap = null
        runSession("Borrando página…") { s -> s.deletePage(index) }
    }

    fun addPdfUris(uris: List<Uri>) {
        val s = session ?: return
        if (uris.isEmpty() || busyLabel != null) return
        busyLabel = "Añadiendo PDF…"
        scope.launch {
            val result = runCatching {
                val files = withContext(Dispatchers.IO) {
                    val dir = File(context.cacheDir, "pdf-import/${UUID.randomUUID()}").apply { mkdirs() }
                    val out = ArrayList<File>()
                    try {
                        for ((i, uri) in uris.withIndex()) {
                            val dest = File(dir, "anexo-$i.pdf")
                            val input = context.contentResolver.openInputStream(uri)
                                ?: throw IllegalStateException("No se pudo leer el PDF")
                            input.use { src ->
                                dest.outputStream().use { dst -> src.copyTo(dst) }
                            }
                            if (dest.length() <= 0L) throw IllegalStateException("El PDF está vacío")
                            out.add(dest)
                        }
                    } catch (e: Throwable) {
                        dir.deleteRecursively()
                        throw e
                    }
                    out
                }
                try {
                    s.appendPdfs(files)
                } finally {
                    files.firstOrNull()?.parentFile?.deleteRecursively()
                }
            }
            result.onSuccess { (newInfo, added) ->
                val structural = info?.pages != newInfo.pages
                info = newInfo
                if (structural) bitmap = null
                version++
                canUndo = s.canUndo
                notify("Se añadieron $added páginas")
            }.onFailure { error ->
                notify("No se pudo añadir el PDF: ${PdfEngine.friendlyError(error)}")
            }
            busyLabel = null
        }
    }

    val appendLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) addPdfUris(uris)
    }

    fun placeSignature(png: ByteArray, n: Offset, page: Int) {
        val pageInfo = info?.pages?.getOrNull(page) ?: return
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(png, 0, png.size, bounds)
        val aspect = if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            bounds.outHeight.toFloat() / bounds.outWidth.toFloat()
        } else 0.4f
        val wNorm = if (pageInfo.widthPt >= pageInfo.heightPt) 0.24f else 0.32f
        val wPt = wNorm * pageInfo.widthPt
        val hPt = wPt * aspect
        val hNorm = (hPt / pageInfo.heightPt.coerceAtLeast(1f)).coerceIn(0.04f, 0.45f)
        val left = (n.x - wNorm / 2f).coerceIn(0f, (1f - wNorm).coerceAtLeast(0f))
        val top = (n.y - hNorm / 2f).coerceIn(0f, (1f - hNorm).coerceAtLeast(0f))
        runSession("Colocando firma…") { s ->
            s.addSignature(page, png, left, top, left + wNorm, top + hNorm)
            null
        }
    }

    fun handlePageTap(pos: Offset) {
        if (busyLabel != null) return
        val current = bitmap ?: return
        if (canvasSize.width <= 0 || canvasSize.height <= 0) return
        val geo = PageGeometry(
            canvasSize.width.toFloat(), canvasSize.height.toFloat(),
            current.width.toFloat(), current.height.toFloat(),
            viewRotation, zoom, pan.x, pan.y
        )
        val n = geo.canvasToNorm(pos.x, pos.y) ?: return
        when (tool) {
            PdfTool.Read -> {
                val target = info?.fields?.firstOrNull { field ->
                    field.widgets.any { w -> w.pageIndex == pageIndex && w.rect.contains(n.x, n.y, 0.015f) }
                }
                if (target != null) activeField = target
                else if (fieldsSheetOpen) fieldsSheetOpen = false
            }
            PdfTool.Text -> pendingText = PendingMark(pageIndex, n.x, n.y)
            PdfTool.Note -> pendingNote = PendingMark(pageIndex, n.x, n.y)
            PdfTool.Signature -> {
                val png = signaturePng
                if (png == null) signaturePadOpen = true
                else placeSignature(png, n, pageIndex)
            }
            else -> Unit
        }
    }

    // Búsqueda de texto con debounce sobre la copia de trabajo.
    LaunchedEffect(searchOpen, searchQuery, version, session) {
        val s = session
        val q = searchQuery.trim()
        if (!searchOpen || s == null || q.length < 2) {
            searchResults = emptyList()
            searchLoading = false
            searchRan = false
            return@LaunchedEffect
        }
        searchLoading = true
        delay(350)
        val texts = runCatching { s.extractTexts() }.getOrElse { emptyList() }
        val hits = withContext(Dispatchers.Default) { findSearchHits(texts, q) }
        searchResults = hits
        searchLoading = false
        searchRan = true
    }

    val geo = if (bmp != null && canvasSize.width > 0 && canvasSize.height > 0) {
        PageGeometry(
            canvasSize.width.toFloat(), canvasSize.height.toFloat(),
            bmp.width.toFloat(), bmp.height.toFloat(),
            viewRotation, zoom, pan.x, pan.y
        )
    } else null
    val currentPageInfo = info?.pages?.getOrNull(pageIndex)

    BackHandler(
        enabled = organizerOpen || fieldsSheetOpen || searchOpen || menuOpen || tool != PdfTool.Read
    ) {
        when {
            organizerOpen -> organizerOpen = false
            fieldsSheetOpen -> fieldsSheetOpen = false
            searchOpen -> searchOpen = false
            menuOpen -> menuOpen = false
            else -> tool = PdfTool.Read
        }
    }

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
                PdfIconButton(LucideX, "Cerrar", onClick = onClose)
                Column(Modifier.weight(1f).padding(start = 2.dp)) {
                    Text(
                        text = node.name,
                        color = PdfUiColors.text,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val fieldCount = info?.fields?.size ?: 0
                    Text(
                        text = buildString {
                            append("PDF · ${info?.pageCount ?: 0} pág.")
                            if (fieldCount > 0) append(" · $fieldCount campos")
                            if (info?.encrypted == true) append(" · protegido")
                        },
                        color = PdfUiColors.muted,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                PdfIconButton(LucideUndo2, "Deshacer", enabled = canUndo && busyLabel == null && session != null) { undoLast() }
                PdfIconButton(LucideSearch, "Buscar", enabled = session != null) {
                    searchOpen = !searchOpen
                }
                PdfIconButton(LucideSave, "Guardar", enabled = session != null && info != null && busyLabel == null) {
                    saveDialog = true
                }
                PdfIconButton(LucideMoreVertical, "Más opciones") { menuOpen = true }
            }

            if (searchOpen) {
                PdfSearchPanel(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    loading = searchLoading,
                    ran = searchRan,
                    results = searchResults,
                    onPick = { hit ->
                        goToPage(hit.page)
                        searchOpen = false
                    },
                    onClose = { searchOpen = false }
                )
            }

            // ---------------------------------------------------------- página
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                when {
                    loading -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp)
                        Spacer(Modifier.height(12.dp))
                        Text("Abriendo PDF…", color = PdfUiColors.muted, fontSize = 12.sp)
                    }
                    loadError != null -> Column(
                        modifier = Modifier.padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("No se pudo abrir el PDF", color = PdfUiColors.text, fontWeight = FontWeight.SemiBold)
                        Text(loadError ?: "", color = PdfUiColors.muted, fontSize = 12.sp, textAlign = TextAlign.Center)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (passwordNeeded) {
                                PdfTextButton("Escribir contraseña", onClick = {
                                    passwordError = null
                                    passwordDialog = true
                                })
                            }
                            PdfTextButton("Abrir fuera", onClick = onOpenExternal)
                            PdfTextButton("Cerrar", onClick = onClose)
                        }
                    }
                    bmp == null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp)
                        Spacer(Modifier.height(10.dp))
                        Text("Preparando página…", color = PdfUiColors.muted, fontSize = 12.sp)
                    }
                    else -> {
                        val pageFields = remember(info, pageIndex) {
                            info?.fields?.filter { f ->
                                !f.readOnly && f.widgets.any { it.pageIndex == pageIndex }
                            }.orEmpty()
                        }
                        val pageGeometry = geo
                        Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .onSizeChanged { canvasSize = it }
                                .pointerInput(tool, bmp, canvasSize, viewRotation, pageIndex, info) {
                                    if (tool == PdfTool.Read || tool in PdfTapTools) {
                                        detectTapGestures(
                                            onDoubleTap = { pos ->
                                                if (tool == PdfTool.Read && busyLabel == null) {
                                                    val current = bitmap
                                                    val w = canvasSize.width.toFloat()
                                                    val h = canvasSize.height.toFloat()
                                                    if (current != null && w > 0f && h > 0f) {
                                                        if (zoom > 1.01f) {
                                                            zoom = 1f
                                                            pan = Offset.Zero
                                                        } else {
                                                            val z = 2.5f
                                                            val g = PageGeometry(
                                                                w, h, current.width.toFloat(), current.height.toFloat(),
                                                                viewRotation, zoom, pan.x, pan.y
                                                            )
                                                            val n = g.canvasToNorm(pos.x, pos.y)
                                                            val candidate = if (n != null) {
                                                                panToKeepNormAt(n, pos, z, w, h, current.width.toFloat(), current.height.toFloat(), viewRotation)
                                                            } else Offset.Zero
                                                            zoom = z
                                                            pan = candidate
                                                        }
                                                    }
                                                }
                                            },
                                            onTap = { pos -> handlePageTap(pos) }
                                        )
                                    }
                                }
                                .pointerInput(tool, bmp, canvasSize, viewRotation) {
                                    if (tool == PdfTool.Read) {
                                        detectTransformGestures { centroid, panChange, zoomChange, _ ->
                                            val current = bitmap ?: return@detectTransformGestures
                                            val w = canvasSize.width.toFloat()
                                            val h = canvasSize.height.toFloat()
                                            if (w <= 0f || h <= 0f) return@detectTransformGestures
                                            val oldZoom = zoom
                                            val oldPan = pan
                                            val newZoom = (oldZoom * zoomChange).coerceIn(1f, 6f)
                                            val ratio = newZoom / oldZoom
                                            val cOff = Offset(centroid.x - w / 2f, centroid.y - h / 2f)
                                            val panned = Offset(
                                                cOff.x - ratio * (cOff.x - oldPan.x),
                                                cOff.y - ratio * (cOff.y - oldPan.y)
                                            ) + panChange
                                            val g = PageGeometry(
                                                w, h, current.width.toFloat(), current.height.toFloat(),
                                                viewRotation, newZoom, 0f, 0f
                                            )
                                            zoom = newZoom
                                            pan = g.clampPan(panned, newZoom)
                                        }
                                    }
                                }
                                .pointerInput(tool, bmp, canvasSize, viewRotation, pageIndex) {
                                    if (tool in PdfDrawingTools) {
                                        awaitEachGesture {
                                            val down = awaitFirstDown(requireUnconsumed = false)
                                            val current = bitmap
                                            if (current == null || busyLabel != null || canvasSize.width <= 0) {
                                                return@awaitEachGesture
                                            }
                                            val w = canvasSize.width.toFloat()
                                            val h = canvasSize.height.toFloat()
                                            fun currentGeometry(): PageGeometry = PageGeometry(
                                                w, h, current.width.toFloat(), current.height.toFloat(),
                                                viewRotation, zoom, pan.x, pan.y
                                            )
                                            val startNorm = currentGeometry().canvasToNorm(down.position.x, down.position.y)
                                            if (startNorm == null) return@awaitEachGesture
                                            val points = ArrayList<Offset>()
                                            points.add(startNorm)
                                            liveStroke = listOf(startNorm)
                                            var lastCanvas = down.position
                                            val minStep = 2.2f * density
                                            var active = true
                                            while (active) {
                                                val event = awaitPointerEvent()
                                                val change = event.changes.firstOrNull { it.id == down.id }
                                                if (change == null || !change.pressed) {
                                                    active = false
                                                    break
                                                }
                                                val pos = change.position
                                                if ((pos - lastCanvas).getDistance() >= minStep) {
                                                    val n = currentGeometry().canvasToNorm(pos.x, pos.y)
                                                    if (n != null) {
                                                        points.add(n)
                                                        liveStroke = points.toList()
                                                        lastCanvas = pos
                                                    }
                                                    change.consume()
                                                }
                                            }
                                            liveStroke = null
                                            if (points.size >= 2) {
                                                val flat = ArrayList<Float>(points.size * 2)
                                                for (p in points) {
                                                    flat.add(p.x)
                                                    flat.add(p.y)
                                                }
                                                val activeTool = tool
                                                val color = activeTool.strokeArgb(inkColor, highlightColor)
                                                val widthPt = activeTool.strokeWidthPt()
                                                val alpha = activeTool.strokeAlpha()
                                                val targetPage = pageIndex
                                                runSession(null) { s ->
                                                    s.addInk(targetPage, flat, color, widthPt, alpha)
                                                    null
                                                }
                                            }
                                        }
                                    }
                                }
                        ) {
                            val pageGeometry = geo ?: return@Canvas
                            val image = bmp.asImageBitmap()
                            rotate(viewRotation.toFloat(), pivot = Offset(pageGeometry.pageCx, pageGeometry.pageCy)) {
                                drawImage(
                                    image = image,
                                    dstOffset = IntOffset(
                                        (pageGeometry.pageCx - pageGeometry.unW / 2f).roundToInt(),
                                        (pageGeometry.pageCy - pageGeometry.unH / 2f).roundToInt()
                                    ),
                                    dstSize = IntSize(
                                        pageGeometry.unW.roundToInt().coerceAtLeast(1),
                                        pageGeometry.unH.roundToInt().coerceAtLeast(1)
                                    ),
                                    filterQuality = FilterQuality.Medium
                                )
                            }
                            // Contorno suave de los campos de formulario rellenables.
                            if (tool == PdfTool.Read) {
                                for (field in pageFields) {
                                    for (widget in field.widgets) {
                                        if (widget.pageIndex != pageIndex) continue
                                        val r = widget.rect
                                        val corners = listOf(
                                            Offset(r.left, r.top),
                                            Offset(r.right, r.top),
                                            Offset(r.right, r.bottom),
                                            Offset(r.left, r.bottom)
                                        ).map { pageGeometry.normToCanvas(it.x, it.y) }
                                        val path = Path().apply {
                                            moveTo(corners[0].x, corners[0].y)
                                            lineTo(corners[1].x, corners[1].y)
                                            lineTo(corners[2].x, corners[2].y)
                                            lineTo(corners[3].x, corners[3].y)
                                            close()
                                        }
                                        drawPath(
                                            path = path,
                                            color = Color(0xFF38BDF8),
                                            style = Stroke(width = 1.2.dp.toPx())
                                        )
                                    }
                                }
                            }
                            // Trazo en vivo mientras se dibuja.
                            val strokePoints = liveStroke
                            if (strokePoints != null && strokePoints.size >= 1) {
                                val canvasPts = strokePoints.map { pageGeometry.normToCanvas(it.x, it.y) }
                                val pxPerPt = if (currentPageInfo != null && currentPageInfo.widthPt > 0f) {
                                    pageGeometry.unW / currentPageInfo.widthPt
                                } else 1f
                                val color = Color(tool.strokeArgb(inkColor, highlightColor))
                                drawPolyline(
                                    points = canvasPts,
                                    color = color,
                                    widthPx = tool.strokeWidthPt() * pxPerPt,
                                    alpha = tool.strokeAlpha()
                                )
                            }
                        }
                        if (rendering) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 8.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(PdfUiColors.surface.copy(alpha = 0.85f))
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }

            // ------------------------------------------------- controles inferiores
            if (!loading && loadError == null && info != null && session != null) {
                if (tool.usesColor()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("Color", color = PdfUiColors.subtle, fontSize = 11.sp)
                        val selectedColor = if (tool == PdfTool.Highlight) highlightColor else inkColor
                        for (ink in PdfInkPalette) {
                            val selected = selectedColor == ink.argb
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .background(Color(ink.argb))
                                    .border(
                                        width = if (selected) 2.dp else 1.dp,
                                        color = if (selected) Color.White else Color.White.copy(alpha = 0.25f),
                                        shape = CircleShape
                                    )
                                    .clickable {
                                        if (tool == PdfTool.Highlight) highlightColor = ink.argb else inkColor = ink.argb
                                    }
                            )
                        }
                    }
                }
                if (tool == PdfTool.Signature) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = if (signaturePng != null) "Firma lista: toca la página para colocarla" else "Aún no tienes una firma",
                            color = PdfUiColors.muted,
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (signaturePng != null) "Cambiar" else "Dibujar firma",
                            color = Color(0xFF60A5FA),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { signaturePadOpen = true }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                } else if (tool != PdfTool.Read) {
                    Text(
                        text = tool.hint(signaturePng != null),
                        color = PdfUiColors.muted,
                        fontSize = 11.sp,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    for (t in PdfTool.values()) {
                        PdfToolChip(t.label(), t.icon(), selected = tool == t) {
                            tool = t
                            liveStroke = null
                        }
                    }
                    PdfToolChip("Formularios", LucideTextCursorInput, selected = fieldsSheetOpen) {
                        fieldsSheetOpen = true
                    }
                    PdfToolChip("Páginas", LucideFiles, selected = organizerOpen) {
                        organizerOpen = true
                    }
                }

                val pageCount = info?.pageCount ?: 0
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    PdfIconButton(LucideChevronLeft, "Página anterior", enabled = pageIndex > 0) {
                        goToPage(pageIndex - 1)
                    }
                    Text(
                        text = "${pageIndex + 1} / $pageCount",
                        color = PdfUiColors.text,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { jumpDialog = true }
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    )
                    PdfIconButton(LucideChevronRight, "Página siguiente", enabled = pageIndex < pageCount - 1) {
                        goToPage(pageIndex + 1)
                    }
                    Spacer(Modifier.weight(1f))
                    PdfIconButton(LucideZoomOut, "Alejar", enabled = zoom > 1.01f) {
                        setZoom(zoom / 1.25f)
                    }
                    Text(
                        text = "${(zoom * 100).roundToInt()}%",
                        color = PdfUiColors.muted,
                        fontSize = 11.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { zoom = 1f; pan = Offset.Zero }
                            .padding(horizontal = 4.dp, vertical = 6.dp)
                    )
                    PdfIconButton(LucideZoomIn, "Acercar", enabled = zoom < 5.99f) {
                        setZoom(zoom * 1.25f)
                    }
                    PdfIconButton(LucideRotateCw, "Girar vista") { rotateView() }
                }
            }
        }

        // ----------------------------------------------------- menú "Más"
        if (menuOpen) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.35f))
                    .clickable { menuOpen = false }
            )
            Column(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 50.dp, end = 8.dp)
                    .width(240.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(PdfUiColors.surface)
                    .border(1.dp, PdfUiColors.border, RoundedCornerShape(14.dp))
                    .clickable { }
                    .padding(vertical = 6.dp)
            ) {
                PdfMenuRow(LucideSearch, "Buscar en el texto") {
                    menuOpen = false
                    searchOpen = true
                }
                val fieldCount = info?.fields?.size ?: 0
                PdfMenuRow(LucideTextCursorInput, if (fieldCount > 0) "Formularios ($fieldCount)" else "Formularios") {
                    menuOpen = false
                    fieldsSheetOpen = true
                }
                PdfMenuRow(LucideFiles, "Organizar páginas") {
                    menuOpen = false
                    organizerOpen = true
                }
                PdfMenuRow(LucideEye, "Abrir con otra app") {
                    menuOpen = false
                    onOpenExternal()
                }
                PdfMenuRow(LucideDownload, "Descargar a una carpeta") {
                    menuOpen = false
                    onDownload()
                }
            }
        }

        // ---------------------------------------------- organizador de páginas
        if (organizerOpen && session != null && info != null) {
            PdfOrganizer(
                info = info!!,
                version = version,
                session = session!!,
                busy = busyLabel != null,
                onClose = { organizerOpen = false },
                onAddPdfs = { appendLauncher.launch(arrayOf("application/pdf")) },
                onRotate = { index, delta -> rotatePageAt(index, delta) },
                onMove = { from, to -> movePage(from, to) },
                onDelete = { index -> deletePageAt(index) },
                onExtract = { indices -> extractPagesToCloud(indices) }
            )
        }

        // ------------------------------------------------ hoja de formularios
        if (fieldsSheetOpen && info != null) {
            PdfFieldsSheet(
                fields = info!!.fields,
                onDismiss = { fieldsSheetOpen = false },
                onPick = { field ->
                    fieldsSheetOpen = false
                    val page = field.pageIndex
                    if (page >= 0) goToPage(page)
                    activeField = field
                }
            )
        }

        // --------------------------------------------------- indicador de trabajo
        if (busyLabel != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable { },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(PdfUiColors.surface)
                        .border(1.dp, PdfUiColors.border, RoundedCornerShape(16.dp))
                        .padding(horizontal = 22.dp, vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
                    Text(busyLabel ?: "", color = PdfUiColors.text, fontSize = 12.sp)
                }
            }
        }
    }

    // ------------------------------------------------------------- diálogos
    if (jumpDialog) {
        val pageCount = info?.pageCount ?: 0
        PdfJumpDialog(
            pageCount = pageCount,
            current = pageIndex + 1,
            onDismiss = { jumpDialog = false },
            onJump = { page ->
                jumpDialog = false
                goToPage(page - 1)
            }
        )
    }

    if (passwordDialog) {
        PdfPasswordDialog(
            fileName = node.name,
            error = passwordError,
            busy = passwordBusy,
            onDismiss = {
                if (!passwordBusy) {
                    passwordDialog = false
                    if (loadError == null) loadError = "Este PDF está protegido con contraseña."
                }
            },
            onConfirm = { input ->
                passwordError = null
                scope.launch { openSession(input) }
            }
        )
    }

    if (saveDialog) {
        PdfSaveDialog(
            baseName = baseName,
            hasOriginal = originalName.isNotBlank(),
            initiallyProtected = info?.encrypted == true,
            initialPassword = openPassword.orEmpty(),
            onDismiss = { if (busyLabel == null) saveDialog = false },
            onSaveCopy = { name, password -> savePdfToCloud(name, replace = false, protectWith = password) },
            onReplace = { password -> savePdfToCloud(originalName, replace = true, protectWith = password) }
        )
    }

    pendingText?.let { mark ->
        PdfTextInputDialog(
            title = "Añadir texto",
            hint = "Escribe el texto que quieres insertar en la página.",
            confirmLabel = "Insertar",
            onDismiss = { pendingText = null },
            onConfirm = { text ->
                pendingText = null
                val color = inkColor
                val page = mark.page
                runSession("Añadiendo texto…") { s ->
                    s.addText(page, text, mark.x, mark.y, color, 12f)
                    null
                }
            }
        )
    }

    pendingNote?.let { mark ->
        PdfTextInputDialog(
            title = "Añadir nota",
            hint = "La nota se dibuja como un recuadro amarillo en la página.",
            confirmLabel = "Añadir nota",
            onDismiss = { pendingNote = null },
            onConfirm = { text ->
                pendingNote = null
                val page = mark.page
                runSession("Añadiendo nota…") { s ->
                    s.addNote(page, text, mark.x, mark.y)
                    null
                }
            }
        )
    }

    activeField?.let { field ->
        PdfFieldDialog(
            field = field,
            onDismiss = { activeField = null },
            onSave = { value ->
                activeField = null
                runSession("Aplicando formulario…") { s -> s.setFieldValue(field.name, value) }
            }
        )
    }

    if (signaturePadOpen) {
        PdfSignaturePadDialog(
            onDismiss = { signaturePadOpen = false },
            onSave = { bytes ->
                signaturePng = bytes
                signaturePadOpen = false
                scope.launch(Dispatchers.IO) {
                    runCatching { File(context.filesDir, "pdf_signature.png").writeBytes(bytes) }
                }
                tool = PdfTool.Signature
                notify("Firma lista. Toca la página para colocarla.")
            }
        )
    }
}

// =========================================================== geometría/tap

private class PageGeometry(
    val canvasW: Float,
    val canvasH: Float,
    val bmpW: Float,
    val bmpH: Float,
    val viewRotation: Int,
    val zoom: Float,
    val panX: Float,
    val panY: Float
) {
    private val swap: Boolean = viewRotation == 90 || viewRotation == 270
    private val visualBmpW: Float = if (swap) bmpH else bmpW
    private val visualBmpH: Float = if (swap) bmpW else bmpH
    private val fit: Float =
        if (canvasW > 0f && canvasH > 0f && visualBmpW > 0f && visualBmpH > 0f) {
            min(canvasW / visualBmpW, canvasH / visualBmpH)
        } else 1f
    val unW: Float = bmpW * fit * zoom
    val unH: Float = bmpH * fit * zoom
    val pageCx: Float = canvasW / 2f + panX
    val pageCy: Float = canvasH / 2f + panY

    fun normToCanvas(nx: Float, ny: Float): Offset {
        val ux = (nx - 0.5f) * unW
        val uy = (ny - 0.5f) * unH
        val rad = Math.toRadians(viewRotation.toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        return Offset(pageCx + ux * c - uy * s, pageCy + ux * s + uy * c)
    }

    fun canvasToNorm(x: Float, y: Float): Offset? {
        if (unW <= 0f || unH <= 0f) return null
        val px = x - pageCx
        val py = y - pageCy
        val rad = Math.toRadians(-viewRotation.toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        val ux = px * c - py * s
        val uy = px * s + py * c
        val nx = ux / unW + 0.5f
        val ny = uy / unH + 0.5f
        if (nx < -0.03f || nx > 1.03f || ny < -0.03f || ny > 1.03f) return null
        return Offset(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f))
    }

    fun clampPan(candidate: Offset, z: Float = zoom): Offset {
        val vw = visualBmpW * fit * z
        val vh = visualBmpH * fit * z
        val maxX = ((vw - canvasW) / 2f).coerceAtLeast(0f)
        val maxY = ((vh - canvasH) / 2f).coerceAtLeast(0f)
        return Offset(candidate.x.coerceIn(-maxX, maxX), candidate.y.coerceIn(-maxY, maxY))
    }
}

private fun panToKeepNormAt(
    norm: Offset,
    target: Offset,
    zNew: Float,
    canvasW: Float,
    canvasH: Float,
    bmpW: Float,
    bmpH: Float,
    rotation: Int
): Offset {
    val geo = PageGeometry(canvasW, canvasH, bmpW, bmpH, rotation, zNew, 0f, 0f)
    val ux = (norm.x - 0.5f) * geo.unW
    val uy = (norm.y - 0.5f) * geo.unH
    val rad = Math.toRadians(rotation.toDouble())
    val c = cos(rad).toFloat()
    val s = sin(rad).toFloat()
    val rx = ux * c - uy * s
    val ry = ux * s + uy * c
    val candidate = Offset(target.x - rx - canvasW / 2f, target.y - ry - canvasH / 2f)
    return geo.clampPan(candidate, zNew)
}

private data class PendingMark(val page: Int, val x: Float, val y: Float)

private data class PdfSearchHit(val page: Int, val snippet: String)

private val COMBINING_MARKS = Regex("\\p{Mn}+")

private fun normalizeWithMap(src: String): Pair<String, IntArray> {
    val sb = StringBuilder(src.length)
    val map = ArrayList<Int>(src.length)
    var i = 0
    while (i < src.length) {
        val cp = src.codePointAt(i)
        val step = Character.charCount(cp)
        val piece = src.substring(i, i + step)
        val decomposed = Normalizer.normalize(piece.lowercase(), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
        for (ch in decomposed) {
            sb.append(ch)
            map.add(i + step)
        }
        i += step
    }
    return sb.toString() to map.toIntArray()
}

private fun findSearchHits(texts: List<String>, query: String): List<PdfSearchHit> {
    val (needle, _) = normalizeWithMap(query.trim())
    if (needle.isEmpty()) return emptyList()
    val hits = ArrayList<PdfSearchHit>()
    val ws = Regex("\\s+")
    texts.forEachIndexed { pageIdx, text ->
        if (text.isBlank()) return@forEachIndexed
        val (hay, map) = normalizeWithMap(text)
        var from = 0
        var count = 0
        while (count < 25) {
            val at = hay.indexOf(needle, from)
            if (at < 0) break
            val endNorm = at + needle.length
            val origStart = if (map.isNotEmpty()) map[at.coerceIn(0, map.lastIndex)] else at
            val origEnd = if (map.isNotEmpty()) map[(endNorm - 1).coerceIn(0, map.lastIndex)] else endNorm
            val start = (origStart - 40).coerceAtLeast(0)
            val end = (origEnd + 70).coerceAtMost(text.length)
            val snippet = ws.replace(text.substring(start, end), " ").trim()
            val decorated = buildString {
                if (start > 0) append('…')
                append(snippet)
                if (end < text.length) append('…')
            }
            hits.add(PdfSearchHit(pageIdx, decorated))
            from = endNorm
            count++
        }
    }
    return hits
}

private fun DrawScope.drawPolyline(points: List<Offset>, color: Color, widthPx: Float, alpha: Float = 1f) {
    if (points.isEmpty()) return
    val c = color.copy(alpha = alpha.coerceIn(0f, 1f))
    if (points.size == 1) {
        drawCircle(color = c, radius = widthPx / 2f, center = points[0])
        return
    }
    val path = Path()
    path.moveTo(points[0].x, points[0].y)
    for (i in 1 until points.size) {
        path.lineTo(points[i].x, points[i].y)
    }
    drawPath(
        path = path,
        color = c,
        style = Stroke(width = widthPx.coerceAtLeast(1f), cap = StrokeCap.Round, join = StrokeJoin.Round)
    )
}

// ============================================================ búsqueda

@Composable
private fun PdfSearchPanel(
    query: String,
    onQueryChange: (String) -> Unit,
    loading: Boolean,
    ran: Boolean,
    results: List<PdfSearchHit>,
    onPick: (PdfSearchHit) -> Unit,
    onClose: () -> Unit
) {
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
                placeholder = { Text("Buscar en el PDF", color = PdfUiColors.subtle, fontSize = 13.sp) },
                leadingIcon = { Icon(LucideSearch, contentDescription = null, tint = PdfUiColors.muted, modifier = Modifier.size(18.dp)) },
                textStyle = androidx.compose.ui.text.TextStyle(color = PdfUiColors.text, fontSize = 13.sp),
                colors = pdfFieldColors(),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f)
            )
            PdfIconButton(LucideX, "Cerrar búsqueda", onClick = onClose)
        }
        Box(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            when {
                query.trim().length < 2 -> Text(
                    "Escribe al menos 2 letras para buscar.",
                    color = PdfUiColors.muted,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
                loading -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(vertical = 6.dp)
                ) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    Text("Buscando…", color = PdfUiColors.muted, fontSize = 12.sp)
                }
                ran && results.isEmpty() -> Text(
                    "Sin resultados en este PDF.",
                    color = PdfUiColors.muted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
                results.isNotEmpty() -> LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 210.dp)
                ) {
                    items(results.size) { idx ->
                        val hit = results[idx]
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onPick(hit) }
                                .padding(horizontal = 6.dp, vertical = 7.dp)
                        ) {
                            Text("Página ${hit.page + 1}", color = Color(0xFF60A5FA), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                hit.snippet,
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

// ========================================================== organizador

@Composable
private fun PdfOrganizer(
    info: PdfDocumentInfo,
    version: Int,
    session: PdfSession,
    busy: Boolean,
    onClose: () -> Unit,
    onAddPdfs: () -> Unit,
    onRotate: (Int, Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onDelete: (Int) -> Unit,
    onExtract: (List<Int>) -> Unit
) {
    var selected by remember { mutableStateOf<Set<Int>>(emptySet()) }
    LaunchedEffect(info.pageCount) {
        selected = selected.filter { it in 0 until info.pageCount }.toSet()
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PdfUiColors.bg)
            .clickable { }
    ) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                PdfIconButton(LucideX, "Volver al visor", onClick = onClose)
                Column(Modifier.weight(1f).padding(start = 2.dp)) {
                    Text("Organizar páginas", color = PdfUiColors.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "${info.pageCount} página${if (info.pageCount == 1) "" else "s"}",
                        color = PdfUiColors.muted,
                        fontSize = 11.sp
                    )
                }
                PdfIconButton(LucideFilePlus, "Añadir PDF", enabled = !busy, onClick = onAddPdfs)
                PdfIconButton(LucideCheck, "Listo", enabled = !busy, onClick = onClose)
            }
            Text(
                "Toca las casillas para elegir qué páginas extraer. Las flechas reordenan; los giros y el borrado se aplican al documento.",
                color = PdfUiColors.muted,
                fontSize = 11.sp,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)
            )
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(info.pageCount) { index ->
                    val page = info.pages[index]
                    val isSelected = index in selected
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(PdfUiColors.surface)
                            .border(
                                1.dp,
                                if (isSelected) Color(0xFF3B82F6) else PdfUiColors.border,
                                RoundedCornerShape(14.dp)
                            )
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(if (isSelected) Color(0xFF2563EB) else PdfUiColors.surfaceAlt)
                                .border(1.dp, if (isSelected) Color(0xFF2563EB) else PdfUiColors.border, CircleShape)
                                .clickable(enabled = !busy) {
                                    selected = if (isSelected) selected - index else selected + index
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (isSelected) {
                                Icon(LucideCheck, contentDescription = "Seleccionada", tint = Color.White, modifier = Modifier.size(14.dp))
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .width(58.dp)
                                .height(80.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color.White),
                            contentAlignment = Alignment.Center
                        ) {
                            PdfPageThumb(session = session, index = index, version = version)
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Página ${index + 1}",
                                color = PdfUiColors.text,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                "${page.widthPt.roundToInt()} × ${page.heightPt.roundToInt()} pt · ${page.rotation}°",
                                color = PdfUiColors.subtle,
                                fontSize = 10.sp
                            )
                            Spacer(Modifier.height(4.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                                PdfIconButton(LucideRotateCcw, "Girar a la izquierda", enabled = !busy, size = 32) {
                                    onRotate(index, -90)
                                }
                                PdfIconButton(LucideRotateCw, "Girar a la derecha", enabled = !busy, size = 32) {
                                    onRotate(index, 90)
                                }
                                PdfIconButton(
                                    LucideArrowUp,
                                    "Subir",
                                    enabled = !busy && index > 0,
                                    size = 32
                                ) {
                                    selected = emptySet()
                                    onMove(index, index - 1)
                                }
                                PdfIconButton(
                                    LucideArrowDown,
                                    "Bajar",
                                    enabled = !busy && index < info.pageCount - 1,
                                    size = 32
                                ) {
                                    selected = emptySet()
                                    onMove(index, index + 1)
                                }
                                PdfIconButton(
                                    LucideTrash2,
                                    "Borrar página",
                                    enabled = !busy && info.pageCount > 1,
                                    size = 32,
                                    tint = PdfUiColors.danger
                                ) {
                                    selected = emptySet()
                                    onDelete(index)
                                }
                            }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = if (selected.isEmpty()) "Sin páginas seleccionadas" else "${selected.size} seleccionada${if (selected.size == 1) "" else "s"}",
                    color = PdfUiColors.muted,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        val picked = selected.sorted()
                        selected = emptySet()
                        onExtract(picked)
                    },
                    enabled = selected.isNotEmpty() && !busy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF2563EB),
                        contentColor = Color.White,
                        disabledContainerColor = PdfUiColors.surfaceAlt,
                        disabledContentColor = PdfUiColors.subtle
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Extraer páginas", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun PdfPageThumb(session: PdfSession, index: Int, version: Int) {
    val thumb by produceState<Bitmap?>(initialValue = null, session, index, version) {
        value = session.renderThumbnail(index)
    }
    val bmp = thumb
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().padding(2.dp)
        )
    } else {
        CircularProgressIndicator(color = Color(0xFF94A3B8), strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
    }
}

// ====================================================== hoja de formularios

@Composable
private fun PdfFieldsSheet(
    fields: List<PdfFieldInfo>,
    onDismiss: () -> Unit,
    onPick: (PdfFieldInfo) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable { onDismiss() }
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .background(PdfUiColors.surface)
                .border(1.dp, PdfUiColors.border, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .clickable { }
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(LucideTextCursorInput, contentDescription = null, tint = PdfUiColors.muted, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Formularios", color = PdfUiColors.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                PdfIconButton(LucideX, "Cerrar", onClick = onDismiss)
            }
            Spacer(Modifier.height(4.dp))
            if (fields.isEmpty()) {
                Text(
                    "Este PDF no tiene campos de formulario rellenables.",
                    color = PdfUiColors.muted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                Text(
                    "Toca un campo para rellenarlo. También puedes tocar directamente los recuadros azules de la página.",
                    color = PdfUiColors.muted,
                    fontSize = 11.sp
                )
                Spacer(Modifier.height(6.dp))
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
                    items(fields.size) { idx ->
                        val field = fields[idx]
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onPick(field) }
                                .padding(horizontal = 6.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    field.label,
                                    color = PdfUiColors.text,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${fieldTypeLabel(field.type)} · ${fieldValueLabel(field)}",
                                    color = PdfUiColors.muted,
                                    fontSize = 11.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (field.readOnly) {
                                Text("Solo lectura", color = PdfUiColors.subtle, fontSize = 10.sp)
                            } else {
                                Text("Rellenar", color = Color(0xFF60A5FA), fontSize = 11.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

// ================================================================ diálogos

@Composable
private fun PdfDialogShell(
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(PdfUiColors.surface)
                .border(1.dp, PdfUiColors.border, RoundedCornerShape(20.dp))
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            content = content
        )
    }
}

@Composable
private fun pdfFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = PdfUiColors.text,
    unfocusedTextColor = PdfUiColors.text,
    disabledTextColor = PdfUiColors.muted,
    cursorColor = Color(0xFF60A5FA),
    focusedBorderColor = Color(0xFF60A5FA),
    unfocusedBorderColor = PdfUiColors.border,
    disabledBorderColor = PdfUiColors.border.copy(alpha = 0.5f),
    focusedLabelColor = PdfUiColors.muted,
    unfocusedLabelColor = PdfUiColors.muted,
    focusedPlaceholderColor = PdfUiColors.subtle,
    unfocusedPlaceholderColor = PdfUiColors.subtle,
    focusedContainerColor = Color.Transparent,
    unfocusedContainerColor = Color.Transparent,
    disabledContainerColor = Color.Transparent
)

@Composable
private fun PdfJumpDialog(
    pageCount: Int,
    current: Int,
    onDismiss: () -> Unit,
    onJump: (Int) -> Unit
) {
    var value by remember { mutableStateOf(current.toString()) }
    val parsed = value.trim().toIntOrNull()
    val valid = parsed != null && parsed in 1..pageCount
    PdfDialogShell(onDismiss = onDismiss) {
        Text("Ir a la página", color = PdfUiColors.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Text("Este PDF tiene $pageCount páginas.", color = PdfUiColors.muted, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = value,
            onValueChange = { text -> value = text.filter { it.isDigit() }.take(5) },
            singleLine = true,
            label = { Text("Número de página", fontSize = 12.sp) },
            colors = pdfFieldColors(),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text("Cancelar", color = PdfUiColors.muted) }
            Spacer(Modifier.width(4.dp))
            Button(
                onClick = { parsed?.let { if (it in 1..pageCount) onJump(it) } },
                enabled = valid,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF2563EB),
                    contentColor = Color.White,
                    disabledContainerColor = PdfUiColors.surfaceAlt,
                    disabledContentColor = PdfUiColors.subtle
                ),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text("Ir", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun PdfTextInputDialog(
    title: String,
    hint: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var text by remember { mutableStateOf("") }
    PdfDialogShell(onDismiss = onDismiss) {
        Text(title, color = PdfUiColors.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(hint, color = PdfUiColors.muted, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            minLines = 3,
            maxLines = 6,
            placeholder = { Text("Escribe aquí…", color = PdfUiColors.subtle, fontSize = 13.sp) },
            textStyle = androidx.compose.ui.text.TextStyle(color = PdfUiColors.text, fontSize = 13.sp),
            colors = pdfFieldColors(),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text("Cancelar", color = PdfUiColors.muted) }
            Spacer(Modifier.width(4.dp))
            Button(
                onClick = {
                    val clean = text.trim()
                    if (clean.isNotEmpty()) onConfirm(clean)
                },
                enabled = text.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF2563EB),
                    contentColor = Color.White,
                    disabledContainerColor = PdfUiColors.surfaceAlt,
                    disabledContentColor = PdfUiColors.subtle
                ),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(confirmLabel, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun PdfPasswordDialog(
    fileName: String,
    error: String?,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var value by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    val canSubmit = value.isNotEmpty() && !busy
    PdfDialogShell(onDismiss = { if (!busy) onDismiss() }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(LucideKeyRound, contentDescription = null, tint = Color(0xFF60A5FA), modifier = Modifier.size(20.dp))
            Text("PDF protegido", color = PdfUiColors.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "«$fileName» está protegido con contraseña. Escríbela para abrirlo.",
            color = PdfUiColors.muted,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = value,
            onValueChange = { if (!busy) value = it },
            singleLine = true,
            label = { Text("Contraseña", fontSize = 12.sp) },
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable { visible = !visible }
                        .padding(8.dp)
                ) {
                    Icon(
                        LucideEye,
                        contentDescription = if (visible) "Ocultar contraseña" else "Mostrar contraseña",
                        tint = PdfUiColors.muted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            },
            isError = error != null,
            colors = pdfFieldColors(),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        )
        if (error != null) {
            Spacer(Modifier.height(5.dp))
            Text(error, color = PdfUiColors.danger, fontSize = 11.sp)
        }
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancelar", color = PdfUiColors.muted) }
            Spacer(Modifier.width(4.dp))
            Button(
                onClick = { if (value.isNotEmpty() && !busy) onConfirm(value) },
                enabled = canSubmit,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF2563EB),
                    contentColor = Color.White,
                    disabledContainerColor = PdfUiColors.surfaceAlt,
                    disabledContentColor = PdfUiColors.subtle
                ),
                shape = RoundedCornerShape(10.dp)
            ) {
                if (busy) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                } else {
                    Text("Abrir", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun PdfSaveDialog(
    baseName: String,
    hasOriginal: Boolean,
    initiallyProtected: Boolean,
    initialPassword: String,
    onDismiss: () -> Unit,
    onSaveCopy: (String, String?) -> Unit,
    onReplace: (String?) -> Unit
) {
    var copyName by remember { mutableStateOf("$baseName (editado).pdf") }
    var protect by remember { mutableStateOf(initiallyProtected) }
    var password by remember { mutableStateOf(initialPassword) }
    var confirm by remember { mutableStateOf(initialPassword) }
    var showPassword by remember { mutableStateOf(false) }
    val passwordError = when {
        !protect -> null
        password.isEmpty() -> "Escribe una contraseña."
        confirm != password -> "Las contraseñas no coinciden."
        else -> null
    }
    val canSave = copyName.isNotBlank() && passwordError == null
    val effectivePassword = if (protect) password else null
    PdfDialogShell(onDismiss = onDismiss) {
        Text("Guardar PDF", color = PdfUiColors.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(
            "Los cambios están en una copia de trabajo. Elige cómo guardarlos en TGPlusDrive; la subida continúa en segundo plano.",
            color = PdfUiColors.muted,
            fontSize = 11.sp
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = copyName,
            onValueChange = { copyName = it },
            singleLine = true,
            label = { Text("Nombre de la copia", fontSize = 12.sp) },
            colors = pdfFieldColors(),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(Modifier.weight(1f)) {
                Text("Proteger con contraseña", color = PdfUiColors.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Text(
                    if (initiallyProtected && protect)
                        "Se mantiene la contraseña con la que se abrió el PDF. Desmarca para quitarla."
                    else
                        "Se pedirá al abrir el PDF (cifrado AES-256).",
                    color = PdfUiColors.muted,
                    fontSize = 10.sp
                )
            }
            Switch(
                checked = protect,
                onCheckedChange = { protect = it },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = Color(0xFF2563EB),
                    uncheckedThumbColor = PdfUiColors.muted,
                    uncheckedTrackColor = PdfUiColors.surfaceAlt,
                    uncheckedBorderColor = PdfUiColors.border
                )
            )
        }
        if (protect) {
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                singleLine = true,
                label = { Text("Contraseña", fontSize = 12.sp) },
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { showPassword = !showPassword }
                            .padding(8.dp)
                    ) {
                        Icon(
                            LucideEye,
                            contentDescription = if (showPassword) "Ocultar contraseña" else "Mostrar contraseña",
                            tint = PdfUiColors.muted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                },
                colors = pdfFieldColors(),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = confirm,
                onValueChange = { confirm = it },
                singleLine = true,
                label = { Text("Repetir contraseña", fontSize = 12.sp) },
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                colors = pdfFieldColors(),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )
            if (passwordError != null) {
                Spacer(Modifier.height(5.dp))
                Text(passwordError, color = PdfUiColors.danger, fontSize = 11.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = { onSaveCopy(copyName, effectivePassword) },
            enabled = canSave,
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xFF2563EB),
                contentColor = Color.White,
                disabledContainerColor = PdfUiColors.surfaceAlt,
                disabledContentColor = PdfUiColors.subtle
            ),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Guardar copia", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        }
        if (hasOriginal) {
            Spacer(Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(PdfUiColors.danger.copy(alpha = if (canSave) 0.12f else 0.05f))
                    .border(1.dp, PdfUiColors.danger.copy(alpha = if (canSave) 0.45f else 0.2f), RoundedCornerShape(12.dp))
                    .clickable(enabled = canSave) { onReplace(effectivePassword) }
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Column {
                    Text("Reemplazar el archivo original", color = PdfUiColors.danger, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "Se sube esta versión con el mismo nombre y el archivo actual pasa a la papelera al terminar.",
                        color = PdfUiColors.muted,
                        fontSize = 10.sp
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text("Cancelar", color = PdfUiColors.muted) }
        }
    }
}

@Composable
private fun PdfFieldDialog(
    field: PdfFieldInfo,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var text by remember(field.name) { mutableStateOf(field.value) }
    var checked by remember(field.name) { mutableStateOf(field.checked) }
    var selected by remember(field.name) { mutableStateOf(field.value) }
    val editable = !field.readOnly
    val hasOptions = field.options.isNotEmpty()
    PdfDialogShell(onDismiss = onDismiss) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(field.label, color = PdfUiColors.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    fieldTypeLabel(field.type) + if (field.readOnly) " · solo lectura" else "",
                    color = PdfUiColors.muted,
                    fontSize = 11.sp
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        when {
            field.type == PdfFieldType.Checkbox -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(PdfUiColors.surfaceAlt)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Marcar casilla", color = PdfUiColors.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Switch(
                        checked = checked,
                        onCheckedChange = { if (editable) checked = it },
                        enabled = editable,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = Color(0xFF2563EB),
                            uncheckedThumbColor = PdfUiColors.muted,
                            uncheckedTrackColor = PdfUiColors.surfaceHigh,
                            uncheckedBorderColor = PdfUiColors.border,
                            disabledCheckedThumbColor = Color.White.copy(alpha = 0.7f),
                            disabledCheckedTrackColor = Color(0xFF2563EB).copy(alpha = 0.5f),
                            disabledUncheckedThumbColor = PdfUiColors.subtle,
                            disabledUncheckedTrackColor = PdfUiColors.surfaceAlt
                        )
                    )
                }
            }
            field.type == PdfFieldType.Radio || field.type == PdfFieldType.Choice -> {
                if (!hasOptions) {
                    OutlinedTextField(
                        value = selected,
                        onValueChange = { if (editable) selected = it },
                        enabled = editable,
                        singleLine = true,
                        placeholder = { Text("(sin opciones)", color = PdfUiColors.subtle, fontSize = 12.sp) },
                        textStyle = androidx.compose.ui.text.TextStyle(color = PdfUiColors.text, fontSize = 13.sp),
                        colors = pdfFieldColors(),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
                        items(field.options.size) { idx ->
                            val option = field.options[idx]
                            val isSelected = selected == option.value
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isSelected) Color(0xFF2563EB).copy(alpha = 0.18f) else Color.Transparent)
                                    .clickable(enabled = editable) { selected = option.value }
                                    .padding(horizontal = 10.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(18.dp)
                                        .border(1.5.dp, if (isSelected) Color(0xFF60A5FA) else PdfUiColors.border, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isSelected) {
                                        Box(Modifier.size(10.dp).clip(CircleShape).background(Color(0xFF60A5FA)))
                                    }
                                }
                                Spacer(Modifier.width(9.dp))
                                Text(option.label, color = PdfUiColors.text, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
            field.type == PdfFieldType.Button || field.type == PdfFieldType.Other -> {
                Text(
                    field.value.takeIf { it.isNotBlank() } ?: "Este campo no se puede editar.",
                    color = PdfUiColors.text,
                    fontSize = 13.sp
                )
            }
            else -> {
                OutlinedTextField(
                    value = text,
                    onValueChange = { if (editable) text = it },
                    enabled = editable,
                    singleLine = !field.multiline,
                    minLines = if (field.multiline) 2 else 1,
                    maxLines = if (field.multiline) 6 else 1,
                    placeholder = { Text("(vacío)", color = PdfUiColors.subtle, fontSize = 13.sp) },
                    textStyle = androidx.compose.ui.text.TextStyle(color = PdfUiColors.text, fontSize = 13.sp),
                    colors = pdfFieldColors(),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text(if (editable) "Cancelar" else "Cerrar", color = PdfUiColors.muted) }
            if (editable) {
                Spacer(Modifier.width(4.dp))
                Button(
                    onClick = {
                        val value = when {
                            field.type == PdfFieldType.Checkbox -> if (checked) "1" else "0"
                            field.type == PdfFieldType.Radio || field.type == PdfFieldType.Choice -> selected
                            field.type == PdfFieldType.Button || field.type == PdfFieldType.Other -> field.value
                            else -> text
                        }
                        onSave(value)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB), contentColor = Color.White),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Guardar", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

// ========================================================== pad de firma

@Composable
private fun PdfSignaturePadDialog(
    onDismiss: () -> Unit,
    onSave: (ByteArray) -> Unit
) {
    val density = LocalDensity.current
    var padSize by remember { mutableStateOf(IntSize.Zero) }
    var strokes by remember { mutableStateOf<List<List<Offset>>>(emptyList()) }
    var live by remember { mutableStateOf<List<Offset>>(emptyList()) }
    val strokePx = with(density) { 3.6.dp.toPx() }

    fun exportPng(): ByteArray? {
        val w = padSize.width
        val h = padSize.height
        if (w <= 0 || h <= 0 || strokes.isEmpty()) return null
        val full = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(full)
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.BLACK
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = strokePx.coerceAtLeast(2f)
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.BLACK
            style = Paint.Style.FILL
        }
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = Float.MIN_VALUE
        var maxY = Float.MIN_VALUE
        for (stroke in strokes) {
            if (stroke.isEmpty()) continue
            if (stroke.size == 1) {
                val p = stroke[0]
                canvas.drawCircle(p.x, p.y, strokePx / 2f, dotPaint)
            } else {
                val path = AndroidPath()
                for ((i, p) in stroke.withIndex()) {
                    if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
                }
                canvas.drawPath(path, strokePaint)
            }
            for (p in stroke) {
                minX = min(minX, p.x)
                minY = min(minY, p.y)
                maxX = max(maxX, p.x)
                maxY = max(maxY, p.y)
            }
        }
        if (minX > maxX || minY > maxY) return null
        val pad = strokePx * 2.5f
        val left = (minX - pad).coerceIn(0f, (w - 1).toFloat()).toInt()
        val top = (minY - pad).coerceIn(0f, (h - 1).toFloat()).toInt()
        val right = (maxX + pad).coerceIn((left + 1).toFloat(), w.toFloat()).toInt()
        val bottom = (maxY + pad).coerceIn((top + 1).toFloat(), h.toFloat()).toInt()
        if (right - left < 4 || bottom - top < 4) return null
        var cropped = Bitmap.createBitmap(full, left, top, right - left, bottom - top)
        if (cropped.width > 900) {
            val newH = (cropped.height * 900f / cropped.width).roundToInt().coerceAtLeast(1)
            cropped = Bitmap.createScaledBitmap(cropped, 900, newH, true)
        }
        val out = ByteArrayOutputStream()
        cropped.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(PdfUiColors.surface)
                .border(1.dp, PdfUiColors.border, RoundedCornerShape(20.dp))
                .padding(16.dp)
        ) {
            Text("Dibujar firma", color = PdfUiColors.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(
                "Firma con el dedo dentro del recuadro. Se guardará en este teléfono para reutilizarla.",
                color = PdfUiColors.muted,
                fontSize = 11.sp
            )
            Spacer(Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(210.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White)
                    .border(1.dp, PdfUiColors.border, RoundedCornerShape(12.dp))
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .onSizeChanged { padSize = it }
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val pts = ArrayList<Offset>()
                                pts.add(down.position)
                                live = pts.toList()
                                var active = true
                                while (active) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id }
                                    if (change == null || !change.pressed) {
                                        active = false
                                        break
                                    }
                                    pts.add(change.position)
                                    live = pts.toList()
                                    change.consume()
                                }
                                live = emptyList()
                                if (pts.size >= 1) {
                                    val finalized = if (pts.size == 1) {
                                        listOf(pts[0], pts[0] + Offset(0.8f, 0.8f))
                                    } else pts
                                    strokes = strokes + listOf(finalized)
                                }
                            }
                        }
                ) {
                    val ink = Color(0xFF111827)
                    for (stroke in strokes) {
                        drawPolyline(stroke, ink, strokePx)
                    }
                    if (live.isNotEmpty()) {
                        drawPolyline(live, ink, strokePx)
                    }
                }
                if (strokes.isEmpty() && live.isEmpty()) {
                    Text(
                        "Dibuja tu firma aquí",
                        color = Color(0xFF94A3B8),
                        fontSize = 12.sp,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = { strokes = emptyList() },
                    enabled = strokes.isNotEmpty()
                ) {
                    Text("Borrar", color = if (strokes.isEmpty()) PdfUiColors.subtle else PdfUiColors.muted)
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Cancelar", color = PdfUiColors.muted) }
                Spacer(Modifier.width(4.dp))
                Button(
                    onClick = {
                        val bytes = exportPng()
                        if (bytes != null) onSave(bytes)
                    },
                    enabled = strokes.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF2563EB),
                        contentColor = Color.White,
                        disabledContainerColor = PdfUiColors.surfaceAlt,
                        disabledContentColor = PdfUiColors.subtle
                    ),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Usar firma", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

// ============================================================ controles UI

@Composable
private fun PdfIconButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    size: Int = 34,
    tint: Color = PdfUiColors.text,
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
            tint = if (enabled) tint else PdfUiColors.subtle.copy(alpha = 0.55f),
            modifier = Modifier.size((size * 0.5f).dp)
        )
    }
}

@Composable
private fun PdfToolChip(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    val accent = Color(0xFF60A5FA)
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color(0xFF2563EB).copy(alpha = 0.25f) else PdfUiColors.surfaceAlt.copy(alpha = 0.85f))
            .border(
                1.dp,
                if (selected) accent.copy(alpha = 0.75f) else PdfUiColors.border.copy(alpha = 0.45f),
                RoundedCornerShape(10.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (selected) accent else PdfUiColors.muted,
            modifier = Modifier.size(15.dp)
        )
        Text(
            label,
            color = if (selected) PdfUiColors.text else PdfUiColors.muted,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1
        )
    }
}

@Composable
private fun PdfMenuRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(icon, contentDescription = null, tint = PdfUiColors.muted, modifier = Modifier.size(17.dp))
        Text(label, color = PdfUiColors.text, fontSize = 13.sp)
    }
}

@Composable
private fun PdfTextButton(text: String, onClick: () -> Unit) {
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

