package com.tgplusdrive.app.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tgplusdrive.app.data.Category
import com.tgplusdrive.app.data.DriveNode
import com.tgplusdrive.app.data.DriveStore
import com.tgplusdrive.app.data.NodeKind
import com.tgplusdrive.app.data.TransferItem
import com.tgplusdrive.app.data.categoryOf
import com.tgplusdrive.app.data.formatSize
import com.tgplusdrive.app.telegram.TdCredentials
import com.tgplusdrive.app.telegram.TdDrive
import com.tgplusdrive.app.telegram.UploadTreeItem
import com.tgplusdrive.app.ui.components.DriveGrid
import com.tgplusdrive.app.ui.components.EmptyState
import com.tgplusdrive.app.ui.components.GdBottomBar
import com.tgplusdrive.app.ui.components.GdGlowBackground
import com.tgplusdrive.app.ui.components.GdHeader
import com.tgplusdrive.app.ui.components.GdTab
import com.tgplusdrive.app.ui.components.GdTitleBar
import com.tgplusdrive.app.ui.components.SelectionBar
import com.tgplusdrive.app.ui.components.ThumbBitmapCache
import com.tgplusdrive.app.ui.icons.LucideArrowUp
import com.tgplusdrive.app.ui.icons.LucideCloudUpload
import com.tgplusdrive.app.ui.icons.LucideFolder
import com.tgplusdrive.app.ui.icons.LucideFolderOpen
import com.tgplusdrive.app.ui.icons.LucideFolderPlus
import com.tgplusdrive.app.ui.icons.LucideFolderSync
import com.tgplusdrive.app.ui.icons.LucidePackageOpen
import com.tgplusdrive.app.ui.icons.LucidePlus
import com.tgplusdrive.app.ui.icons.LucideUpload
import com.tgplusdrive.app.ui.icons.LucideWrench
import com.tgplusdrive.app.ui.icons.LucideX
import com.tgplusdrive.app.ui.theme.Gd
import com.tgplusdrive.app.ui.theme.GdRadii
import com.tgplusdrive.app.ui.theme.GdTheme
import com.tgplusdrive.app.update.UpdateChecker
import com.tgplusdrive.app.update.UpdateInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private fun normalize(value: String): String =
    java.text.Normalizer.normalize(value.lowercase(), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")
        .trim()

/**
 * Mismo criterio que `compareNodes` del PC: carpetas siempre arriba (la del
 * respaldo automático anclada la primera) y luego fecha de creación más
 * reciente primero.
 */
private fun compareNodes(a: DriveNode, b: DriveNode): Int {
    if (a.kind != b.kind) return if (a.kind == NodeKind.Folder) -1 else 1
    if (a.kind == NodeKind.Folder && !a.trashed && !b.trashed) {
        val pinnedA = if (a.backup != null) 0 else 1
        val pinnedB = if (b.backup != null) 0 else 1
        if (pinnedA != pinnedB) return pinnedA - pinnedB
    }
    val byDate = b.createdAt.compareTo(a.createdAt)
    if (byDate != 0) return byDate
    return normalize(a.name).compareTo(normalize(b.name))
}

private fun matches(node: DriveNode, needle: String): Boolean {
    if (normalize(node.name).contains(needle)) return true
    val caption = node.caption ?: return false
    return normalize(caption).contains(needle)
}

private fun backupAncestorOf(nodes: List<DriveNode>, id: String): DriveNode? {
    var current = nodes.firstOrNull { it.id == id }
    val guard = HashSet<String>()
    while (current != null && guard.add(current.id)) {
        if (current.kind == NodeKind.Folder && current.backupFlag) return current
        current = current.parentId?.let { parentId -> nodes.firstOrNull { it.id == parentId } }
    }
    return null
}

private data class ViewerState(
    val node: DriveNode,
    val file: File? = null,
    val streamUrl: String? = null,
    val streamToken: String? = null,
    val loading: Boolean = true,
    val error: String? = null
)

private data class BackupConfirm(val ids: Set<String>, val permanent: Boolean, val step: Int = 1)

@Composable
fun GdApp(
    activity: Activity,
    drive: DriveStore,
    tdDrive: TdDrive,
    accountName: String?,
    dark: Boolean,
    accentId: String,
    syncing: Boolean,
    onSync: () -> Unit,
    onDarkChange: (Boolean) -> Unit,
    onAccentChange: (String) -> Unit,
    credentialsMasked: TdCredentials.Masked?,
    onSaveCredentials: (Int, String) -> Unit,
    onClearCredentials: suspend () -> Unit,
    onLogOut: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(GdTab.MyDrive) }
    var folderStack by remember { mutableStateOf(listOf<String>()) }
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var settingsOpen by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<DriveNode?>(null) }
    var createFolderOpen by remember { mutableStateOf(false) }
    var moveIds by remember { mutableStateOf<Set<String>?>(null) }
    var deleteConfirmIds by remember { mutableStateOf<Set<String>?>(null) }
    var backupConfirm by remember { mutableStateOf<BackupConfirm?>(null) }
    var transfersOpen by remember { mutableStateOf(false) }
    var fabOpen by remember { mutableStateOf(false) }
    var viewer by remember { mutableStateOf<ViewerState?>(null) }
    var uploadTarget by remember { mutableStateOf<String?>(null) }
    var pendingDownload by remember { mutableStateOf<Set<String>?>(null) }
    var updateOpen by remember { mutableStateOf(false) }
    var updateBusy by remember { mutableStateOf(false) }
    var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }

    fun checkUpdates(force: Boolean) {
        if (updateBusy) return
        updateBusy = true
        scope.launch {
            updateInfo = UpdateChecker.check(force)
            updateBusy = false
        }
    }

    fun openExternal(url: String?) {
        val target = url?.takeIf { it.isNotBlank() } ?: return
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
        }
    }

    // Avisos breves de la capa de datos (errores de subida, copiado, etc.).
    LaunchedEffect(Unit) {
        drive.messages.collect { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    val pickerFiles = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            val target = uploadTarget
            Toast.makeText(
                context,
                "Subiendo ${uris.size} archivo${if (uris.size == 1) "" else "s"}…",
                Toast.LENGTH_SHORT
            ).show()
            scope.launch {
                for (uri in uris) tdDrive.uploadFile(target, uri)
            }
        }
    }

    val pickerFolder = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            val target = uploadTarget
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            scope.launch {
                val (rootName, items) = withContext(Dispatchers.IO) {
                    collectTree(context, uri)
                }
                if (items.isEmpty()) {
                    Toast.makeText(context, "La carpeta está vacía", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "Subiendo carpeta «$rootName»…", Toast.LENGTH_SHORT).show()
                    tdDrive.uploadTree(target, items)
                }
            }
        }
    }

    val backupFolderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                tdDrive.configureAndroidBackup(uri)
                    .onSuccess { name ->
                        Toast.makeText(
                            context,
                            "Respaldo de «$name» activado. Se subirá a Mensajes guardados.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    .onFailure { error ->
                        Toast.makeText(
                            context,
                            "No se pudo activar el respaldo: ${error.message ?: "error"}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
            }
        }
    }

    val downloadFolderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        val ids = pendingDownload
        pendingDownload = null
        if (uri != null && ids != null && ids.isNotEmpty()) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            tdDrive.startSaveToFolder(ids, uri)
        }
    }

    // Aviso al terminar una sincronización manual o inicial.
    var wasLoading by remember { mutableStateOf(false) }
    LaunchedEffect(drive.loading) {
        if (wasLoading && !drive.loading) {
            val error = drive.error
            if (error == null) {
                Toast.makeText(
                    context,
                    "Índice actualizado · ${drive.nodes.size} elementos",
                    Toast.LENGTH_SHORT
                ).show()
            } else if (drive.nodes.isNotEmpty()) {
                Toast.makeText(context, "No se pudo actualizar el índice: $error", Toast.LENGTH_LONG).show()
            }
        }
        wasLoading = drive.loading
    }

    GdTheme(darkTheme = dark, accentId = accentId) {
        val colors = Gd.colors
        val accent = Gd.accent.accent

        fun ownerActive(node: DriveNode): Boolean = when (node.backupOwner ?: "pc") {
            "android" -> drive.androidBackupEnabled
            else -> drive.pcBackupEnabled
        }
        fun activeBackupAncestorOf(id: String): DriveNode? {
            var current = drive.nodes.firstOrNull { it.id == id }
            val guard = HashSet<String>()
            while (current != null && guard.add(current.id)) {
                if (current.kind == NodeKind.Folder && current.backupFlag && ownerActive(current)) {
                    return current
                }
                current = current.parentId?.let { parentId ->
                    drive.nodes.firstOrNull { it.id == parentId }
                }
            }
            return null
        }
        val isProtectedRoot: (DriveNode) -> Boolean = { node ->
            node.kind == NodeKind.Folder && node.backupFlag && ownerActive(node)
        }
        val insideBackup: (Set<String>) -> Boolean = { ids ->
            ids.any { id ->
                val node = drive.nodes.firstOrNull { it.id == id }
                node != null && !isProtectedRoot(node) && activeBackupAncestorOf(id) != null
            }
        }
        val showProtectedToast = {
            Toast.makeText(
                context,
                "La carpeta de respaldo está protegida. Desactiva el respaldo automático para modificarla.",
                Toast.LENGTH_LONG
            ).show()
        }

        fun closeViewer() {
            val current = viewer
            tdDrive.setActiveViewer(null)
            if (current != null) {
                current.streamToken?.let { token -> tdDrive.releaseStream(token) }
                val category = categoryOf(current.node)
                // Todas las categorías: al cerrar el visor se borra el original
                // descargado a TDLib (imágenes/PDF/texto) para que no se acumule.
                // En PDF se conserva la copia de `cache/open` (acotada por LRU)
                // por si otra app la sigue leyendo tras "Abrir fuera".
                tdDrive.cleanupViewerCache(current.node.id, keepOpen = category == Category.Pdf)
            }
            viewer = null
        }

        fun requestDownload(ids: Set<String>) {
            if (ids.isEmpty()) return
            pendingDownload = ids
            Toast.makeText(context, "Elige la carpeta de destino…", Toast.LENGTH_SHORT).show()
            downloadFolderPicker.launch(null)
        }

        fun openNode(node: DriveNode) {
            if (node.kind == NodeKind.Folder) {
                query = ""
                folderStack = folderStack + node.id
                selected = emptySet()
                return
            }
            if (node.storage == null) {
                Toast.makeText(context, "Este archivo no está en Telegram", Toast.LENGTH_SHORT).show()
                return
            }
            val target = node
            val category = categoryOf(target)
            val canPreview = when (category) {
                Category.Image, Category.Video, Category.Audio, Category.Pdf, Category.Docx -> true
                Category.Code, Category.Doc, Category.Sheet -> isTextLike(target)
                else -> false
            }
            if (!canPreview) {
                // Archivos comprimidos/binarios sin visor: en vez de descargarlos
                // a la caché y decir que no se pueden abrir, se pide la carpeta
                // de destino y se guardan directamente allí.
                Toast.makeText(context, "Elige la carpeta donde guardar «${target.name}»", Toast.LENGTH_LONG).show()
                requestDownload(setOf(target.id))
                return
            }
            if (viewer != null) closeViewer()
            tdDrive.setActiveViewer(target.id)
            val external = category == Category.Pdf
            if (category == Category.Video || category == Category.Audio) {
                // Streaming por rangos con libVLC: no se descarga el archivo completo.
                viewer = ViewerState(target, loading = true)
                scope.launch {
                    val result = tdDrive.openStream(target.id)
                    result
                        .onSuccess { handle ->
                            if (viewer?.node?.id == target.id) {
                                viewer = ViewerState(
                                    target,
                                    streamUrl = handle.url,
                                    streamToken = handle.token,
                                    loading = false
                                )
                            } else {
                                tdDrive.releaseStream(handle.token)
                                tdDrive.cleanupViewerCache(target.id)
                            }
                        }
                        .onFailure {
                            // Si no se puede transmitir, se intenta la descarga completa.
                            if (viewer?.node?.id == target.id) {
                                tdDrive.openFile(target.id)
                                    .onSuccess { file ->
                                        if (viewer?.node?.id == target.id) {
                                            viewer = ViewerState(target, file = file, loading = false)
                                        } else {
                                            tdDrive.cleanupViewerCache(target.id)
                                        }
                                    }
                                    .onFailure { error ->
                                        if (viewer?.node?.id == target.id) {
                                            viewer = ViewerState(target, loading = false, error = error.message ?: "Error")
                                        } else {
                                            tdDrive.cleanupViewerCache(target.id)
                                        }
                                    }
                            } else {
                                tdDrive.cleanupViewerCache(target.id)
                            }
                        }
                }
                return
            }
            viewer = ViewerState(target)
            scope.launch {
                val result = if (external) tdDrive.materializeNamed(target.id) else tdDrive.openFile(target.id)
                result
                    .onSuccess { file ->
                        if (viewer?.node?.id == target.id) viewer = ViewerState(target, file = file, loading = false)
                        else tdDrive.cleanupViewerCache(target.id)
                    }
                    .onFailure { error ->
                        if (viewer?.node?.id == target.id) {
                            viewer = ViewerState(target, loading = false, error = error.message ?: "Error")
                        } else {
                            tdDrive.cleanupViewerCache(target.id)
                        }
                    }
            }
        }

        fun requestTrash(ids: Set<String>) {
            if (ids.isEmpty()) return
            val nodes = drive.nodes.filter { it.id in ids }
            if (nodes.any(isProtectedRoot)) {
                showProtectedToast()
                return
            }
            if (insideBackup(ids)) {
                backupConfirm = BackupConfirm(ids, permanent = false)
                return
            }
            scope.launch { tdDrive.trashNodes(ids) }
            selected = selected - ids
            fabOpen = false
        }

        fun requestDeleteForever(ids: Set<String>) {
            if (ids.isEmpty()) return
            val nodes = drive.nodes.filter { it.id in ids }
            if (nodes.any(isProtectedRoot)) {
                showProtectedToast()
                return
            }
            if (insideBackup(ids)) {
                backupConfirm = BackupConfirm(ids, permanent = true)
                return
            }
            deleteConfirmIds = ids
        }

        // Atrás del teléfono: primero cierra el visor, luego quita la selección,
        // limpia el buscador, sube de carpeta o vuelve a Mi unidad.
        BackHandler(
            enabled = viewer != null || fabOpen || selected.isNotEmpty() || query.isNotEmpty() ||
                folderStack.isNotEmpty() || tab != GdTab.MyDrive
        ) {
            when {
                viewer != null -> closeViewer()
                fabOpen -> fabOpen = false
                selected.isNotEmpty() -> selected = emptySet()
                query.isNotEmpty() -> query = ""
                folderStack.isNotEmpty() -> folderStack = folderStack.dropLast(1)
                else -> tab = GdTab.MyDrive
            }
        }
        val currentFolder = folderStack.lastOrNull()
        val folderNode = currentFolder?.let { id -> drive.nodes.firstOrNull { it.id == id } }
        val folderName = folderNode?.name
        val needle = normalize(query)

        val base: List<DriveNode> = when {
            needle.isNotEmpty() -> drive.nodes
                .filter { !it.trashed && matches(it, needle) }
                .sortedWith(::compareNodes)
            tab == GdTab.MyDrive -> drive.nodes
                .filter { it.parentId == currentFolder && !it.trashed }
                .sortedWith(::compareNodes)
            tab == GdTab.Recent -> drive.nodes
                .filter { !it.trashed && it.kind == NodeKind.File }
                .sortedByDescending { it.updatedAt }
                .take(100)
            tab == GdTab.Starred -> drive.nodes
                .filter { it.starred && !it.trashed }
                .sortedWith(::compareNodes)
            tab == GdTab.Trash -> drive.nodes
                .filter { node ->
                    node.trashed && (node.parentId == null ||
                        drive.nodes.none { parent -> parent.id == node.parentId && parent.trashed })
                }
                .sortedWith { a, b ->
                    if (a.kind != b.kind) {
                        if (a.kind == NodeKind.Folder) -1 else 1
                    } else {
                        b.updatedAt.compareTo(a.updatedAt)
                    }
                }
            else -> emptyList()
        }
        val visible = base

        val title = when {
            needle.isNotEmpty() -> "Resultados"
            tab == GdTab.MyDrive -> folderName ?: "Mi unidad"
            else -> tab.label
        }
        val subtitle = when {
            needle.isNotEmpty() -> "${visible.size} " + if (visible.size == 1) "resultado" else "resultados"
            tab == GdTab.Trash -> "${visible.size} en la papelera"
            else -> "${visible.size} " + if (visible.size == 1) "elemento" else "elementos"
        }

        Box(Modifier.fillMaxSize()) {
            GdGlowBackground(dark)

            Column(Modifier.fillMaxSize()) {
                GdHeader(
                    query = query,
                    onQueryChange = { query = it },
                    onOpenTransfers = { transfersOpen = true },
                    transfers = drive.transfers.count {
                        it.status == "uploading" || it.status == "downloading"
                    }
                )

                GdTitleBar(
                    title = title,
                    subtitle = subtitle,
                    onBack = when {
                        needle.isNotEmpty() -> {
                            { query = ""; selected = emptySet() }
                        }
                        tab == GdTab.MyDrive && folderStack.isNotEmpty() -> {
                            { folderStack = folderStack.dropLast(1); selected = emptySet() }
                        }
                        tab != GdTab.MyDrive -> {
                            { tab = GdTab.MyDrive; selected = emptySet() }
                        }
                        else -> null
                    },
                    trailing = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            HeaderIconButton(
                                label = if (syncing) "Sincronizando y escaneando…" else "Sincronizar y escanear Mensajes guardados",
                                onClick = onSync,
                                enabled = !syncing
                            ) {
                                if (syncing) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(17.dp),
                                        color = accent,
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Icon(
                                        imageVector = LucideCloudUpload,
                                        contentDescription = "Sincronizar y escanear",
                                        tint = accent,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            }
                            HeaderIconButton(
                                label = "Buscar actualizaciones",
                                onClick = {
                                    updateOpen = true
                                    checkUpdates(force = false)
                                }
                            ) {
                                Box(Modifier.size(19.dp)) {
                                    Icon(
                                        imageVector = LucidePackageOpen,
                                        contentDescription = "Buscar actualizaciones",
                                        tint = Color(0xFFD97706),
                                        modifier = Modifier.size(19.dp)
                                    )
                                    if (updateInfo?.hasUpdate == true) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .size(11.dp)
                                                .clip(CircleShape)
                                                .background(Color(0xFFD97706)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = LucideArrowUp,
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier.size(8.dp)
                                            )
                                        }
                                    }
                                }
                            }
                            HeaderIconButton(
                                label = "Configuración",
                                onClick = { settingsOpen = true }
                            ) {
                                Icon(
                                    imageVector = LucideWrench,
                                    contentDescription = "Configuración",
                                    tint = colors.muted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                )

                Box(Modifier.weight(1f)) {
                    Column(Modifier.fillMaxSize()) {
                        if (folderNode != null && folderNode.backupFlag && ownerActive(folderNode)) {
                            val isPhoneBackup = (folderNode.backupOwner ?: "pc") == "android"
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 2.dp)
                                    .clip(RoundedCornerShape(GdRadii.control))
                                    .background(colors.surface)
                                    .border(1.dp, colors.border, RoundedCornerShape(GdRadii.control))
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = LucideFolderSync,
                                    contentDescription = null,
                                    tint = accent,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = if (isPhoneBackup) {
                                        "Carpeta de respaldo automático del teléfono: se actualiza desde este dispositivo y está protegida contra mover o borrar."
                                    } else {
                                        "Carpeta de respaldo automático: se actualiza desde el PC y está protegida contra mover o borrar."
                                    },
                                    color = colors.muted,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        Box(Modifier.weight(1f)) {
                            when {
                                drive.loading && visible.isEmpty() ->
                                    EmptyState("Leyendo tus Mensajes guardados…")
                                visible.isEmpty() && drive.error != null && drive.nodes.isEmpty() ->
                                    ErrorState(drive.error.orEmpty(), syncing, onSync)
                                visible.isEmpty() && tab == GdTab.Trash ->
                                    EmptyState("La papelera está vacía")
                                visible.isEmpty() && needle.isNotEmpty() ->
                                    EmptyState("Nada coincide con «$query»")
                                visible.isEmpty() && tab == GdTab.MyDrive && currentFolder == null ->
                                    EmptyState("Tu unidad está vacía. Pulsa + para subir archivos o crear una carpeta.")
                                visible.isEmpty() -> EmptyState("Esta carpeta está vacía")
                                else -> DriveGrid(
                                    nodes = visible,
                                    selected = selected,
                                    onOpen = { node -> openNode(node) },
                                    onSelect = { node ->
                                        selected = if (node.id in selected) selected - node.id else selected + node.id
                                    },
                                    onStar = { node ->
                                        scope.launch { tdDrive.setStarred(setOf(node.id), !node.starred) }
                                    },
                                    onRename = { node -> renameTarget = node },
                                    onMove = { node -> moveIds = setOf(node.id) },
                                    onTrash = { node -> requestTrash(setOf(node.id)) },
                                    onDownload = { node -> requestDownload(setOf(node.id)) },
                                    onRestore = { node ->
                                        scope.launch { tdDrive.restoreNodes(setOf(node.id)) }
                                        selected = selected - node.id
                                    },
                                    onDeleteForever = { node -> requestDeleteForever(setOf(node.id)) },
                                    loadThumb = { node -> tdDrive.thumbnailFile(node) }
                                )
                            }
                        }
                    }
                }

                GdBottomBar(current = tab) { next ->
                    if (next == GdTab.Settings) {
                        settingsOpen = true
                    } else {
                        tab = next
                        folderStack = emptyList()
                        query = ""
                    }
                    selected = emptySet()
                    fabOpen = false
                }
            }

            // Menú del botón flotante (subir archivo / carpeta / crear carpeta).
            if (fabOpen && selected.isEmpty() && tab != GdTab.Trash) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable { fabOpen = false }
                )
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .navigationBarsPadding()
                        .padding(end = 16.dp, bottom = 142.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.End
                ) {
                    FabOption("Subir archivo", LucideUpload) {
                        fabOpen = false
                        uploadTarget = currentFolder
                        pickerFiles.launch(arrayOf("*/*"))
                    }
                    FabOption("Subir carpeta", LucideFolderOpen) {
                        fabOpen = false
                        uploadTarget = currentFolder
                        pickerFolder.launch(null)
                    }
                    FabOption("Nueva carpeta", LucideFolderPlus) {
                        fabOpen = false
                        createFolderOpen = true
                    }
                }
            }

            if (selected.isNotEmpty()) {
                val nodes = drive.nodes.filter { it.id in selected }
                val allTrashed = nodes.isNotEmpty() && nodes.all { it.trashed }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 70.dp)
                ) {
                    SelectionBar(
                        count = selected.size,
                        allStarred = nodes.isNotEmpty() && nodes.all { it.starred },
                        single = selected.size == 1,
                        trashed = allTrashed,
                        onDownload = { requestDownload(selected) },
                        onStar = {
                            val target = !nodes.all { it.starred }
                            scope.launch { tdDrive.setStarred(selected, target) }
                        },
                        onRename = { renameTarget = nodes.firstOrNull() },
                        onMove = { moveIds = selected },
                        onTrash = { requestTrash(selected) },
                        onRestore = {
                            scope.launch { tdDrive.restoreNodes(selected) }
                            selected = emptySet()
                        },
                        onDeleteForever = { requestDeleteForever(selected) },
                        onClose = { selected = emptySet() }
                    )
                }
            }

            if (selected.isEmpty() && tab != GdTab.Trash) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .navigationBarsPadding()
                        .padding(end = 16.dp, bottom = 78.dp)
                        .size(54.dp)
                        .shadow(10.dp, CircleShape)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(
                                listOf(accent, accent.copy(alpha = 0.85f))
                            )
                        )
                        .clickable { fabOpen = !fabOpen },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (fabOpen) LucideX else LucidePlus,
                        contentDescription = if (fabOpen) "Cerrar menú" else "Subir o crear",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }

        if (settingsOpen) {
            SettingsSheet(
                dark = dark,
                accentId = accentId,
                accountName = accountName,
                nodesCount = drive.nodes.count { !it.trashed },
                syncing = syncing,
                onSync = onSync,
                onClearCache = {
                    val remaining = tdDrive.clearLocalCache()
                    ThumbBitmapCache.clear()
                    remaining
                },
                backupEnabled = drive.pcBackupEnabled,
                backupFolderName = drive.backupFolderName,
                backupSourceDir = drive.backupSourceDir,
                backupFiles = drive.backupFiles,
                backupSkipped = drive.backupSkipped,
                onResetSkipped = { scope.launch { tdDrive.resetBackupSkipped() } },
                androidBackupEnabled = drive.androidBackupEnabled,
                androidBackupPaused = drive.androidBackupPaused,
                androidBackupFolderName = drive.androidBackupFolderName,
                androidBackupSourceValid = drive.androidBackupSourceValid,
                androidBackupFiles = drive.androidBackupFiles,
                androidBackupSkipped = drive.androidBackupSkipped,
                androidBackupLastScanAt = drive.androidBackupLastScanAt,
                androidBackupLastError = drive.androidBackupLastError,
                androidBackupUploading = drive.androidBackupUploading,
                androidBackupCurrentFile = drive.androidBackupCurrentFile,
                androidBackupCurrentIndex = drive.androidBackupCurrentIndex,
                androidBackupCurrentTotal = drive.androidBackupCurrentTotal,
                onPickAndroidBackupFolder = { backupFolderPicker.launch(null) },
                onEnableAndroidBackup = {
                    val saved = drive.androidBackupSourceUri
                    if (saved == null) {
                        backupFolderPicker.launch(null)
                    } else {
                        scope.launch {
                            tdDrive.configureAndroidBackup(Uri.parse(saved))
                                .onSuccess {
                                    Toast.makeText(
                                        context,
                                        "Respaldo del teléfono reactivado.",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                                .onFailure { error ->
                                    Toast.makeText(
                                        context,
                                        "No se pudo reactivar: ${error.message ?: "error"}",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                        }
                    }
                },
                onSyncAndroidBackup = { scope.launch { tdDrive.runAndroidBackupNow() } },
                onPauseAndroidBackup = { scope.launch { tdDrive.pauseAndroidBackup() } },
                onResumeAndroidBackup = { scope.launch { tdDrive.resumeAndroidBackup() } },
                onDisableAndroidBackup = { scope.launch { tdDrive.disableAndroidBackup() } },
                onResetAndroidBackupSkipped = { scope.launch { tdDrive.resetAndroidBackupSkipped() } },
                onDarkChange = { onDarkChange(it) },
                onAccentChange = { onAccentChange(it) },
                credentialsMasked = credentialsMasked,
                onSaveCredentials = onSaveCredentials,
                onClearCredentials = onClearCredentials,
                onLogOut = { onLogOut() },
                onCheckUpdates = {
                    settingsOpen = false
                    updateOpen = true
                    checkUpdates(force = false)
                },
                onDismiss = { settingsOpen = false }
            )
        }

        if (updateOpen) {
            UpdateDialog(
                info = updateInfo,
                busy = updateBusy,
                onDismiss = { updateOpen = false },
                onRecheck = { checkUpdates(force = true) },
                onDownload = { openExternal(updateInfo?.downloadUrl ?: updateInfo?.releaseUrl) },
                onOpenRelease = { openExternal(updateInfo?.releaseUrl) }
            )
        }

        renameTarget?.let { node ->
            RenameDialog(
                current = node.name,
                onDismiss = { renameTarget = null },
                onConfirm = { value ->
                    renameTarget = null
                    scope.launch { tdDrive.renameNode(node.id, value) }
                }
            )
        }

        if (createFolderOpen) {
            CreateFolderDialog(
                onDismiss = { createFolderOpen = false },
                onConfirm = { name ->
                    createFolderOpen = false
                    scope.launch { tdDrive.createFolder(currentFolder, name) }
                }
            )
        }

        moveIds?.let { ids ->
            MoveDialog(
                nodes = drive.nodes,
                ids = ids,
                onDismiss = { moveIds = null },
                onConfirm = { targetId ->
                    moveIds = null
                    selected = emptySet()
                    scope.launch { tdDrive.moveNodes(ids, targetId) }
                }
            )
        }

        deleteConfirmIds?.let { ids ->
            val count = drive.nodes.count { it.id in ids }
            AlertDialog(
                onDismissRequest = { deleteConfirmIds = null },
                title = { Text("Borrar definitivamente", fontWeight = FontWeight.SemiBold) },
                text = {
                    Text(
                        "Se eliminarán ${if (count > 1) "$count elementos" else "el elemento"} y " +
                            "sus mensajes de Telegram. Esta acción no se puede deshacer."
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        deleteConfirmIds = null
                        selected = selected - ids
                        scope.launch { tdDrive.deleteForever(ids) }
                    }) {
                        Text("Borrar", color = Gd.colors.danger)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { deleteConfirmIds = null }) { Text("Cancelar") }
                },
                containerColor = Gd.colors.surface,
                shape = RoundedCornerShape(GdRadii.card)
            )
        }

        backupConfirm?.let { request ->
            val count = drive.nodes.count { it.id in request.ids }
            AlertDialog(
                onDismissRequest = { backupConfirm = null },
                title = {
                    Text(
                        "Dentro del respaldo automático",
                        fontWeight = FontWeight.SemiBold
                    )
                },
                text = {
                    Text(
                        if (request.step == 1) {
                            "Has elegido ${if (count > 1) "$count elementos" else "un elemento"} dentro de la carpeta " +
                                "de respaldo. No se volverán a subir mientras no cambien. " +
                                "Pulsa Continuar para confirmar."
                        } else {
                            "¿Seguro? Confirma otra vez para " +
                                (if (request.permanent) "borrarlos definitivamente" else "moverlos a la papelera") +
                                "."
                        }
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (request.step == 1) {
                            backupConfirm = request.copy(step = 2)
                        } else {
                            backupConfirm = null
                            selected = selected - request.ids
                            scope.launch {
                                if (request.permanent) tdDrive.deleteForever(request.ids)
                                else tdDrive.trashNodes(request.ids)
                            }
                        }
                    }) {
                        Text(
                            if (request.step == 1) "Continuar" else "Sí, continuar",
                            color = Gd.colors.danger
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { backupConfirm = null }) { Text("Cancelar") }
                },
                containerColor = Gd.colors.surface,
                shape = RoundedCornerShape(GdRadii.card)
            )
        }

        if (transfersOpen) {
            TransfersDialog(
                transfers = drive.transfers,
                onCancel = { id -> tdDrive.cancelTransfer(id) },
                onDismiss = { transfersOpen = false }
            )
        }

        viewer?.let { state ->
            ViewerOverlay(
                node = state.node,
                file = state.file,
                streamUrl = state.streamUrl,
                loading = state.loading,
                error = state.error,
                onClose = { closeViewer() },
                onDownload = { requestDownload(setOf(state.node.id)) },
                onSavePdf = { source, name, replace ->
                    runCatching {
                        tdDrive.savePdfUpload(
                            sourceFile = source,
                            name = name,
                            parentId = state.node.parentId,
                            replaceNodeId = if (replace) state.node.id else null
                        )
                        Unit
                    }
                },
                onPdfReplaced = { closeViewer() }
            )
        }
    }
}

@Composable
private fun FabOption(label: String, icon: ImageVector, onClick: () -> Unit) {
    val colors = Gd.colors
    Row(
        modifier = Modifier
            .shadow(6.dp, RoundedCornerShape(GdRadii.pill))
            .clip(RoundedCornerShape(GdRadii.pill))
            .background(colors.surface)
            .border(1.dp, colors.border, RoundedCornerShape(GdRadii.pill))
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(icon, contentDescription = null, tint = Gd.accent.accent, modifier = Modifier.size(17.dp))
        Text(label, color = colors.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun HeaderIconButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val colors = Gd.colors
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(colors.surface)
            .border(1.dp, colors.border, CircleShape)
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
private fun ErrorState(message: String, syncing: Boolean, onRetry: () -> Unit) {
    val colors = Gd.colors
    val accent = Gd.accent.accent
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "No se pudo leer el índice",
            color = colors.text,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = message,
            color = colors.muted,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp, bottom = 16.dp)
        )
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(GdRadii.control))
                .background(accent)
                .clickable(enabled = !syncing) { onRetry() }
                .padding(horizontal = 18.dp, vertical = 9.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (syncing) "Sincronizando…" else "Reintentar",
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun RenameDialog(
    current: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var value by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Renombrar", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "El nuevo nombre se guarda en la unidad y también en el mensaje de Telegram.",
                    fontSize = 11.sp,
                    color = Gd.colors.subtle
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (value.isNotBlank()) onConfirm(value.trim()) },
                enabled = value.isNotBlank() && value.trim() != current
            ) {
                Text("Guardar")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        },
        containerColor = Gd.colors.surface,
        shape = RoundedCornerShape(GdRadii.card)
    )
}

@Composable
private fun CreateFolderDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var value by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Nueva carpeta", fontWeight = FontWeight.SemiBold) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                singleLine = true,
                placeholder = { Text("Nombre de la carpeta") },
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (value.isNotBlank()) onConfirm(value.trim()) },
                enabled = value.isNotBlank()
            ) {
                Text("Crear")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        },
        containerColor = Gd.colors.surface,
        shape = RoundedCornerShape(GdRadii.card)
    )
}

private data class FolderChoice(val id: String?, val name: String, val depth: Int)

@Composable
private fun MoveDialog(
    nodes: List<DriveNode>,
    ids: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: (String?) -> Unit
) {
    val colors = Gd.colors
    val accent = Gd.accent.accent
    val movingAndDescendants = remember(ids, nodes) {
        val set = HashSet<String>()
        fun add(id: String) {
            if (set.add(id)) nodes.filter { it.parentId == id }.forEach { add(it.id) }
        }
        ids.forEach { add(it) }
        set
    }
    val choices = remember(ids, nodes) {
        val out = ArrayList<FolderChoice>()
        out.add(FolderChoice(null, "Mi unidad", 0))
        fun walk(parentId: String?, depth: Int) {
            val children = nodes
                .filter {
                    it.parentId == parentId && it.kind == NodeKind.Folder && !it.trashed &&
                        it.id !in movingAndDescendants
                }
                .sortedWith(::compareNodes)
            for (folder in children) {
                out.add(FolderChoice(folder.id, folder.name, depth + 1))
                walk(folder.id, depth + 1)
            }
        }
        walk(null, 0)
        out
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mover a…", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    "Elige la carpeta de destino",
                    color = colors.subtle,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(bottom = 6.dp)
                )
                for (choice in choices) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(GdRadii.control))
                            .clickable { onConfirm(choice.id) }
                            .padding(
                                start = (8 + choice.depth * 16).dp,
                                end = 8.dp,
                                top = 8.dp,
                                bottom = 8.dp
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (choice.id == null) LucideFolder else LucideFolderOpen,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = choice.name,
                            color = colors.text,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        },
        containerColor = colors.surface,
        shape = RoundedCornerShape(GdRadii.card)
    )
}

@Composable
private fun TransfersDialog(
    transfers: List<TransferItem>,
    onCancel: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = Gd.colors
    val accent = Gd.accent.accent
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Transferencias", fontWeight = FontWeight.SemiBold) },
        text = {
            if (transfers.isEmpty()) {
                Text(
                    "No hay transferencias activas. Aquí verás las subidas y descargas con su progreso.",
                    color = colors.muted,
                    fontSize = 12.sp
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 400.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    for (item in transfers) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = item.name,
                                    color = colors.text,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.size(8.dp))
                                Text(
                                    text = when (item.status) {
                                        "done" -> "Listo"
                                        "error" -> "Error"
                                        "cancelled" -> "Cancelada"
                                        else -> "${(item.progress * 100).toInt()}%"
                                    },
                                    color = when (item.status) {
                                        "error" -> colors.danger
                                        "done" -> colors.success
                                        "cancelled" -> colors.muted
                                        else -> accent
                                    },
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                if (item.status == "uploading" || item.status == "downloading") {
                                    Spacer(Modifier.size(6.dp))
                                    Text(
                                        text = "Detener",
                                        color = colors.danger,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(GdRadii.pill))
                                            .clickable { onCancel(item.id) }
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            LinearProgressIndicator(
                                progress = { item.progress.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(GdRadii.pill)),
                                color = when (item.status) {
                                    "error" -> colors.danger
                                    "cancelled" -> colors.subtle
                                    else -> accent
                                },
                                trackColor = colors.surfaceAlt
                            )
                            val detail = when {
                                item.status == "error" && item.error != null ->
                                    "${if (item.kind == "upload") "Subida" else "Descarga"} · ${item.error}"
                                item.status == "done" ->
                                    if (item.kind == "upload") "Subida completada" else "Descarga completada"
                                item.status == "cancelled" -> "Cancelada"
                                !item.detail.isNullOrBlank() ->
                                    "${if (item.kind == "upload") "Subida" else "Descarga"} · ${item.detail}"
                                else -> if (item.kind == "upload") "Subiendo…" else "Descargando…"
                            }
                            Text(
                                text = detail,
                                color = if (item.status == "error") colors.danger else colors.subtle,
                                fontSize = 10.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cerrar") }
        },
        containerColor = colors.surface,
        shape = RoundedCornerShape(GdRadii.card)
    )
}

/** Recorre una carpeta elegida con SAF usando DocumentsContract (sin dependencias extra). */
private fun collectTree(context: Context, treeUri: Uri): Pair<String, List<UploadTreeItem>> {
    val resolver = context.contentResolver
    val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
    var rootName = "Carpeta"
    runCatching {
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
        resolver.query(rootUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index)?.takeIf { it.isNotBlank() }?.let { rootName = it }
                }
            }
    }
    val items = ArrayList<UploadTreeItem>()
    val safeRoot = rootName
    items.add(UploadTreeItem(safeRoot, true))
    fun walk(parentDocId: String, relative: String) {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        runCatching {
            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val docId = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2).orEmpty()
                    val path = "$relative/$name"
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        items.add(UploadTreeItem(path, true))
                        walk(docId, path)
                    } else {
                        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        items.add(UploadTreeItem(path, false, uri))
                    }
                }
            }
        }
    }
    walk(rootDocId, safeRoot)
    return safeRoot to items
}
