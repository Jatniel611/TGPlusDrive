package com.tgplusdrive.app.ui

import android.app.Activity
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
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
import com.tgplusdrive.app.ui.icons.LucidePlus
import com.tgplusdrive.app.ui.theme.Gd
import com.tgplusdrive.app.ui.theme.GdRadii
import com.tgplusdrive.app.ui.theme.GdTheme

private fun normalize(value: String): String =
    java.text.Normalizer.normalize(value.lowercase(), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")
        .trim()

@Composable
fun GdApp(
    activity: Activity,
    drive: DriveStore,
    accountName: String?,
    dark: Boolean,
    accentId: String,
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

        val base = when (tab) {
            GdTab.MyDrive -> drive.nodes.filter { it.parentId == currentFolder && !it.trashed }
            GdTab.Recent -> drive.nodes.filter { !it.trashed && it.kind == NodeKind.File }
                .sortedByDescending { it.updatedAt }
            GdTab.Starred -> drive.nodes.filter { it.starred && !it.trashed }
            GdTab.Trash -> drive.nodes.filter { it.trashed }
            GdTab.Settings -> emptyList()
        }
        val visible = base.filter { needle.isEmpty() || normalize(it.name).contains(needle) }

        val title = when (tab) {
            GdTab.MyDrive -> folderName ?: "Mi unidad"
            GdTab.Recent -> "Recientes"
            GdTab.Starred -> "Destacados"
            GdTab.Trash -> "Papelera"
            GdTab.Settings -> "Ajustes"
        }
        val subtitle = when (tab) {
            GdTab.Trash -> "${visible.size} en la papelera"
            else -> "${visible.size} " + if (visible.size == 1) "elemento" else "elementos"
        }

        Box(Modifier.fillMaxSize()) {
            GdGlowBackground(dark)

            Column(Modifier.fillMaxSize()) {
                GdHeader(
                    query = query,
                    onQueryChange = { query = it },
                    onOpenTransfers = {
                        Toast.makeText(context, "Sin transferencias: la subida real llega con TDLib", Toast.LENGTH_SHORT).show()
                    },
                    transfers = 0
                )

                GdTitleBar(
                    title = title,
                    subtitle = subtitle,
                    onBack = when {
                        tab == GdTab.MyDrive && folderStack.isNotEmpty() -> {
                            { folderStack = folderStack.dropLast(1); selected = emptySet() }
                        }
                        tab != GdTab.MyDrive -> {
                            { tab = GdTab.MyDrive; selected = emptySet() }
                        }
                        else -> null
                    }
                )

                Box(Modifier.weight(1f)) {
                    when {
                        drive.loading && tab == GdTab.MyDrive && visible.isEmpty() ->
                            EmptyState("Leyendo tus Mensajes guardados…")
                        visible.isEmpty() && drive.error != null && tab == GdTab.MyDrive ->
                            EmptyState("No pude leer el índice: ${drive.error}")
                        visible.isEmpty() && tab == GdTab.Trash -> EmptyState("La papelera está vacía")
                        visible.isEmpty() && needle.isNotEmpty() -> EmptyState("Nada coincide con «$query»")
                        visible.isEmpty() -> EmptyState("Esta carpeta está vacía")
                        else -> DriveGrid(
                            nodes = visible,
                            selected = selected,
                            onOpen = { node ->
                                if (node.kind == NodeKind.Folder) {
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
                                Toast.makeText(context, "Movido a la papelera", Toast.LENGTH_SHORT).show()
                            },
                            onDownload = { node ->
                                Toast.makeText(context, "Descarga de ${node.name} llegará con TDLib", Toast.LENGTH_SHORT).show()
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
                            Toast.makeText(context, "Descarga de ${selected.size} elemento(s) llegará con TDLib", Toast.LENGTH_SHORT).show()
                        },
                        onStar = { drive.toggleStar(selected) },
                        onRename = { renameTarget = nodes.firstOrNull() },
                        onTrash = {
                            drive.trash(selected)
                            Toast.makeText(context, "Movido a la papelera", Toast.LENGTH_SHORT).show()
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
                                listOf(Gd.accent.accent, Gd.accent.accent.copy(alpha = 0.85f))
                            )
                        )
                        .clickable { picker.launch(arrayOf("*/*")) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = LucidePlus,
                        contentDescription = "Subir archivo",
                        tint = androidx.compose.ui.graphics.Color.White,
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
                        text = "En el PC esto también cambia el nombre en Telegram.",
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
