package com.tgplusdrive.app.telegram

import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Extrae un fotograma de un video remoto usando MediaExtractor + MediaCodec
 * (salida YUV en memoria, sin superficie) sobre un MediaDataSource con Range
 * HTTP. A diferencia de MediaMetadataRetriever por HTTP, permite buscar por
 * cues (MKV/MP4) y decodificar el keyframe sin descargar el archivo completo.
 */
class VideoFrameExtractor(private val url: String, totalSize: Long) {
    private val tag = "TGPlusDrive"
    private val totalSize = totalSize

    private inner class RangeDataSource : MediaDataSource() {
        private var cacheStart = -1L
        private var cache = ByteArray(0)

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
            if (position < 0 || length <= 0) return -1
            if (totalSize in 1..position) return -1
            var copied = 0
            var pos = position
            var outOff = offset
            var remaining = length
            while (remaining > 0) {
                if (cacheStart < 0 || pos < cacheStart || pos >= cacheStart + cache.size) {
                    fillCache(pos)
                    if (cache.isEmpty()) break
                }
                val inCache = (pos - cacheStart).toInt()
                val n = minOf(remaining, cache.size - inCache)
                System.arraycopy(cache, inCache, buffer, outOff, n)
                copied += n
                pos += n
                outOff += n
                remaining -= n
            }
            return if (copied > 0) copied else -1
        }

        private fun fillCache(position: Long) {
            val end = if (totalSize > 0) minOf(totalSize - 1, position + CACHE_BLOCK - 1) else position + CACHE_BLOCK - 1
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("Range", "bytes=$position-$end")
            }
            try {
                val code = conn.responseCode
                if (code != 206 && code != 200) {
                    cache = ByteArray(0)
                    if (code == 416) return
                    throw IOException("HTTP $code")
                }
                val bytes = conn.inputStream.use { it.readBytes() }
                if (code == 200 && position > 0) {
                    if (position >= bytes.size) {
                        cache = ByteArray(0)
                        return
                    }
                    cacheStart = position
                    cache = bytes.copyOfRange(position.toInt(), bytes.size)
                } else {
                    cacheStart = if (code == 206) position else 0L
                    cache = bytes
                }
            } finally {
                conn.disconnect()
            }
        }

        override fun getSize(): Long = totalSize

        override fun close() {
            cache = ByteArray(0)
        }
    }

    private data class TrackInfo(val index: Int, val format: MediaFormat, val mime: String)

    /** Duración declarada por el contenedor (0 si no se puede leer). */
    fun durationMs(): Long {
        val dataSource = RangeDataSource()
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(dataSource)
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                    return if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) / 1000L else 0L
                }
            }
            0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { extractor.release() }
            runCatching { dataSource.close() }
        }
    }

    fun extract(atMs: Long): Bitmap? {
        val dataSource = RangeDataSource()
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(dataSource)
            var video: TrackInfo? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    video = TrackInfo(i, f, mime)
                    break
                }
            }
            val track = video ?: return null
            val format = track.format
            extractor.selectTrack(track.index)
            extractor.seekTo(atMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

            // Algunos decodificadores de hardware (p. ej. HEVC 10 bits en
            // emuladores o gamas bajas) fallan al decodificar el keyframe;
            // se prueban los demás decodificadores disponibles (incluido el
            // software de Android) antes de rendirse.
            for (codecName in decoderCandidates(track.mime, format)) {
                val bitmap = decodeFrame(extractor, format, codecName)
                if (bitmap != null) return bitmap
                // Volver al keyframe pedido antes de probar otro decodificador.
                extractor.seekTo(atMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }
            return null
        } catch (e: Throwable) {
            Log.w(tag, "VideoFrameExtractor error", e)
            return null
        } finally {
            runCatching { extractor.release() }
            runCatching { dataSource.close() }
        }
    }

    private fun decoderCandidates(mime: String, format: MediaFormat): List<String> {
        val names = ArrayList<String>()
        runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            for (info in list) {
                if (info.isEncoder || !info.supportedTypes.any { it.equals(mime, ignoreCase = true) }) continue
                if (info.name !in names) names.add(info.name)
            }
        }
        if (names.isEmpty()) {
            runCatching { MediaCodec.createDecoderByType(mime).name }.getOrNull()?.let { names.add(it) }
        }
        // Primero hardware (rápido); si falla, el software de Android (más lento
        // pero suele soportar perfiles de 10 bits que el hardware no).
        return names.sortedBy { if (it.startsWith("c2.android.") || it.startsWith("OMX.google.")) 1 else 0 }
    }

    private fun decodeFrame(extractor: MediaExtractor, format: MediaFormat, codecName: String): Bitmap? {
        var codec: MediaCodec? = null
        try {
            val decoder = MediaCodec.createByCodecName(codecName)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            val deadline = System.currentTimeMillis() + 15_000
            while (System.currentTimeMillis() < deadline) {
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(20_000)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx) ?: return null
                        inBuf.clear()
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val sampleTime = extractor.sampleTime
                            val flags = if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                                MediaCodec.BUFFER_FLAG_KEY_FRAME
                            } else 0
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, sampleTime, flags)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = decoder.dequeueOutputBuffer(info, 20_000)
                if (outIdx >= 0) {
                    if (info.size > 0) {
                        val image = decoder.getOutputImage(outIdx)
                        if (image != null) {
                            val bitmap = imageToBitmap(image)
                            if (bitmap != null) {
                                decoder.releaseOutputBuffer(outIdx, false)
                                return bitmap
                            }
                        }
                    }
                    decoder.releaseOutputBuffer(outIdx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
                if (!inputDone && outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    Thread.sleep(5)
                }
            }
            return null
        } catch (e: Throwable) {
            Log.d(tag, "VideoFrameExtractor: $codecName falló (${e.message})")
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
        }
    }

    private fun imageToBitmap(image: Image): Bitmap? {
        val crop = image.cropRect
        val width = crop.width()
        val height = crop.height()
        if (width <= 0 || height <= 0) return null
        val planes = image.planes
        if (planes.size < 3) return null
        val yBuf = planes[0].buffer
        val uBuf = planes[1].buffer
        val vBuf = planes[2].buffer
        val yRow = planes[0].rowStride
        val yPix = planes[0].pixelStride
        val uRow = planes[1].rowStride
        val uPix = planes[1].pixelStride
        val vRow = planes[2].rowStride
        val vPix = planes[2].pixelStride
        val left = crop.left
        val top = crop.top
        val pixels = IntArray(width * height)
        val yBase = top * yRow + left * yPix
        val uvTop = top / 2
        val uvLeft = left / 2
        var out = 0
        for (row in 0 until height) {
            val yPos = yBase + row * yRow
            val uvRow = uvTop + row / 2
            for (col in 0 until width) {
                val yv = (yBuf.get(yPos + col * yPix).toInt() and 0xFF)
                val uvCol = uvLeft + col / 2
                val uv = (uBuf.get(uvRow * uRow + uvCol * uPix).toInt() and 0xFF) - 128
                val vv = (vBuf.get(uvRow * vRow + uvCol * vPix).toInt() and 0xFF) - 128
                val c = (yv - 16).coerceAtLeast(0)
                val r = ((298 * c + 409 * vv + 128) shr 8).coerceIn(0, 255)
                val g = ((298 * c - 100 * uv - 208 * vv + 128) shr 8).coerceIn(0, 255)
                val b = ((298 * c + 516 * uv + 128) shr 8).coerceIn(0, 255)
                pixels[out++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    companion object {
        private const val CACHE_BLOCK = 512L * 1024L
    }
}
