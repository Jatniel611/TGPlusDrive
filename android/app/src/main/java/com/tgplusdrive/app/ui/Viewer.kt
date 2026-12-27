package com.tgplusdrive.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.tgplusdrive.app.data.Category
import com.tgplusdrive.app.data.DriveNode
import com.tgplusdrive.app.data.categoryOf
import com.tgplusdrive.app.data.formatSize
import com.tgplusdrive.app.ui.components.NodeIcon
import com.tgplusdrive.app.ui.docx.DocxViewer
import com.tgplusdrive.app.ui.pdf.PdfViewer
import com.tgplusdrive.app.ui.icons.LucideAudioLines
import com.tgplusdrive.app.ui.icons.LucideCaptions
import com.tgplusdrive.app.ui.icons.LucideCheck
import com.tgplusdrive.app.ui.icons.LucideDownload
import com.tgplusdrive.app.ui.icons.LucideMaximize
import com.tgplusdrive.app.ui.icons.LucideMinimize
import com.tgplusdrive.app.ui.icons.LucideRefreshCw
import com.tgplusdrive.app.ui.icons.LucideX
import com.tgplusdrive.app.ui.theme.GdText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.videolan.libvlc.LibVLC as VlcLibVLC
import org.videolan.libvlc.Media as VlcMedia
import org.videolan.libvlc.MediaPlayer as VlcMediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File

/**
 * Visor a pantalla completa: imagen con zoom, video, audio, PDF (visor/editor
 * propio) y texto/código. Para archivos desconocidos ofrece abrirlos con otra
 * aplicación; en PDF «Abrir con otra app» sigue disponible como respaldo.
 */
@Composable
fun ViewerOverlay(
    node: DriveNode,
    file: File?,
    streamUrl: String?,
    loading: Boolean,
    error: String?,
    onClose: () -> Unit,
    onDownload: () -> Unit,
    onSavePdf: (suspend (File, String, Boolean) -> Result<Unit>)? = null,
    onPdfReplaced: () -> Unit = {}
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val category = categoryOf(node)
    val canFullscreen = category == Category.Video
    var fullscreen by remember(node.id) { mutableStateOf(false) }

    LaunchedEffect(fullscreen, activity) {
        applyViewerFullscreen(activity, fullscreen)
    }
    DisposableEffect(activity) {
        onDispose { applyViewerFullscreen(activity, false) }
    }
    BackHandler(enabled = fullscreen) { fullscreen = false }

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

    if (category == Category.Pdf && file != null && !loading && error == null) {
        PdfViewer(
            node = node,
            file = file,
            onClose = onClose,
            onDownload = onDownload,
            onOpenExternal = { openExternal() },
            onSavePdf = onSavePdf ?: { _, _, _ ->
                Result.failure(IllegalStateException("Guardado no disponible"))
            },
            onReplaced = onPdfReplaced
        )
        return
    }

    if (category == Category.Docx && file != null && !loading && error == null) {
        DocxViewer(
            node = node,
            file = file,
            onClose = onClose,
            onOpenExternal = { openExternal() }
        )
        return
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
                .then(
                    if (fullscreen) Modifier
                    else Modifier.statusBarsPadding().navigationBarsPadding()
                )
        ) {
            if (!fullscreen) {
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
                    if (canFullscreen) {
                        RoundAction(
                            if (fullscreen) LucideMinimize else LucideMaximize,
                            if (fullscreen) "Salir de pantalla completa" else "Pantalla completa"
                        ) { fullscreen = !fullscreen }
                    }
                    RoundAction(LucideDownload, "Descargar", onDownload)
                    RoundAction(LucideX, "Cerrar", onClose)
                }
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
                    streamUrl != null && category == Category.Video -> VlcVideoPlayer(streamUrl)
                    streamUrl != null && category == Category.Audio -> VlcAudioPlayer(node, streamUrl)
                    file != null -> when (category) {
                        Category.Image -> ImageViewer(node, file)
                        Category.Video -> VideoPlayer(file)
                        Category.Audio -> AudioPlayer(node, file)
                        Category.Code, Category.Doc, Category.Sheet -> {
                            if (isTextLike(node)) TextPreview(file) else ExternalPreview(node, onOpen = { openExternal() })
                        }
                        Category.Pdf, Category.Docx -> ExternalPreview(node, onOpen = { openExternal() })
                        else -> ExternalPreview(node, onOpen = { openExternal() })
                    }
                    else -> Text("Archivo no disponible", color = Color.White.copy(alpha = 0.7f))
                }
            }
        }
        if (fullscreen) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RoundAction(LucideMinimize, "Salir de pantalla completa") { fullscreen = false }
                RoundAction(LucideX, "Cerrar", onClose)
            }
        }
    }
}

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}

private fun applyViewerFullscreen(activity: Activity?, fullscreen: Boolean) {
    val window = activity?.window ?: return
    val controller = WindowCompat.getInsetsController(window, window.decorView)
    if (fullscreen) {
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        runCatching { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    } else {
        controller.show(WindowInsetsCompat.Type.systemBars())
        runCatching { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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

internal fun isTextLike(node: DriveNode): Boolean {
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

private data class VlcTrackOption(val id: Int, val name: String)

private fun vlcTrackOptions(tracks: Array<VlcMediaPlayer.TrackDescription>?): List<VlcTrackOption> =
    tracks?.withIndex()
        ?.filter { (_, track) -> track.id >= 0 } // libVLC añade una entrada "Disable" (-1)
        ?.map { (index, track) ->
            VlcTrackOption(track.id, track.name?.takeIf { it.isNotBlank() } ?: "Pista ${index + 1}")
        }
        .orEmpty()

private fun VlcMediaPlayer.readAudioOptions(): List<VlcTrackOption> =
    runCatching { vlcTrackOptions(audioTracks) }.getOrDefault(emptyList())

private fun VlcMediaPlayer.readSpuOptions(): List<VlcTrackOption> =
    runCatching { vlcTrackOptions(spuTracks) }.getOrDefault(emptyList())

@Composable
private fun PlayerTrackButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    options: List<VlcTrackOption>,
    selectedId: Int,
    noneLabel: String? = null,
    onSelect: (Int) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.10f))
                .clickable { open = true }
                .padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(15.dp))
            Text(label, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Medium)
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            containerColor = Color(0xFF1E293B)
        ) {
            if (noneLabel != null) {
                DropdownMenuItem(
                    text = { Text(noneLabel, color = Color.White, fontSize = 12.sp) },
                    leadingIcon = {
                        if (selectedId == -1) Icon(LucideCheck, contentDescription = "Seleccionado", modifier = Modifier.size(14.dp), tint = Color.White)
                        else Spacer(Modifier.size(14.dp))
                    },
                    onClick = {
                        open = false
                        onSelect(-1)
                    }
                )
            }
            options.forEach { option ->
                DropdownMenuItem(
                    text = {
                        Text(
                            option.name,
                            color = Color.White,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    leadingIcon = {
                        if (selectedId == option.id) Icon(LucideCheck, contentDescription = "Seleccionado", modifier = Modifier.size(14.dp), tint = Color.White)
                        else Spacer(Modifier.size(14.dp))
                    },
                    onClick = {
                        open = false
                        onSelect(option.id)
                    }
                )
            }
        }
    }
}

/**
 * Video por streaming: libVLC pide rangos al servidor HTTP local de la app
 * (respaldado por descargas parciales de TDLib), así que se puede buscar sin
 * descargar el archivo completo.
 */
@Composable
private fun VlcVideoPlayer(url: String) {
    val context = LocalContext.current
    var error by remember(url) { mutableStateOf<String?>(null) }
    val libVlc = remember(url) {
        runCatching { VlcLibVLC(context, arrayListOf("--network-caching=1500")) }.getOrNull()
    }
    val player = remember(libVlc, url) {
        libVlc?.let { runCatching { VlcMediaPlayer(it) }.getOrNull() }
    }
    var playing by remember(url) { mutableStateOf(true) }
    var ended by remember(url) { mutableStateOf(false) }
    var position by remember(url) { mutableLongStateOf(0L) }
    var duration by remember(url) { mutableLongStateOf(0L) }
    var dragging by remember(url) { mutableStateOf(false) }
    var audioOptions by remember(url) { mutableStateOf<List<VlcTrackOption>>(emptyList()) }
    var spuOptions by remember(url) { mutableStateOf<List<VlcTrackOption>>(emptyList()) }
    var currentAudio by remember(url) { mutableStateOf(-1) }
    var currentSpu by remember(url) { mutableStateOf(-1) }

    fun syncTracks() {
        val mp = player ?: return
        // Al llegar al final libVLC descarga las pistas y las vuelve a añadir
        // al reproducir; no se pierden las opciones ya conocidas.
        val nextAudio = mp.readAudioOptions()
        if (nextAudio.isNotEmpty() && nextAudio != audioOptions) audioOptions = nextAudio
        val nextSpu = mp.readSpuOptions()
        if (nextSpu.isNotEmpty() && nextSpu != spuOptions) spuOptions = nextSpu
        val nextAudioId = runCatching { mp.audioTrack }.getOrDefault(-1)
        if (nextAudioId != -1 && nextAudioId != currentAudio) currentAudio = nextAudioId
        val nextSpuId = runCatching { mp.spuTrack }.getOrDefault(-1)
        if (nextSpuId != -1 && nextSpuId != currentSpu) currentSpu = nextSpuId
    }

    DisposableEffect(player, libVlc) {
        onDispose {
            runCatching { player?.setEventListener(null as VlcMediaPlayer.EventListener?) }
            runCatching { player?.stop() }
            runCatching { player?.release() }
            runCatching { libVlc?.release() }
        }
    }
    LaunchedEffect(player) {
        val mp = player ?: run {
            error = "No se pudo iniciar el reproductor"
            return@LaunchedEffect
        }
        val handler = Handler(Looper.getMainLooper())
        mp.setEventListener { event ->
            when (event.type) {
                VlcMediaPlayer.Event.EncounteredError -> handler.post {
                    error = "No se pudo reproducir el video"
                    playing = false
                }
                VlcMediaPlayer.Event.Playing -> handler.post {
                    playing = true
                    ended = false
                    syncTracks()
                }
                VlcMediaPlayer.Event.EndReached -> handler.post {
                    playing = false
                    ended = true
                    syncTracks()
                }
                VlcMediaPlayer.Event.Paused, VlcMediaPlayer.Event.Stopped -> handler.post {
                    playing = false
                    syncTracks()
                }
                VlcMediaPlayer.Event.MediaChanged, VlcMediaPlayer.Event.ESAdded,
                VlcMediaPlayer.Event.ESDeleted, VlcMediaPlayer.Event.ESSelected ->
                    handler.post { syncTracks() }
            }
        }
        handler.post { syncTracks() }
    }
    LaunchedEffect(player, url) {
        val mp = player ?: return@LaunchedEffect
        var tick = 0
        while (true) {
            if (tick++ % 5 == 0) syncTracks()
            if (!dragging) {
                val current = mp.time
                if (current >= 0) position = current
            }
            val len = mp.length
            if (len > 0) duration = len
            if (playing && !mp.isPlaying && duration > 1 && position >= duration - 700) {
                playing = false
                ended = true
            }
            delay(400)
        }
    }
    if (player == null || libVlc == null) {
        Text(
            text = error ?: "No se pudo iniciar el reproductor de video",
            color = Color.White.copy(alpha = 0.7f),
            fontSize = 12.sp
        )
        return
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { ctx ->
                VLCVideoLayout(ctx).also { layout ->
                    runCatching {
                        // TextureView (true) permite pintar los controles de
                        // Compose encima del video; SurfaceView los tapaba.
                        player.attachViews(layout, null, true, false)
                        val media = VlcMedia(libVlc, Uri.parse(url)).apply {
                            setHWDecoderEnabled(true, false)
                        }
                        player.media = media
                        media.release()
                        player.play()
                    }.onFailure { error = "No se pudo abrir el video: ${it.message}" }
                }
            },
            modifier = Modifier.fillMaxSize(),
            onRelease = {
                runCatching { player.stop() }
                runCatching { player.detachViews() }
            }
        )
        if (error == null) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Slider(
                    value = position.toFloat().coerceIn(0f, duration.coerceAtLeast(1L).toFloat()),
                    onValueChange = { value ->
                        dragging = true
                        position = value.toLong()
                    },
                    onValueChangeFinished = {
                        dragging = false
                        runCatching { player.time = position }
                    },
                    valueRange = 0f..duration.coerceAtLeast(1L).toFloat(),
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = Color.White,
                        inactiveTrackColor = Color.White.copy(alpha = 0.25f)
                    )
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(formatTime(position), color = Color.White.copy(alpha = 0.8f), fontSize = 11.sp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color.White)
                                .clickable {
                                    if (playing) {
                                        runCatching { player.pause() }
                                        playing = false
                                    } else {
                                        val finished = ended ||
                                            (player.length > 0 && player.time >= player.length - 400)
                                        if (finished) {
                                            ended = false
                                            runCatching { player.stop() }
                                            runCatching { player.play() }
                                        } else {
                                            runCatching { player.play() }
                                        }
                                        playing = true
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 5.dp)
                        ) {
                            Text(
                                if (playing) "Pausa" else "Reproducir",
                                color = Color(0xFF0B1220),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        if (audioOptions.size > 1) {
                            PlayerTrackButton(
                                icon = LucideAudioLines,
                                label = "Audio",
                                options = audioOptions,
                                selectedId = currentAudio
                            ) { id ->
                                runCatching { player.audioTrack = id }
                                currentAudio = id
                            }
                        }
                        if (spuOptions.isNotEmpty() || currentSpu != -1) {
                            PlayerTrackButton(
                                icon = LucideCaptions,
                                label = "Subs",
                                options = spuOptions,
                                selectedId = currentSpu,
                                noneLabel = "Desactivados"
                            ) { id ->
                                runCatching { player.spuTrack = id }
                                currentSpu = id
                            }
                        }
                    }
                    Text(formatTime(duration), color = Color.White.copy(alpha = 0.8f), fontSize = 11.sp)
                }
            }
        }
        error?.let { message ->
            Text(
                text = message,
                color = Color.White.copy(alpha = 0.8f),
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(24.dp)
            )
        }
    }
}

/** Audio por streaming con libVLC y los mismos controles que tenía el visor. */
@Composable
private fun VlcAudioPlayer(node: DriveNode, url: String) {
    val context = LocalContext.current
    var error by remember(url) { mutableStateOf<String?>(null) }
    val libVlc = remember(url) {
        runCatching { VlcLibVLC(context, arrayListOf("--network-caching=1000")) }.getOrNull()
    }
    val player = remember(libVlc, url) {
        libVlc?.let { runCatching { VlcMediaPlayer(it) }.getOrNull() }
    }
    var playing by remember(url) { mutableStateOf(false) }
    var ended by remember(url) { mutableStateOf(false) }
    var position by remember(url) { mutableLongStateOf(0L) }
    var duration by remember(url) { mutableLongStateOf(1L) }
    var audioOptions by remember(url) { mutableStateOf<List<VlcTrackOption>>(emptyList()) }
    var currentAudio by remember(url) { mutableStateOf(-1) }

    fun syncTracks() {
        val mp = player ?: return
        val nextAudio = mp.readAudioOptions()
        if (nextAudio.isNotEmpty() && nextAudio != audioOptions) audioOptions = nextAudio
        val nextAudioId = runCatching { mp.audioTrack }.getOrDefault(-1)
        if (nextAudioId != -1 && nextAudioId != currentAudio) currentAudio = nextAudioId
    }

    LaunchedEffect(player, libVlc, url) {
        val mp = player ?: run {
            error = "No se pudo iniciar el reproductor"
            return@LaunchedEffect
        }
        val vlc = libVlc ?: return@LaunchedEffect
        val handler = Handler(Looper.getMainLooper())
        mp.setEventListener { event ->
            when (event.type) {
                VlcMediaPlayer.Event.EncounteredError -> handler.post {
                    error = "No se pudo reproducir este audio"
                    playing = false
                }
                VlcMediaPlayer.Event.Playing -> handler.post {
                    playing = true
                    ended = false
                    syncTracks()
                }
                VlcMediaPlayer.Event.EndReached -> handler.post {
                    playing = false
                    ended = true
                    syncTracks()
                }
                VlcMediaPlayer.Event.MediaChanged, VlcMediaPlayer.Event.ESAdded,
                VlcMediaPlayer.Event.ESDeleted, VlcMediaPlayer.Event.ESSelected ->
                    handler.post { syncTracks() }
            }
        }
        runCatching {
            val media = VlcMedia(vlc, Uri.parse(url))
            mp.media = media
            media.release()
        }.onFailure { error = "No se pudo abrir el audio: ${it.message}" }
    }
    DisposableEffect(player, libVlc) {
        onDispose {
            runCatching { player?.setEventListener(null as VlcMediaPlayer.EventListener?) }
            runCatching { player?.stop() }
            runCatching { player?.release() }
            runCatching { libVlc?.release() }
        }
    }
    LaunchedEffect(playing, player) {
        val mp = player
        var tick = 0
        while (mp != null) {
            if (tick++ % 5 == 0) syncTracks()
            val current = mp.time
            if (current >= 0) position = current
            val len = mp.length
            if (len > 0) duration = len
            if (playing && !mp.isPlaying && duration > 1 && position >= duration - 600) {
                playing = false
                ended = true
            }
            delay(400)
        }
    }

    val mp = player
    if (mp == null) {
        if (error != null) {
            Text(error ?: "", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
        } else {
            CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp)
        }
        return
    }
    if (error != null) {
        Text(error ?: "", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, textAlign = TextAlign.Center)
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
        if (audioOptions.size > 1) {
            PlayerTrackButton(
                icon = LucideAudioLines,
                label = "Pista de audio",
                options = audioOptions,
                selectedId = currentAudio
            ) { id ->
                runCatching { mp.audioTrack = id }
                currentAudio = id
            }
        }
        Slider(
            value = position.toFloat().coerceIn(0f, duration.toFloat()),
            onValueChange = { value -> position = value.toLong() },
            onValueChangeFinished = {
                runCatching { mp.time = position }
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
                        val finished = ended || (mp.length > 0 && mp.time >= mp.length - 300)
                        if (finished) {
                            ended = false
                            runCatching { mp.stop() }
                            runCatching { mp.play() }
                        } else {
                            runCatching { mp.play() }
                        }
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
