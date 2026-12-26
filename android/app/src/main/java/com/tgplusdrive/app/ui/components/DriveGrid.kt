package com.tgplusdrive.app.ui.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tgplusdrive.app.data.BackupState
import com.tgplusdrive.app.data.Category
import com.tgplusdrive.app.data.DriveNode
import com.tgplusdrive.app.data.NodeKind
import com.tgplusdrive.app.data.categoryOf
import com.tgplusdrive.app.data.formatSize
import com.tgplusdrive.app.ui.icons.LucideArrowLeft
import com.tgplusdrive.app.ui.icons.LucideDownload
import com.tgplusdrive.app.ui.icons.LucideFile
import com.tgplusdrive.app.ui.icons.LucideFileArchive
import com.tgplusdrive.app.ui.icons.LucideFileAudio
import com.tgplusdrive.app.ui.icons.LucideFileCode
import com.tgplusdrive.app.ui.icons.LucideFileImage
import com.tgplusdrive.app.ui.icons.LucideFileSpreadsheet
import com.tgplusdrive.app.ui.icons.LucideFileText
import com.tgplusdrive.app.ui.icons.LucideFileVideo
import com.tgplusdrive.app.ui.icons.LucideFolderFilled
import com.tgplusdrive.app.ui.icons.LucideFolderOpen
import com.tgplusdrive.app.ui.icons.LucideFolderSync
import com.tgplusdrive.app.ui.icons.LucideFolderX
import com.tgplusdrive.app.ui.icons.LucideMoreVertical
import com.tgplusdrive.app.ui.icons.LucidePencil
import com.tgplusdrive.app.ui.icons.LucideStar
import com.tgplusdrive.app.ui.icons.LucideStarFilled
import com.tgplusdrive.app.ui.icons.LucideTrash2
import com.tgplusdrive.app.ui.icons.LucideX
import com.tgplusdrive.app.ui.theme.Gd
import com.tgplusdrive.app.ui.theme.GdRadii
import com.tgplusdrive.app.ui.theme.GdSpacing
import com.tgplusdrive.app.ui.theme.GdText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/* Colores por tipo de archivo: los mismos del PC (FileIcon.tsx). */
private val IMAGE_COLOR = Color(0xFF10B981)
private val VIDEO_COLOR = Color(0xFFF43F5E)
private val AUDIO_COLOR = Color(0xFF8B5CF6)
private val PDF_COLOR = Color(0xFFEF4444)
private val ARCHIVE_COLOR = Color(0xFFF59E0B)
private val SHEET_COLOR = Color(0xFF16A34A)
private val DOC_COLOR = Color(0xFF3B82F6)
private val CODE_COLOR = Color(0xFF0891B2)
private val OTHER_COLOR = Color(0xFF94A3B8)
private val STAR_COLOR = Color(0xFFFBBF24)

@Composable
fun NodeIcon(node: DriveNode, size: Dp) {
    val accent = Gd.accent.accent
    val colors = Gd.colors

    if (node.kind == NodeKind.Folder) {
        when (node.backup) {
            BackupState.Off -> Icon(
                imageVector = LucideFolderX,
                contentDescription = null,
                tint = colors.subtle,
                modifier = Modifier.size(size)
            )
            BackupState.Paused -> Icon(
                imageVector = LucideFolderSync,
                contentDescription = null,
                tint = colors.warning,
                modifier = Modifier.size(size)
            )
            BackupState.Synced -> Icon(
                imageVector = LucideFolderSync,
                contentDescription = null,
                tint = colors.success,
                modifier = Modifier.size(size)
            )
            null -> Icon(
                imageVector = LucideFolderFilled,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(size)
            )
        }
        return
    }

    val (icon, tint) = when (categoryOf(node)) {
        Category.Image -> LucideFileImage to IMAGE_COLOR
        Category.Video -> LucideFileVideo to VIDEO_COLOR
        Category.Audio -> LucideFileAudio to AUDIO_COLOR
        Category.Pdf -> LucideFileText to PDF_COLOR
        Category.Archive -> LucideFileArchive to ARCHIVE_COLOR
        Category.Sheet -> LucideFileSpreadsheet to SHEET_COLOR
        Category.Doc -> LucideFileText to DOC_COLOR
        Category.Code -> LucideFileCode to CODE_COLOR
        Category.Folder -> LucideFolderFilled to accent
        Category.Other -> LucideFile to OTHER_COLOR
    }
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = tint,
        modifier = Modifier.size(size)
    )
}

@Composable
fun GdTitleBar(
    title: String,
    subtitle: String,
    onBack: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val colors = Gd.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = GdSpacing.page, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (onBack != null) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable { onBack() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = LucideArrowLeft,
                    contentDescription = "Atrás",
                    tint = colors.muted,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                color = colors.text,
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = colors.subtle,
                fontSize = 12.sp
            )
        }
        trailing?.invoke()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NodeCard(
    node: DriveNode,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onStar: () -> Unit,
    onRename: () -> Unit,
    onMove: () -> Unit,
    onTrash: () -> Unit,
    onDownload: () -> Unit,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit,
    loadThumb: (suspend (DriveNode) -> File?)? = null
) {
    val colors = Gd.colors
    val accent = Gd.accent.accent
    val dark = Gd.isDark
    var menuOpen by remember { mutableStateOf(false) }
    var thumb by remember(node.id, node.storage?.messageId) {
        mutableStateOf<ImageBitmap?>(null)
    }

    LaunchedEffect(node.id, node.storage?.messageId, node.trashed) {
        thumb = null
        if (loadThumb == null || node.kind != NodeKind.File || node.trashed) return@LaunchedEffect
        val category = categoryOf(node)
        if (category != Category.Image && category != Category.Video && category != Category.Pdf) {
            return@LaunchedEffect
        }
        val file = runCatching { loadThumb(node) }.getOrNull() ?: return@LaunchedEffect
        val decoded = withContext(Dispatchers.IO) { decodeThumb(file, 320) }
        if (decoded != null) thumb = decoded
    }

    Box {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(GdRadii.card))
                .background(
                    when {
                        selected && dark -> accent.copy(alpha = 0.16f)
                        selected -> accent.copy(alpha = 0.10f)
                        else -> Color.Transparent
                    }
                )
                .border(
                    width = 1.dp,
                    color = if (selected) accent.copy(alpha = 0.45f) else Color.Transparent,
                    shape = RoundedCornerShape(GdRadii.card)
                )
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(GdSpacing.cardPadding)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(GdSpacing.thumbHeight),
                contentAlignment = Alignment.Center
            ) {
                val bitmap = thumb
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = node.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(GdRadii.thumb))
                    )
                } else {
                    NodeIcon(node, GdSpacing.iconSize)
                }
                if (node.backup != null) {
                    BackupBadge(node.backup, Modifier.align(Alignment.TopStart))
                }
            }

            Spacer(Modifier.height(6.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                NodeIcon(node, 14.dp)
                Text(
                    text = node.name,
                    color = colors.text,
                    fontSize = GdText.tileName,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (node.starred) {
                    Icon(
                        imageVector = LucideStarFilled,
                        contentDescription = "Destacado",
                        tint = STAR_COLOR,
                        modifier = Modifier.size(13.dp)
                    )
                }
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .clickable { menuOpen = true },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = LucideMoreVertical,
                        contentDescription = "Opciones",
                        tint = colors.subtle,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }

            if (node.kind == NodeKind.File) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = formatSize(node.size),
                        color = colors.subtle,
                        fontSize = GdText.tileMeta
                    )
                    if (node.parts > 1) {
                        Text(
                            text = "${node.parts} partes",
                            color = colors.warning,
                            fontSize = GdText.tileMeta,
                            modifier = Modifier
                                .clip(RoundedCornerShape(GdRadii.pill))
                                .background(colors.warning.copy(alpha = 0.14f))
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
            }
        }

        DropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
            containerColor = colors.surface
        ) {
            DropdownMenuItem(
                text = { Text("Abrir", fontSize = GdText.count) },
                leadingIcon = { Icon(LucideFolderOpen, null, Modifier.size(16.dp), tint = colors.muted) },
                onClick = {
                    menuOpen = false
                    onClick()
                }
            )
            if (!node.trashed) {
                DropdownMenuItem(
                    text = { Text(if (node.starred) "Quitar de destacados" else "Destacar", fontSize = GdText.count) },
                    leadingIcon = { Icon(LucideStar, null, Modifier.size(16.dp), tint = colors.muted) },
                    onClick = {
                        menuOpen = false
                        onStar()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Descargar", fontSize = GdText.count) },
                    leadingIcon = { Icon(LucideDownload, null, Modifier.size(16.dp), tint = colors.muted) },
                    onClick = {
                        menuOpen = false
                        onDownload()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Renombrar", fontSize = GdText.count) },
                    leadingIcon = { Icon(LucidePencil, null, Modifier.size(16.dp), tint = colors.muted) },
                    onClick = {
                        menuOpen = false
                        onRename()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Mover a…", fontSize = GdText.count) },
                    leadingIcon = { Icon(LucideFolderOpen, null, Modifier.size(16.dp), tint = colors.muted) },
                    onClick = {
                        menuOpen = false
                        onMove()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Mover a papelera", fontSize = GdText.count) },
                    leadingIcon = { Icon(LucideTrash2, null, Modifier.size(16.dp), tint = colors.danger) },
                    onClick = {
                        menuOpen = false
                        onTrash()
                    }
                )
            } else {
                DropdownMenuItem(
                    text = { Text("Restaurar", fontSize = GdText.count) },
                    leadingIcon = { Icon(LucideFolderOpen, null, Modifier.size(16.dp), tint = colors.muted) },
                    onClick = {
                        menuOpen = false
                        onRestore()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Borrar definitivamente", fontSize = GdText.count) },
                    leadingIcon = { Icon(LucideX, null, Modifier.size(16.dp), tint = colors.danger) },
                    onClick = {
                        menuOpen = false
                        onDeleteForever()
                    }
                )
            }
        }
    }
}

private fun decodeThumb(file: File, maxPx: Int): ImageBitmap? {
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        var sample = 1
        while (bounds.outWidth / sample > maxPx || bounds.outHeight / sample > maxPx) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
        }
        BitmapFactory.decodeFile(file.absolutePath, options)?.asImageBitmap()
    }.getOrNull()
}

@Composable
private fun BackupBadge(state: BackupState, modifier: Modifier = Modifier) {
    val colors = Gd.colors
    val (text, tint) = when (state) {
        BackupState.Synced -> "Respaldo" to colors.success
        BackupState.Paused -> "En pausa" to colors.warning
        BackupState.Off -> "Desconectado" to colors.subtle
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(GdRadii.pill))
            .background(tint.copy(alpha = 0.16f))
            .padding(horizontal = 5.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Icon(
            imageVector = if (state == BackupState.Off) LucideFolderX else LucideFolderSync,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(9.dp)
        )
        Text(
            text = text.uppercase(),
            color = tint,
            fontSize = GdText.micro,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
fun DriveGrid(
    nodes: List<DriveNode>,
    selected: Set<String>,
    onOpen: (DriveNode) -> Unit,
    onSelect: (DriveNode) -> Unit,
    onStar: (DriveNode) -> Unit,
    onRename: (DriveNode) -> Unit,
    onMove: (DriveNode) -> Unit,
    onTrash: (DriveNode) -> Unit,
    onDownload: (DriveNode) -> Unit,
    onRestore: (DriveNode) -> Unit,
    onDeleteForever: (DriveNode) -> Unit,
    loadThumb: (suspend (DriveNode) -> File?)? = null
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = GdSpacing.minTile),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = GdSpacing.page,
            end = GdSpacing.page,
            top = 2.dp,
            bottom = 108.dp
        ),
        horizontalArrangement = Arrangement.spacedBy(GdSpacing.gutter),
        verticalArrangement = Arrangement.spacedBy(GdSpacing.gutter)
    ) {
        items(nodes, key = { it.id }) { node ->
            NodeCard(
                node = node,
                selected = node.id in selected,
                onClick = {
                    if (selected.isNotEmpty()) onSelect(node) else onOpen(node)
                },
                onLongClick = { onSelect(node) },
                onStar = { onStar(node) },
                onRename = { onRename(node) },
                onMove = { onMove(node) },
                onTrash = { onTrash(node) },
                onDownload = { onDownload(node) },
                onRestore = { onRestore(node) },
                onDeleteForever = { onDeleteForever(node) },
                loadThumb = loadThumb
            )
        }
    }
}

@Composable
fun EmptyState(text: String) {
    val colors = Gd.colors
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(80.dp)
                .clip(CircleShape)
                .background(colors.surfaceAlt),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = LucideFolderOpen,
                contentDescription = null,
                tint = colors.subtle,
                modifier = Modifier.size(34.dp)
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(text = text, color = colors.subtle, fontSize = GdText.count)
    }
}
