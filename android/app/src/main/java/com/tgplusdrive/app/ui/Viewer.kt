package com.tgplusdrive.app.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.net.Uri
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import com.tgplusdrive.app.data.Category
import com.tgplusdrive.app.data.DriveNode
import com.tgplusdrive.app.data.categoryOf
import com.tgplusdrive.app.data.formatSize
import com.tgplusdrive.app.ui.components.NodeIcon
import com.tgplusdrive.app.ui.icons.LucideDownload
import com.tgplusdrive.app.ui.icons.LucideRefreshCw
import com.tgplusdrive.app.ui.icons.LucideX
import com.tgplusdrive.app.ui.theme.GdText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Visor a pantalla completa: imagen con zoom, video, audio y texto/código.
 * Para PDF y archivos desconocidos ofrece abrirlos con otra aplicación.
 */
@Composable
fun ViewerOverlay(
    node: DriveNode,
    file: File?,
    loading: Boolean,
    error: String?,
    onClose: () -> Unit,
    onDownload: () -> Unit
) {
    val context = LocalContext.current
    val category = categoryOf(node)

    fun openExternal() {
        if (file == null) return
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, node.mime.ifBlank { "application/octet-stream" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "Abrir con"))
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B1220))
            .clickable { }
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                NodeIcon(node, 18.dp)
                Column(Modifier.weight(1f)) {
                    Text(
                        text = node.name,
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = formatSize(node.size),
                        color = Color.White.copy(alpha = 0.55f),
                        fontSize = 11.sp
                    )
                }
                if (!loading && file != null && (category == Category.Pdf || category == Category.Other || category == Category.Archive)) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.10f))
                            .clickable { openExternal() }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text("Abrir fuera", color = Color.White, fontSize = 11.sp)
                    }
                }
                RoundAction(LucideDownload, "Descargar", onDownload)
                RoundAction(LucideX, "Cerrar", onClose)
            }

            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                when {
                    loading -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp)
                        Spacer(Modifier.height(12.dp))
                        Text("Descargando de Telegram…", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
                    }
                    error != null -> Column(
                        modifier = Modifier.padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("No se pudo abrir el archivo", color = Color.White, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                        Text(error, color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp, textAlign = TextAlign.Center)
                    }
                    file != null -> when (category) {
                        Category.Image -> ImageViewer(node, file)
                        Category.Video -> VideoPlayer(file)
                        Category.Audio -> AudioPlayer(node, file)
                        Category.Code, Category.Doc, Category.Sheet, Category.Pdf -> {
                            if (isTextLike(node)) TextPreview(file) else ExternalPreview(node, onOpen = { openExternal() })
                        }
                        else -> ExternalPreview(node, onOpen = { openExternal() })
                    }
                    else -> Text("Archivo no disponible", color = Color.White.copy(alpha = 0.7f))
                }
            }
        }
    }
}

@Composable
private fun RoundAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.10f))
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(18.dp))
    }
}

private fun isTextLike(node: DriveNode): Boolean {
    val ext = node.name.substringAfterLast('.', "").lowercase()
    return ext in setOf(
        "txt", "md", "json", "csv", "tsv", "xml", "html", "css", "js", "ts", "tsx", "jsx",
        "py", "rs", "go", "java", "kt", "c", "cpp", "h", "sh", "yml", "yaml", "sql", "log",
        "ini", "conf", "toml", "bat", "ps1"
    ) || node.mime.startsWith("text/")
}

@Composable
private fun ImageViewer(node: DriveNode, file: File) {
    val bitmap by produceState<android.graphics.Bitmap?>(initialValue = null, file.absolutePath, file.lastModified()) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 4096 || bounds.outHeight / sample > 4096) sample *= 2
                BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            }.getOrNull()
        }
    }
    var scale by remember(node.id) { mutableStateOf(1f) }
    var offsetX by remember(node.id) { mutableStateOf(0f) }
    var offsetY by remember(node.id) { mutableStateOf(0f) }
    val transform = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 8f)
        offsetX = if (scale <= 1f) 0f else offsetX + pan.x
        offsetY = if (scale <= 1f) 0f else offsetY + pan.y
    }
    val bmp = bitmap
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = node.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offsetX
                        translationY = offsetY
                    }
                    .transformable(state = transform)
            )
        } else {
            CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp)
        }
        if (scale > 1.01f) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .clickable {
                        scale = 1f
                        offsetX = 0f
                        offsetY = 0f
                    }
                    .padding(10.dp)
            ) {
                Icon(LucideRefreshCw, contentDescription = "Restablecer zoom", tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun VideoPlayer(file: File) {
    AndroidView(
        factory = { ctx ->
            VideoView(ctx).apply {
                setMediaController(MediaController(ctx).also { it.setAnchorView(this) })
                setVideoPath(file.absolutePath)
                setOnPreparedListener { player ->
                    player.isLooping = false
                    start()
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
        onRelease = { view -> runCatching { view.stopPlayback() } }
    )
}

@Composable
private fun AudioPlayer(node: DriveNode, file: File) {
    var player by remember(file.absolutePath) { mutableStateOf<MediaPlayer?>(null) }
    var failed by remember(file.absolutePath) { mutableStateOf(false) }
    var playing by remember(file.absolutePath) { mutableStateOf(false) }
    var position by remember(file.absolutePath) { mutableLongStateOf(0L) }
    var duration by remember(file.absolutePath) { mutableLongStateOf(1L) }

    LaunchedEffect(file.absolutePath) {
        val result = withContext(Dispatchers.IO) {
            runCatching {
                MediaPlayer().apply {
                    setDataSource(file.absolutePath)
                    prepare()
                }
            }
        }
        result.onSuccess { mp ->
            player = mp
            duration = mp.duration.toLong().coerceAtLeast(1L)
        }
        result.onFailure { failed = true }
    }

    DisposableEffect(player) {
        onDispose { runCatching { player?.release() } }
    }
    LaunchedEffect(playing, player) {
        val current = player
        while (playing && current != null) {
            position = current.currentPosition.toLong()
            if (!current.isPlaying) {
                playing = false
                break
            }
            delay(400)
        }
    }

    val mp = player
    if (mp == null) {
        if (failed) {
            Text("No se pudo reproducir este audio", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
        } else {
            CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp)
        }
        return
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(96.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.08f)),
            contentAlignment = Alignment.Center
        ) {
            NodeIcon(node, 42.dp)
        }
        Text(node.name, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 2, textAlign = TextAlign.Center)
        Slider(
            value = position.toFloat().coerceIn(0f, duration.toFloat()),
            onValueChange = { value ->
                position = value.toLong()
                runCatching { mp.seekTo(value.toInt()) }
            },
            valueRange = 0f..duration.toFloat().coerceAtLeast(1f),
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = Color.White,
                inactiveTrackColor = Color.White.copy(alpha = 0.25f)
            )
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatTime(position), color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp)
            Text(formatTime(duration), color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp)
        }
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(Color.White)
                .clickable {
                    if (playing) {
                        runCatching { mp.pause() }
                        playing = false
                    } else {
                        if (mp.currentPosition >= mp.duration - 300) runCatching { mp.seekTo(0) }
                        runCatching { mp.start() }
                        playing = true
                    }
                }
                .padding(horizontal = 26.dp, vertical = 10.dp)
        ) {
            Text(if (playing) "Pausa" else "Reproducir", color = Color(0xFF0B1220), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

private fun formatTime(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val m = totalSeconds / 60
    val s = totalSeconds % 60
    return "%d:%02d".format(m, s)
}

@Composable
private fun TextPreview(file: File) {
    val text by produceState(initialValue = "Cargando…", file.absolutePath) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                file.bufferedReader(Charsets.UTF_8).use { reader ->
                    val buffer = CharArray(8192)
                    val out = StringBuilder()
                    while (out.length < 300_000) {
                        val read = reader.read(buffer)
                        if (read < 0) break
                        out.append(buffer, 0, minOf(read, 300_000 - out.length))
                    }
                    out.toString().removePrefix("\uFEFF").ifBlank { "(archivo vacío)" }
                }
            }.getOrElse { "No se pudo leer el archivo: ${it.message}" }
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Text(
            text = text,
            color = Color(0xFFE2E8F0),
            fontSize = 12.sp,
            lineHeight = 18.sp,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
private fun ExternalPreview(node: DriveNode, onOpen: () -> Unit) {
    Column(
        modifier = Modifier.padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        NodeIcon(node, 54.dp)
        Text(node.name, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
        Text(
            "Este tipo de archivo no tiene visor integrado. Puedes abrirlo con otra aplicación del teléfono.",
            color = Color.White.copy(alpha = 0.65f),
            fontSize = 12.sp,
            textAlign = TextAlign.Center
        )
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(Color.White)
                .clickable { onOpen() }
                .padding(horizontal = 22.dp, vertical = 10.dp)
        ) {
            Text("Abrir con otra app", color = Color(0xFF0B1220), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
