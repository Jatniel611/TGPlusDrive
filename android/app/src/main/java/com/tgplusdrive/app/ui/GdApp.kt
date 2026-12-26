package com.tgplusdrive.app.ui

import android.app.Activity
import android.net.Uri
import android.provider.OpenableColumns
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tgplusdrive.app.data.BackupState
import com.tgplusdrive.app.data.DriveNode
import com.tgplusdrive.app.data.DriveStore
import com.tgplusdrive.app.data.NodeKind
import com.tgplusdrive.app.data.formatSize
import com.tgplusdrive.app.telegram.TdCredentials
import com.tgplusdrive.app.ui.components.DriveGrid
import com.tgplusdrive.app.ui.components.EmptyState
import com.tgplusdrive.app.ui.components.GdBottomBar
import com.tgplusdrive.app.ui.components.GdGlowBackground
import com.tgplusdrive.app.ui.components.GdHeader
import com.tgplusdrive.app.ui.components.GdTab
import com.tgplusdrive.app.ui.components.GdTitleBar
import com.tgplusdrive.app.ui.components.SelectionBar
import com.tgplusdrive.app.ui.icons.LucideCloudUpload
import com.tgplusdrive.app.ui.icons.LucidePlus
import com.tgplusdrive.app.ui.icons.LucideWrench
import com.tgplusdrive.app.ui.theme.Gd
import com.tgplusdrive.app.ui.theme.GdRadii
import com.tgplusdrive.app.ui.theme.GdTheme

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

@Composable
fun GdApp(
    activity: Activity,
    drive: DriveStore,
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
    var tab by remember { mutableStateOf(GdTab.MyDrive) }
    var folderStack by remember { mutableStateOf(listOf<String>()) }
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var settingsOpen by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<DriveNode?>(null) }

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
                // Si ya había una lista en pantalla, el error no reemplaza la
                // vista: un aviso evita que el fallo pase desapercibido.
                Toast.makeText(
                    context,
                    "No se pudo actualizar el índice: $error",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        wasLoading = drive.loading
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            var name = "archivo"
            var size = 0L
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIndex >= 0) name = cursor.getString(nameIndex) ?: name
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
                }
            }
            Toast.makeText(
                context,
                "$name · ${formatSize(size)} — la subida desde el teléfono llega en la siguiente fase",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    GdTheme(darkTheme = dark, accentId = accentId) {
        val colors = Gd.colors
        val accent = Gd.accent.accent

        // Atrás del teléfono: primero quita la selección, luego limpia el buscador,
        // sube de carpeta o vuelve a Mi unidad. Solo sale de la app en la raíz.
        BackHandler(
            enabled = selected.isNotEmpty() || query.isNotEmpty() ||
                folderStack.isNotEmpty() || tab != GdTab.MyDrive
        ) {
            when {
                selected.isNotEmpty() -> selected = emptySet()
                query.isNotEmpty() -> query = ""
                folderStack.isNotEmpty() -> folderStack = folderStack.dropLast(1)
                else -> tab = GdTab.MyDrive
            }
        }
        val currentFolder = folderStack.lastOrNull()
        val folderName = currentFolder?.let { id -> drive.nodes.firstOrNull { it.id == id }?.name }
        val needle = normalize(query)

        val base: List<DriveNode> = when {
            // Búsqueda global en toda la unidad, como en el PC.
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
                    onOpenTransfers = {
                        Toast.makeText(
                            context,
                            "Las transferencias aparecerán al descargar o subir archivos",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    transfers = 0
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
                                label = if (syncing) "Sincronizando índice…" else "Sincronizar índice en Mensajes guardados",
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
                                        contentDescription = "Sincronizar índice",
                                        tint = accent,
                                        modifier = Modifier.size(19.dp)
                                    )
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
                    when {
                        drive.loading && visible.isEmpty() ->
                            EmptyState("Leyendo tus Mensajes guardados…")
                        visible.isEmpty() && drive.error != null ->
                            ErrorState(drive.error.orEmpty(), syncing, onSync)
                        visible.isEmpty() && tab == GdTab.Trash ->
                            EmptyState("La papelera está vacía")
                        visible.isEmpty() && needle.isNotEmpty() ->
                            EmptyState("Nada coincide con «$query»")
                        visible.isEmpty() && tab == GdTab.MyDrive && currentFolder == null ->
                            EmptyState("Tu unidad está vacía. Pulsa Sincronizar para leer el índice de Telegram.")
                        visible.isEmpty() -> EmptyState("Esta carpeta está vacía")
                        else -> DriveGrid(
                            nodes = visible,
                            selected = selected,
                            onOpen = { node ->
                                if (node.kind == NodeKind.Folder) {
                                    query = ""
                                    folderStack = folderStack + node.id
                                    selected = emptySet()
                                } else {
                                    Toast.makeText(
                                        context,
                                        "Reproducir «${node.name}» llegará con TDLib y libVLC",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            onSelect = { node ->
                                selected = if (node.id in selected) selected - node.id else selected + node.id
                            },
                            onStar = { node -> drive.toggleStar(setOf(node.id)) },
                            onRename = { node -> renameTarget = node },
                            onTrash = { node ->
                                drive.trash(setOf(node.id))
                                selected = selected - node.id
                                Toast.makeText(context, "Movido a la papelera (solo en esta sesión)", Toast.LENGTH_SHORT).show()
                            },
                            onDownload = { node ->
                                Toast.makeText(
                                    context,
                                    "La descarga de «${node.name}» llegará con TDLib",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            onRestore = { node ->
                                drive.restore(setOf(node.id))
                                selected = selected - node.id
                            },
                            onDeleteForever = { node ->
                                drive.deleteForever(setOf(node.id))
                                selected = selected - node.id
                                Toast.makeText(context, "Borrado definitivamente", Toast.LENGTH_SHORT).show()
                            }
                        )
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
                }
            }

            if (selected.isNotEmpty() && tab != GdTab.Trash) {
                val nodes = drive.nodes.filter { it.id in selected }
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
                        trashed = nodes.isNotEmpty() && nodes.all { it.trashed },
                        onDownload = {
                            Toast.makeText(
                                context,
                                "La descarga de ${selected.size} elemento(s) llegará con TDLib",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        onStar = { drive.toggleStar(selected) },
                        onRename = { renameTarget = nodes.firstOrNull() },
                        onTrash = {
                            drive.trash(selected)
                            Toast.makeText(context, "Movido a la papelera (solo en esta sesión)", Toast.LENGTH_SHORT).show()
                            selected = emptySet()
                        },
                        onRestore = {
                            drive.restore(selected)
                            selected = emptySet()
                        },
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
                        .clickable { picker.launch(arrayOf("*/*")) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = LucidePlus,
                        contentDescription = "Subir archivo",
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
                onDarkChange = { onDarkChange(it) },
                onAccentChange = { onAccentChange(it) },
                credentialsMasked = credentialsMasked,
                onSaveCredentials = onSaveCredentials,
                onClearCredentials = onClearCredentials,
                onLogOut = { onLogOut() },
                onDismiss = { settingsOpen = false }
            )
        }

        renameTarget?.let { node ->
            RenameDialog(
                current = node.name,
                onDismiss = { renameTarget = null },
                onConfirm = { value ->
                    drive.rename(node.id, value)
                    renameTarget = null
                }
            )
        }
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
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "En el PC esto también cambia el nombre en Telegram. En Android todavía está en la fase de lectura.",
                        fontSize = 11.sp,
                        color = Gd.colors.subtle
                    )
                }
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
