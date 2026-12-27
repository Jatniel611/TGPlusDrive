package com.tgplusdrive.app.telegram

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import android.util.Log
import com.tgplusdrive.app.data.Category
import com.tgplusdrive.app.data.DriveNode
import com.tgplusdrive.app.data.NodeKind
import com.tgplusdrive.app.data.categoryOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Miniaturas de la rejilla en Android, equivalentes a las del PC.
 *
 * TDLib ya expone en cada mensaje la miniatura que generó Telegram
 * (`document.thumbnail` / `minithumbnail`, o el tamaño pequeño de una foto).
 * Se descarga esa miniatura (no el archivo completo), se guarda en la caché
 * local de la app y la UI la decodifica con muestras para no gastar memoria.
 *
 * Si Telegram no generó miniatura (típico en MKV), se extrae un fotograma por
 * streaming igual que hace el PC con mpv.
 */
class ThumbnailLoader(
    context: Context,
    private val client: TdClient,
    private val reader: TdIndexReader,
    private val openVideoStream: suspend (DriveNode) -> StreamHandle? = { null },
    private val releaseVideoStream: (String) -> Unit = {}
) {
    private val dir = File(context.cacheDir, "thumbs").apply { mkdirs() }
    private val appContext = context.applicationContext
    private val failed = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val gate = Semaphore(4)
    private val vlcGate = Semaphore(1)

    fun canThumb(node: DriveNode): Boolean {
        if (node.kind != NodeKind.File || node.trashed) return false
        val category = categoryOf(node)
        return category == Category.Image || category == Category.Video || category == Category.Pdf
    }

    suspend fun load(node: DriveNode): File? {
        if (!canThumb(node)) return null
        val messageId = node.storage?.messageId
            ?: node.storage?.parts?.firstOrNull()?.messageId
            ?: return null
        // v2: invalida miniaturas negras que versiones anteriores guardaron
        // al extraer fotogramas con MediaMetadataRetriever por HTTP.
        val cache = File(dir, "${node.id}_${messageId}_v2.img")
        if (cache.exists() && cache.length() > 0) return cache
        val key = "${node.id}:$messageId"
        if (failed.contains(key)) return null
        return withContext(Dispatchers.IO) {
            gate.withPermit {
                if (cache.exists() && cache.length() > 0) return@withPermit cache
                if (failed.contains(key)) return@withPermit null
                val result = runCatching { fetch(node, messageId, cache) }
                    .onFailure { Log.w(TAG, "No se pudo cargar la miniatura", it) }
                    .getOrNull()
                if (result == null) failed.add(key)
                result
            }
        }
    }

    private suspend fun fetch(node: DriveNode, messageId: Long, cache: File): File? {
        val message = reader.getSavedMessage(messageId) ?: return null
        val source = extractSource(message) ?: return null

        if (source.thumbnailFileId != 0) {
            val path = downloadFile(source.thumbnailFileId, timeoutPolls = 60)
            if (path != null) {
                val file = File(path)
                if (file.exists() && file.length() > 0) {
                    val tmp = File(dir, "${cache.name}.tmp")
                    val copied = runCatching {
                        file.inputStream().use { input ->
                            tmp.outputStream().use { output -> input.copyTo(output) }
                        }
                        if (cache.exists()) cache.delete()
                        if (!tmp.renameTo(cache)) {
                            tmp.copyTo(cache, overwrite = true)
                            tmp.delete()
                        }
                    }.isSuccess
                    if (!copied) tmp.delete()
                    if (cache.exists() && cache.length() > 0) return cache
                }
            }
        }

        if (source.miniBytes != null && source.miniBytes.isNotEmpty()) {
            runCatching { cache.writeBytes(source.miniBytes) }
            if (cache.exists() && cache.length() > 0) return cache
        }

        // Último recurso para imágenes pequeñas sin miniatura de Telegram:
        // descargar el original (solo si es razonable) y decodificarlo muestreado.
        if (categoryOf(node) == Category.Image &&
            source.mainFileId != 0 &&
            node.size in 1..MAX_FALLBACK_IMAGE_BYTES
        ) {
            val path = downloadFile(source.mainFileId, timeoutPolls = 180)
            if (path != null) {
                val file = File(path)
                if (file.exists() && file.length() > 0) return file
            }
        }

        // Telegram no generó miniatura (típico en MKV): extraer un fotograma
        // por streaming, como hace el PC con mpv.
        if (categoryOf(node) == Category.Video) {
            extractVideoFrame(node, cache)?.let { return it }
        }
        return null
    }

    private suspend fun extractVideoFrame(node: DriveNode, cache: File): File? {
        val handle = openVideoStream(node) ?: return null
        return try {
            val durationMs = withContext(Dispatchers.IO) {
                runCatching { VideoFrameExtractor(handle.url, node.size).durationMs() }.getOrDefault(0L)
            }
            val candidates = frameCandidates(durationMs)
            var bitmap = withContext(Dispatchers.IO) {
                runCatching { readCodecFrame(handle.url, node.size, candidates) }
                    .onFailure { Log.w(TAG, "No se pudo extraer fotograma de ${node.name}", it) }
                    .getOrNull()
            }
            if (bitmap == null) {
                // MediaCodec no pudo decodificar (p. ej. HEVC Main 10 en un
                // dispositivo sin decodificador de 10 bits): libVLC por software.
                bitmap = vlcGate.withPermit {
                    withContext(Dispatchers.IO) {
                        runCatching { readVlcFrame(handle.url, candidates, node.name) }
                            .onFailure { Log.w(TAG, "No se pudo extraer fotograma (VLC) de ${node.name}", it) }
                            .getOrNull()
                    }
                }
            }
            val frame = bitmap ?: return null
            try {
                val tmp = File(dir, "${cache.name}.tmp")
                val written = runCatching {
                    tmp.outputStream().use { out ->
                        if (!frame.compress(Bitmap.CompressFormat.JPEG, FRAME_JPEG_QUALITY, out)) {
                            error("No se pudo comprimir el fotograma")
                        }
                    }
                    if (cache.exists()) cache.delete()
                    if (!tmp.renameTo(cache)) {
                        tmp.copyTo(cache, overwrite = true)
                        tmp.delete()
                    }
                }.isSuccess
                if (!written) tmp.delete()
                if (cache.exists() && cache.length() > 0) cache else null
            } finally {
                frame.recycle()
            }
        } finally {
            releaseVideoStream(handle.token)
        }
    }

    /** Mismo instante que el PC (10 s) y alternativas si la escena es negra. */
    private fun frameCandidates(durationMs: Long): List<Long> {
        val list = ArrayList<Long>(5)
        if (durationMs > 30_000L) {
            list.add(10_000L)
            if (durationMs > 31_000L) list.add(30_000L)
            if (durationMs > 61_000L) list.add(60_000L)
            list.add(durationMs / 5L)
        } else if (durationMs > 0L) {
            list.add(durationMs / 3L)
        } else {
            list.add(10_000L)
        }
        list.add(0L)
        return list.distinct()
    }

    /**
     * MediaMetadataRetriever por HTTP devuelve fotogramas negros con archivos
     * grandes (Stagefright lee secuencialmente sin aplicar seek), así que se
     * decodifica el keyframe con MediaExtractor + MediaCodec sobre un
     * MediaDataSource con Range, que respeta los cues del MKV/MP4.
     */
    private fun readCodecFrame(url: String, size: Long, candidates: List<Long>): Bitmap? {
        val extractor = VideoFrameExtractor(url, size)
        var fallback: Bitmap? = null
        var attempts = 0
        for (atMs in candidates) {
            if (attempts >= MAX_FRAME_ATTEMPTS) break
            attempts++
            val candidate = extractor.extract(atMs)
            if (candidate == null) {
                // Si el primer intento ni siquiera decodifica, el dispositivo
                // no tiene decodificador para este códec (p. ej. HEVC 10 bits).
                if (attempts == 1) {
                    fallback?.recycle()
                    return null
                }
                continue
            }
            if (isMostlyBlack(candidate)) {
                if (fallback == null) fallback = candidate else candidate.recycle()
                continue
            }
            fallback?.recycle()
            return scaleFrame(candidate)
        }
        return fallback?.let { scaleFrame(it) }
    }

    private fun readVlcFrame(url: String, candidates: List<Long>, name: String): Bitmap? {
        val vlc = VlcFrameExtractor(appContext)
        var fallback: Bitmap? = null
        var attempts = 0
        for (atMs in candidates) {
            if (attempts >= MAX_FRAME_ATTEMPTS) break
            attempts++
            val candidate = vlc.extract(url, atMs) ?: continue
            if (isMostlyBlack(candidate)) {
                if (fallback == null) fallback = candidate else candidate.recycle()
                continue
            }
            if (fallback != null && fallback !== candidate) fallback.recycle()
            return scaleFrame(candidate)
        }
        if (fallback == null) {
            Log.d(TAG, "Miniatura ${name.take(40)}: sin fotograma (VLC)")
        }
        return fallback?.let { scaleFrame(it) }
    }

    /** Descarta fotogramas casi negros para no dejar la tarjeta en negro. */
    private fun isMostlyBlack(bitmap: Bitmap): Boolean {
        val small = Bitmap.createScaledBitmap(bitmap, 32, 18, true)
        return try {
            var sum = 0L
            var count = 0
            for (y in 0 until small.height) {
                for (x in 0 until small.width) {
                    val color = small.getPixel(x, y)
                    val luma = (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114) / 1000
                    sum += luma
                    count++
                }
            }
            count > 0 && sum / count < BLACK_LUMA_THRESHOLD
        } finally {
            small.recycle()
        }
    }

    private fun scaleFrame(raw: Bitmap): Bitmap {
        if (raw.width <= FRAME_MAX_WIDTH) return raw
        val height = maxOf(1, (raw.height.toLong() * FRAME_MAX_WIDTH / raw.width).toInt())
        val scaled = Bitmap.createScaledBitmap(raw, FRAME_MAX_WIDTH, height, true)
        if (scaled !== raw) raw.recycle()
        return scaled
    }

    private data class ThumbSource(
        val thumbnailFileId: Int,
        val miniBytes: ByteArray?,
        val mainFileId: Int
    )

    private fun extractSource(message: JSONObject): ThumbSource? {
        val content = message.optJSONObject("content") ?: return null
        return when (content.optString("@type")) {
            "messageDocument" -> {
                val document = content.optJSONObject("document") ?: return null
                ThumbSource(
                    thumbnailFileId = thumbnailFileId(document.optJSONObject("thumbnail")),
                    miniBytes = miniBytes(document.optJSONObject("minithumbnail")),
                    mainFileId = document.optJSONObject("document")?.optInt("id") ?: 0
                )
            }
            "messagePhoto" -> {
                val photo = content.optJSONObject("photo") ?: return null
                val sizes = photo.optJSONArray("sizes")
                var smallBig = 0
                var smallBigArea = Long.MAX_VALUE
                var smallest = 0
                var smallestArea = Long.MAX_VALUE
                if (sizes != null) {
                    for (i in 0 until sizes.length()) {
                        val size = sizes.optJSONObject(i) ?: continue
                        val width = size.optInt("width")
                        val height = size.optInt("height")
                        val fileId = size.optJSONObject("photo")?.optInt("id")?.takeIf { it != 0 }
                            ?: size.optJSONObject("file")?.optInt("id")?.takeIf { it != 0 }
                            ?: continue
                        val area = width.toLong() * height.toLong()
                        if (area <= 0L) continue
                        if (area < smallestArea) {
                            smallestArea = area
                            smallest = fileId
                        }
                        if (width >= 160 && height >= 160 && area < smallBigArea) {
                            smallBigArea = area
                            smallBig = fileId
                        }
                    }
                }
                val chosen = if (smallBig != 0) smallBig else smallest
                ThumbSource(
                    thumbnailFileId = chosen,
                    miniBytes = miniBytes(photo.optJSONObject("minithumbnail")),
                    mainFileId = 0
                )
            }
            "messageVideo" -> {
                val video = content.optJSONObject("video") ?: return null
                ThumbSource(
                    thumbnailFileId = thumbnailFileId(video.optJSONObject("thumbnail")),
                    miniBytes = miniBytes(video.optJSONObject("minithumbnail")),
                    mainFileId = video.optJSONObject("video")?.optInt("id") ?: 0
                )
            }
            "messageAnimation" -> {
                val animation = content.optJSONObject("animation") ?: return null
                ThumbSource(
                    thumbnailFileId = thumbnailFileId(animation.optJSONObject("thumbnail")),
                    miniBytes = miniBytes(animation.optJSONObject("minithumbnail")),
                    mainFileId = animation.optJSONObject("animation")?.optInt("id") ?: 0
                )
            }
            else -> null
        }
    }

    /** Admite `thumbnail.file.id` (TDLib actual) y `photoSize.photo.id` (antiguo). */
    private fun thumbnailFileId(thumbnail: JSONObject?): Int {
        if (thumbnail == null) return 0
        thumbnail.optJSONObject("file")?.optInt("id")?.takeIf { it != 0 }?.let { return it }
        thumbnail.optJSONObject("photo")?.optInt("id")?.takeIf { it != 0 }?.let { return it }
        return 0
    }

    private fun miniBytes(mini: JSONObject?): ByteArray? {
        if (mini == null) return null
        val data = mini.optString("data")
        if (data.isBlank()) return null
        return runCatching { Base64.decode(data, Base64.DEFAULT) }.getOrNull()
    }

    private suspend fun downloadFile(fileId: Int, timeoutPolls: Int): String? {
        if (fileId == 0) return null
        val initial = client.request("getFile", mapOf("file_id" to fileId), timeoutMs = 15_000)
        completedPath(initial)?.let { return it }
        client.request(
            method = "downloadFile",
            params = mapOf(
                "file_id" to fileId,
                "priority" to 16,
                "offset" to 0L,
                "limit" to 0,
                "synchronous" to false
            ),
            timeoutMs = 15_000
        )
        var idle = 0
        repeat(timeoutPolls) {
            val current = client.request("getFile", mapOf("file_id" to fileId), timeoutMs = 15_000)
            completedPath(current)?.let { return it }
            val local = current?.optJSONObject("local")
            if (local?.optBoolean("is_downloading_active") == false) {
                idle++
                if (idle > 4) return null
            } else {
                idle = 0
            }
            delay(250)
        }
        return null
    }

    private fun completedPath(file: JSONObject?): String? {
        val local = file?.optJSONObject("local") ?: return null
        if (!local.optBoolean("is_downloading_completed")) return null
        return local.optString("path").takeIf { it.isNotBlank() }
    }

    companion object {
        private const val TAG = "TGPlusDrive"
        private const val MAX_FALLBACK_IMAGE_BYTES = 12L * 1024L * 1024L
        private const val FRAME_MAX_WIDTH = 512
        private const val FRAME_JPEG_QUALITY = 82
        private const val MAX_FRAME_ATTEMPTS = 4
        private const val BLACK_LUMA_THRESHOLD = 12L
    }
}
