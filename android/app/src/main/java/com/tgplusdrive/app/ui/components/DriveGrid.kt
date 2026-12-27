package com.tgplusdrive.app.ui.components

import android.graphics.BitmapFactory
import android.util.LruCache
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
import com.tgplusdrive.app.data.badgeExtOf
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Caché en memoria de las miniaturas ya decodificadas. Sin ella, al hacer
 * scroll la rejilla pierde el estado de cada tarjeta y vuelve a decodificar
 * el archivo en disco; con ella las tarjetas reaparecen al instante.
 */
object ThumbBitmapCache {
    private val cache = LruCache<String, ImageBitmap>(96)

    @Synchronized
    fun get(key: String): ImageBitmap? = cache.get(key)

    @Synchronized
    fun put(key: String, bitmap: ImageBitmap) {
        cache.put(key, bitmap)
    }

    @Synchronized
    fun clear() {
        cache.evictAll()
    }
}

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

/* Insignia de extensión: mismos colores y reglas que `ExtensionBadge` del PC. */
private enum class BadgeCategory { Video, Audio, Image, Archive, Doc, Code }

private val BADGE_CATEGORY: Map<String, BadgeCategory> = mapOf(
    "mp4" to BadgeCategory.Video, "mkv" to BadgeCategory.Video, "avi" to BadgeCategory.Video,
    "mov" to BadgeCategory.Video, "webm" to BadgeCategory.Video, "wmv" to BadgeCategory.Video,
    "flv" to BadgeCategory.Video, "m4v" to BadgeCategory.Video, "mpg" to BadgeCategory.Video,
    "mpeg" to BadgeCategory.Video, "ts" to BadgeCategory.Video, "m2ts" to BadgeCategory.Video,
    "mp3" to BadgeCategory.Audio, "ogg" to BadgeCategory.Audio, "oga" to BadgeCategory.Audio,
    "wav" to BadgeCategory.Audio, "flac" to BadgeCategory.Audio, "m4a" to BadgeCategory.Audio,
    "aac" to BadgeCategory.Audio, "opus" to BadgeCategory.Audio, "wma" to BadgeCategory.Audio,
    "aiff" to BadgeCategory.Audio, "mid" to BadgeCategory.Audio,
    "jpg" to BadgeCategory.Image, "jpeg" to BadgeCategory.Image, "png" to BadgeCategory.Image,
    "gif" to BadgeCategory.Image, "webp" to BadgeCategory.Image, "bmp" to BadgeCategory.Image,
    "svg" to BadgeCategory.Image, "heic" to BadgeCategory.Image, "avif" to BadgeCategory.Image,
    "tif" to BadgeCategory.Image, "tiff" to BadgeCategory.Image,
    "zip" to BadgeCategory.Archive, "rar" to BadgeCategory.Archive, "7z" to BadgeCategory.Archive,
    "tar" to BadgeCategory.Archive, "gz" to BadgeCategory.Archive, "bz2" to BadgeCategory.Archive,
    "xz" to BadgeCategory.Archive, "iso" to BadgeCategory.Archive, "exe" to BadgeCategory.Archive,
    "apk" to BadgeCategory.Archive,
    "pdf" to BadgeCategory.Doc, "doc" to BadgeCategory.Doc, "docx" to BadgeCategory.Doc,
    "txt" to BadgeCategory.Doc, "md" to BadgeCategory.Doc, "rtf" to BadgeCategory.Doc,
    "epub" to BadgeCategory.Doc, "xls" to BadgeCategory.Doc, "xlsx" to BadgeCategory.Doc,
    "csv" to BadgeCategory.Doc, "ppt" to BadgeCategory.Doc, "pptx" to BadgeCategory.Doc,
    "js" to BadgeCategory.Code, "tsx" to BadgeCategory.Code, "jsx" to BadgeCategory.Code,
    "json" to BadgeCategory.Code, "html" to BadgeCategory.Code, "css" to BadgeCategory.Code,
    "py" to BadgeCategory.Code, "rs" to BadgeCategory.Code, "go" to BadgeCategory.Code,
    "java" to BadgeCategory.Code, "sh" to BadgeCategory.Code, "xml" to BadgeCategory.Code
)

private fun badgeColors(category: BadgeCategory): Pair<Color, Color> = when (category) {
    BadgeCategory.Video -> Color(0xE6F43F5E) to Color(0x66FDA4AF)
    BadgeCategory.Audio -> Color(0xE68B5CF6) to Color(0x66C4B5FD)
    BadgeCategory.Image -> Color(0xE610B981) to Color(0x666EE7B7)
    BadgeCategory.Archive -> Color(0xE6F59E0B) to Color(0x66FCD34D)
    BadgeCategory.Doc -> Color(0xE63B82F6) to Color(0x6693C5FD)
    BadgeCategory.Code -> Color(0xE60891B2) to Color(0x6667E8F9)
}

@Composable
private fun ExtensionBadge(name: String, modifier: Modifier = Modifier) {
    val ext = badgeExtOf(name) ?: return
    val category = BADGE_CATEGORY[ext] ?: BadgeCategory.Doc
    val (bg, ring) = badgeColors(category)
    val shape = RoundedCornerShape(4.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .border(1.dp, ring, shape)
            .padding(horizontal = 3.dp, vertical = 1.dp)
    ) {
        Text(
            text = ext.uppercase(),
            color = Color.White,
            fontSize = 8.sp,
            lineHeight = 9.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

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
        Category.Docx -> LucideFileText to DOC_COLOR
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
    val thumbKey = remember(
        node.id,
        node.storage?.messageId,
        node.storage?.parts?.firstOrNull()?.messageId
    ) {
        val messageId = node.storage?.messageId
            ?: node.storage?.parts?.firstOrNull()?.messageId
            ?: 0L
        "${node.id}:$messageId"
    }
    var thumb by remember(thumbKey) {
        mutableStateOf(ThumbBitmapCache.get(thumbKey))
    }

    LaunchedEffect(thumbKey, node.trashed) {
        if (node.trashed) {
            thumb = null
            return@LaunchedEffect
        }
        if (thumb != null) return@LaunchedEffect
        if (loadThumb == null || node.kind != NodeKind.File) return@LaunchedEffect
        val category = categoryOf(node)
        if (category != Category.Image && category != Category.Video && category != Category.Pdf) {
            return@LaunchedEffect
        }
        val file = try {
            loadThumb(node)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        } ?: return@LaunchedEffect
        val decoded = withContext(Dispatchers.IO) {
            ThumbBitmapCache.get(thumbKey)
                ?: decodeThumb(file, 320)?.also { ThumbBitmapCache.put(thumbKey, it) }
        }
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
                if (node.kind == NodeKind.File) {
                    ExtensionBadge(
                        name = node.name,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(4.dp)
                    )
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
