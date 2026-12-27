package com.tgplusdrive.app.telegram

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Base64
import android.util.Log
import com.tgplusdrive.app.data.Category
import com.tgplusdrive.app.data.DriveNode
import com.tgplusdrive.app.data.NodeKind
import com.tgplusdrive.app.data.categoryOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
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
    /** Reintento diferido por clave: un fallo transitorio no la marca para siempre. */
    private val failedUntil = ConcurrentHashMap<String, Long>()
    /** Descarga/copia rápida de miniaturas (no bloquea con la extracción de video). */
    private val gate = Semaphore(4)
    /** Descarga del original para el fallback de imágenes sin thumbnail: una a la vez. */
    private val fallbackGate = Semaphore(1)
    /** Extracción pesada de fotogramas de video (MediaCodec/libVLC). */
    private val extractGate = Semaphore(1)
    private val vlcGate = Semaphore(1)
    private val cacheLock = Any()
    private var cacheBytes = 0L
    private var cacheIndexed = false

    fun canThumb(node: DriveNode): Boolean {
        if (node.kind != NodeKind.File || node.trashed) return false
        val category = categoryOf(node)
        return category == Category.Image || category == Category.Video || category == Category.Pdf
    }

    private data class QuickResult(val file: File?, val extractVideo: Boolean)

    private fun isFailed(key: String): Boolean {
        val until = failedUntil[key] ?: return false
        if (until > System.currentTimeMillis()) return true
        failedUntil.remove(key, until)
        return false
    }

    private fun markFailed(key: String) {
        failedUntil[key] = System.currentTimeMillis() + FAILURE_COOLDOWN_MS
    }

    fun clearFailures() {
        failedUntil.clear()
    }

    suspend fun clearCache() {
        failedUntil.clear()
        withContext(Dispatchers.IO) {
            synchronized(cacheLock) {
                runCatching { dir.listFiles()?.forEach { it.deleteRecursively() } }
                runCatching { dir.mkdirs() }
                cacheBytes = 0L
                cacheIndexed = true
            }
        }
    }

    /**
     * Limpieza periódica: borra formatos antiguos (la v2 guardaba a veces
     * imágenes completas de varios MB), miniaturas de más de 30 días y recorta
     * el total al límite de disco. Así la caché no crece sin control al
     * explorar carpetas.
     */
    suspend fun maintenance() = withContext(Dispatchers.IO) {
        runCatching {
            val cutoff = System.currentTimeMillis() - CACHE_MAX_AGE_MS
            dir.listFiles()?.forEach { file ->
                if (!file.isFile) {
                    runCatching { file.deleteRecursively() }
                    return@forEach
                }
                if (!file.name.endsWith("_$CACHE_VERSION.jpg")) {
                    // No borrar temporales recién creados por una carga en curso.
                    if (file.name.endsWith(".tmp") &&
                        System.currentTimeMillis() - file.lastModified() < 60_000L
                    ) {
                        return@forEach
                    }
                    runCatching { file.delete() }
                    return@forEach
                }
                if (file.lastModified() < cutoff) {
                    runCatching { file.delete() }
                }
            }
            synchronized(cacheLock) {
                cacheIndexed = false
                ensureIndexedLocked()
                trimCacheLocked()
            }
        }.onFailure { Log.w(TAG, "No se pudo mantener la caché de miniaturas", it) }
    }

    private fun cacheFile(node: DriveNode, messageId: Long): File =
        File(dir, "${node.id}_${messageId}_$CACHE_VERSION.jpg")

    private fun touchCache(file: File): File {
        val now = System.currentTimeMillis()
        if (now - file.lastModified() > TOUCH_INTERVAL_MS) {
            runCatching { file.setLastModified(now) }
        }
        return file
    }

    private fun ensureIndexedLocked() {
        if (cacheIndexed) return
        var total = 0L
        runCatching {
            dir.listFiles()?.forEach {
                if (it.isFile && it.name.endsWith("_$CACHE_VERSION.jpg")) total += it.length()
            }
        }
        cacheBytes = total
        cacheIndexed = true
    }

    private fun trimCacheLocked() {
        ensureIndexedLocked()
        if (cacheBytes <= CACHE_MAX_BYTES) return
        val files = runCatching {
            dir.listFiles()?.filter { it.isFile && it.name.endsWith("_$CACHE_VERSION.jpg") }
        }.getOrNull() ?: return
        val sorted = files.sortedBy { it.lastModified() }
        var total = sorted.sumOf { it.length() }
        for (file in sorted) {
            if (total <= CACHE_TRIM_TARGET_BYTES) break
            val len = file.length()
            if (runCatching { file.delete() }.getOrDefault(false)) total -= len
        }
        cacheBytes = total
    }

    private fun commitTmp(tmp: File, dest: File): Boolean = synchronized(cacheLock) {
        return@synchronized try {
            ensureIndexedLocked()
            val oldLen = if (dest.exists()) dest.length() else 0L
            if (dest.exists()) runCatching { dest.delete() }
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                runCatching { tmp.delete() }
            }
            if (!dest.exists() || dest.length() <= 0) {
                runCatching { tmp.delete() }
                return@synchronized false
            }
            cacheBytes = (cacheBytes - oldLen + dest.length()).coerceAtLeast(0L)
            if (cacheBytes > CACHE_MAX_BYTES) trimCacheLocked()
            true
        } catch (_: Throwable) {
            runCatching { tmp.delete() }
            false
        }
    }

    private fun writeNormalized(source: File, dest: File): Boolean {
        var tmp: File? = null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(source.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
            var sample = 1
            while (bounds.outWidth / sample > THUMB_MAX_PX * 2 ||
                bounds.outHeight / sample > THUMB_MAX_PX * 2
            ) sample *= 2
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeFile(source.absolutePath, options) ?: return false
            val scaled = try {
                val maxSide = maxOf(decoded.width, decoded.height)
                if (maxSide > THUMB_MAX_PX) {
                    val ratio = THUMB_MAX_PX.toFloat() / maxSide.toFloat()
                    val w = maxOf(1, (decoded.width * ratio).toInt())
                    val h = maxOf(1, (decoded.height * ratio).toInt())
                    Bitmap.createScaledBitmap(decoded, w, h, true)
                } else {
                    decoded
                }
            } catch (e: Throwable) {
                decoded.recycle()
                throw e
            }
            try {
                val file = File.createTempFile("thumb-", ".tmp", dir)
                tmp = file
                file.outputStream().buffered().use { out ->
                    if (!scaled.compress(Bitmap.CompressFormat.JPEG, THUMB_JPEG_QUALITY, out)) {
                        error("No se pudo comprimir la miniatura")
                    }
                }
                commitTmp(file, dest)
            } finally {
                if (scaled !== decoded) runCatching { scaled.recycle() }
                decoded.recycle()
            }
        } catch (e: Throwable) {
            runCatching { tmp?.delete() }
            false
        }
    }

    private fun writeBytes(bytes: ByteArray, dest: File): Boolean {
        if (bytes.isEmpty() || bytes.size > MAX_MINI_BYTES) return false
        var tmp: File? = null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
            val file = File.createTempFile("thumb-", ".tmp", dir)
            tmp = file
            file.writeBytes(bytes)
            commitTmp(file, dest)
        } catch (_: Throwable) {
            runCatching { tmp?.delete() }
            false
        }
    }

    private fun writeJpegBitmap(bitmap: Bitmap, dest: File): Boolean {
        var tmp: File? = null
        return try {
            val file = File.createTempFile("thumb-", ".tmp", dir)
            tmp = file
            file.outputStream().buffered().use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, THUMB_JPEG_QUALITY, out)) {
                    error("No se pudo comprimir el fotograma")
                }
            }
            commitTmp(file, dest)
        } catch (_: Throwable) {
            runCatching { tmp?.delete() }
            false
        }
    }

    suspend fun load(node: DriveNode): File? {
        if (!canThumb(node)) return null
        val messageId = node.storage?.messageId
            ?: node.storage?.parts?.firstOrNull()?.messageId
            ?: return null
        // v4: JPEG ligero normalizado (máx. 384 px, q78) con límite de disco.
        val cache = cacheFile(node, messageId)
        if (cache.exists() && cache.length() > 0) return touchCache(cache)
        val key = "${node.id}:$messageId"
        if (isFailed(key)) return null
        val quick = withContext(Dispatchers.IO) {
            gate.withPermit {
                if (cache.exists() && cache.length() > 0) {
                    return@withPermit QuickResult(touchCache(cache), false)
                }
                if (isFailed(key)) return@withPermit QuickResult(null, false)
                try {
                    fetchQuick(node, messageId, cache)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "No se pudo cargar la miniatura", e)
                    markFailed(key)
                    QuickResult(null, false)
                }
            }
        }
        if (quick.file != null) {
            failedUntil.remove(key)
            return quick.file
        }
        if (!quick.extractVideo) return null
        // Telegram no generó miniatura (típico en MKV): extraer un fotograma
        // por streaming con su propio semáforo, sin ocupar el de miniaturas.
        return withContext(Dispatchers.IO) {
            extractGate.withPermit {
                if (cache.exists() && cache.length() > 0) return@withPermit touchCache(cache)
                if (isFailed(key)) return@withPermit null
                try {
                    val frame = extractVideoFrame(node, cache)
                    if (frame != null) {
                        failedUntil.remove(key)
                        frame
                    } else {
                        markFailed(key)
                        null
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "No se pudo extraer la miniatura de video", e)
                    markFailed(key)
                    null
                }
            }
        }
    }

    private suspend fun fetchQuick(node: DriveNode, messageId: Long, cache: File): QuickResult {
        val message = reader.getSavedMessage(messageId)
        val source = message?.let { extractSource(it) }

        if (source != null) {
            if (source.thumbnailFileId != 0) {
                var tdPath: String? = null
                val ok = runCatching {
                    tdPath = downloadFile(source.thumbnailFileId, timeoutMs = 20_000)
                    val file = tdPath?.let { File(it) }
                    file != null && file.exists() && file.length() > 0 && writeNormalized(file, cache)
                }.getOrDefault(false)
                // La miniatura ya está en cache/thumbs (o no sirvió): soltar la de TDLib.
                // Además se borra el archivo físico por si deleteFile solo limpia su BD.
                tdPath?.let { runCatching { File(it).delete() } }
                deleteTdFile(source.thumbnailFileId)
                if (ok) return QuickResult(cache, false)
            }

            if (source.miniBytes != null && source.miniBytes.isNotEmpty()) {
                if (writeBytes(source.miniBytes, cache)) return QuickResult(cache, false)
            }

            // Último recurso para imágenes sin miniatura de Telegram: descargar
            // el original (si es razonable) y guardar SOLO una miniatura
            // redimensionada; nunca el archivo completo en cache/thumbs.
            if (categoryOf(node) == Category.Image &&
                source.mainFileId != 0 &&
                node.size in 1..MAX_FALLBACK_IMAGE_BYTES
            ) {
                // Solo una descarga de original a la vez y con tope pequeño:
                // así el pico temporal de `telegram/files` no se dispara.
                val ok = fallbackGate.withPermit {
                    var tdPath: String? = null
                    val written = runCatching {
                        tdPath = downloadFile(source.mainFileId, timeoutMs = 45_000)
                        val file = tdPath?.let { File(it) }
                        file != null && file.exists() && file.length() > 0 && writeNormalized(file, cache)
                    }.getOrDefault(false)
                    tdPath?.let { runCatching { File(it).delete() } }
                    deleteTdFile(source.mainFileId)
                    written
                }
                if (ok) return QuickResult(cache, false)
            }
        }

        if (categoryOf(node) == Category.Video) {
            return QuickResult(null, true)
        }
        return QuickResult(null, false)
    }

    private suspend fun deleteTdFile(fileId: Int) {
        if (fileId == 0) return
        val localPath = runCatching {
            client.request("getFile", mapOf("file_id" to fileId), timeoutMs = 5_000)
                ?.optJSONObject("local")
                ?.optString("path")
                ?.takeIf { it.isNotBlank() }
        }.getOrNull()
        runCatching {
            client.request(
                "cancelDownloadFile",
                mapOf("file_id" to fileId, "only_if_pending" to true),
                timeoutMs = 10_000
            )
        }
        runCatching {
            client.request("deleteFile", mapOf("file_id" to fileId), timeoutMs = 10_000)
        }
        // Cinturón y tirantes: si TDLib dejara el archivo físico, borrarlo.
        localPath?.let { runCatching { File(it).delete() } }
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
                if (writeJpegBitmap(frame, cache)) cache else null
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
        val maxSide = maxOf(raw.width, raw.height)
        if (maxSide <= FRAME_MAX_WIDTH) return raw
        val ratio = FRAME_MAX_WIDTH.toFloat() / maxSide.toFloat()
        val width = maxOf(1, (raw.width * ratio).toInt())
        val height = maxOf(1, (raw.height * ratio).toInt())
        val scaled = Bitmap.createScaledBitmap(raw, width, height, true)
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

    /**
     * Descarga síncrona (las miniaturas pesan poco): evita el sondeo cada
     * 250 ms. Si TDLib cree que el archivo ya está pero faltara en disco
     * (p. ej. tras liberar la caché), se limpia su estado y se reintenta.
     */
    private suspend fun downloadFile(fileId: Int, timeoutMs: Long): String? {
        if (fileId == 0) return null
        var path = requestDownload(fileId, timeoutMs)
        if (path != null && File(path).exists() && File(path).length() > 0) return path
        if (path != null) {
            deleteTdFile(fileId)
            path = requestDownload(fileId, timeoutMs)
            if (path != null && File(path).exists() && File(path).length() > 0) return path
        }
        return null
    }

    private suspend fun requestDownload(fileId: Int, timeoutMs: Long): String? {
        val result = client.request(
            method = "downloadFile",
            params = mapOf(
                "file_id" to fileId,
                "priority" to 16,
                "offset" to 0L,
                "limit" to 0,
                "synchronous" to true
            ),
            timeoutMs = timeoutMs
        ) ?: return null
        return completedPath(result)
    }

    private fun completedPath(file: JSONObject?): String? {
        val local = file?.optJSONObject("local") ?: return null
        if (!local.optBoolean("is_downloading_completed")) return null
        return local.optString("path").takeIf { it.isNotBlank() }
    }

    companion object {
        private const val TAG = "TGPlusDrive"
        private const val CACHE_VERSION = "v4"
        private const val MAX_FALLBACK_IMAGE_BYTES = 4L * 1024L * 1024L
        private const val MAX_MINI_BYTES = 64L * 1024L
        private const val THUMB_MAX_PX = 384
        private const val THUMB_JPEG_QUALITY = 78
        private const val FRAME_MAX_WIDTH = 384
        /** Límite duro de cache/thumbs; al superarlo se recorta a [CACHE_TRIM_TARGET_BYTES]. */
        private const val CACHE_MAX_BYTES = 48L * 1024L * 1024L
        private const val CACHE_TRIM_TARGET_BYTES = 32L * 1024L * 1024L
        private const val CACHE_MAX_AGE_MS = 30L * 24L * 60L * 60L * 1000L
        private const val TOUCH_INTERVAL_MS = 60L * 60L * 1000L
        private const val MAX_FRAME_ATTEMPTS = 4
        private const val BLACK_LUMA_THRESHOLD = 12L
        private const val FAILURE_COOLDOWN_MS = 60_000L
    }
}
