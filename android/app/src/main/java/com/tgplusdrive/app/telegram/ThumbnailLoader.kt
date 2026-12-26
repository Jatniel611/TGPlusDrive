package com.tgplusdrive.app.telegram

import android.content.Context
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
 */
class ThumbnailLoader(
    context: Context,
    private val client: TdClient,
    private val reader: TdIndexReader
) {
    private val dir = File(context.cacheDir, "thumbs").apply { mkdirs() }
    private val failed = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val gate = Semaphore(4)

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
        val cache = File(dir, "${node.id}_$messageId.img")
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
        return null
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
    }
}
