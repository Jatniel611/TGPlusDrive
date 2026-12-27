package com.tgplusdrive.app.telegram

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Parte lógica de un archivo para el streaming por rangos. */
data class StreamPart(
    val messageId: Long,
    val fileId: String?,
    val size: Long,
    val offset: Long
)

/** Sesión de streaming activa (una por archivo abierto en el visor). */
class StreamHandle(val token: String, val url: String)

/**
 * Servidor HTTP local con soporte de `Range` para reproducir archivos de
 * Telegram sin descargarlos completos (equivalente a `mediaServer.ts` del PC).
 *
 * Los bytes se piden a TDLib por tramos (`downloadFile` con offset/limit) y se
 * leen del archivo parcial que TDLib escribe en disco a sus offsets reales.
 * LibVLC hace peticiones Range al reproducir y al buscar (seek), de modo que
 * solo se descarga lo que hace falta.
 *
 * TDLib solo prioriza una ventana por archivo a la vez. libVLC puede abrir
 * varias conexiones pidiendo posiciones distintas (cabecera, cola, seek);
 * `FileState` coordina esas ventanas para no cancelar/relanzar descargas en
 * bucle: si la posición pedida cae dentro de la ventana activa solo espera, y
 * si está fuera se alterna entre conexiones con un tiempo mínimo por ventana.
 */
class MediaStreamServer(
    private val client: TdClient,
    private val fileIdFor: suspend (Long) -> Int
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val server: ServerSocket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
    private val sessions = ConcurrentHashMap<String, StreamSession>()
    private val fileStates = ConcurrentHashMap<Int, FileState>()
    @Volatile
    private var closed = false

    private class FileState {
        val lock = Any()

        /** Ventana que pedimos a TDLib (offset absoluto dentro de la parte). */
        var windowStart = -1L
        var windowLimit = 0L
        var lastIssuedAt = 0L
        var lastSwitchAt = 0L
    }

    private class StreamSession(
        val token: String,
        val name: String,
        val mime: String,
        val totalSize: Long,
        val parts: List<StreamPart>,
        val maxBytes: Long? = null,
        val fileIds: ConcurrentHashMap<Long, Int> = ConcurrentHashMap(),
        val localPaths: ConcurrentHashMap<Int, String> = ConcurrentHashMap(),
        val servedBytes: java.util.concurrent.atomic.AtomicLong = java.util.concurrent.atomic.AtomicLong(0),
        val released: AtomicBoolean = AtomicBoolean(false),
        val sockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    )

    init {
        scope.launch { acceptLoop() }
    }

    val port: Int get() = server.localPort

    /**
     * Registra un archivo y devuelve la URL local con extensión (libVLC y el
     * detector de formato usan la extensión del nombre).
     */
    fun register(
        nodeId: String,
        name: String,
        mime: String,
        size: Long,
        parts: List<StreamPart>,
        maxBytes: Long? = null
    ): StreamHandle? {
        if (closed || parts.isEmpty()) return null
        val ordered = parts.sortedBy { it.offset }
        val total = if (size > 0) size else ordered.maxOf { it.offset + it.size }
        if (total <= 0) return null
        val token = UUID.randomUUID().toString().replace("-", "")
        val session = StreamSession(token, name, mime, total, ordered, maxBytes)
        sessions[token] = session
        val encodedName = runCatching {
            URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        }.getOrElse { "file" }
        val url = "http://127.0.0.1:$port/stream/$token/$encodedName"
        Log.i(TAG, "Stream registrado para $nodeId ($total bytes, ${ordered.size} parte(s))")
        return StreamHandle(token, url)
    }

    /**
     * Libera la sesión, cancela descargas parciales y borra de la caché de
     * TDLib lo que se haya descargado para reproducir este archivo. Así un
     * video o una canción no dejan GB acumulados en el almacenamiento interno.
     */
    fun release(token: String) {
        val session = sessions.remove(token) ?: return
        session.released.set(true)
        for (socket in session.sockets.toList()) runCatching { socket.close() }
        session.sockets.clear()
        val fileIds = session.fileIds.values.toSet()
        for (fileId in fileIds) {
            fileStates.remove(fileId)
            val knownPath = session.localPaths[fileId]
            scope.launch {
                val localPath = runCatching {
                    client.request("getFile", mapOf("file_id" to fileId), timeoutMs = 5_000)
                        ?.optJSONObject("local")
                        ?.optString("path")
                        ?.takeIf { it.isNotBlank() }
                }.getOrNull() ?: knownPath
                runCatching {
                    client.request(
                        "cancelDownloadFile",
                        mapOf("file_id" to fileId, "only_if_pending" to true),
                        timeoutMs = 10_000
                    )
                }
                runCatching {
                    client.request(
                        "deleteFile",
                        mapOf("file_id" to fileId),
                        timeoutMs = 10_000
                    )
                }
                // Cinturón y tirantes: si TDLib dejara el parcial en disco, borrarlo.
                localPath?.let { runCatching { File(it).delete() } }
                knownPath?.let { runCatching { File(it).delete() } }
            }
        }
    }

    fun releaseAll() {
        sessions.keys.toList().forEach { release(it) }
    }

    fun shutdown() {
        closed = true
        releaseAll()
        runCatching { server.close() }
        fileStates.clear()
        scope.cancel()
    }

    private suspend fun acceptLoop() {
        while (scope.isActive && !closed) {
            val socket = try {
                server.accept()
            } catch (e: Throwable) {
                if (closed) return
                Log.w(TAG, "Stream accept failed: ${e.message}")
                delay(200)
                continue
            }
            scope.launch { handleConnection(socket) }
        }
    }

    private suspend fun handleConnection(socket: Socket) {
        var activeSession: StreamSession? = null
        try {
            socket.soTimeout = 60_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())
            val head = readHeaders(input) ?: return
            val lines = head.split("\r\n")
            val requestLine = lines.firstOrNull()?.split(" ") ?: return
            val method = requestLine.getOrNull(0)?.uppercase() ?: return
            val target = requestLine.getOrNull(1) ?: return
            if (method != "GET" && method != "HEAD") {
                writeSimple(output, 405, "Method Not Allowed")
                return
            }
            val path = target.substringBefore('?')
            val token = path.removePrefix("/stream/").substringBefore('/')
            val session = sessions[token]
            if (session == null || session.released.get()) {
                writeSimple(output, 404, "Not Found")
                return
            }
            activeSession = session
            session.sockets.add(socket)
            val rangeHeader = lines.drop(1).firstOrNull {
                it.substringBefore(':').trim().equals("Range", ignoreCase = true)
            }?.substringAfter(':')?.trim()
            val range = parseRange(rangeHeader, session.totalSize)
            if (range == null) {
                output.write(
                    ("HTTP/1.1 416 Range Not Satisfiable\r\n" +
                        "Content-Range: bytes */${session.totalSize}\r\n" +
                        "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
                )
                output.flush()
                return
            }
            val (start, end) = range
            val length = end - start + 1
            val partial = start > 0 || end < session.totalSize - 1
            val status = if (partial) "206 Partial Content" else "200 OK"
            val headers = buildString {
                append("HTTP/1.1 $status\r\n")
                append("Content-Type: ${session.mime.ifBlank { "application/octet-stream" }}\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Content-Length: $length\r\n")
                if (partial) append("Content-Range: bytes $start-$end/${session.totalSize}\r\n")
                append("Connection: close\r\n")
                append("Cache-Control: no-store\r\n")
                append("\r\n")
            }
            output.write(headers.toByteArray(Charsets.US_ASCII))
            output.flush()
            if (method == "HEAD") return
            streamBytes(session, start, end, output)
        } catch (e: Throwable) {
            if (e !is IOException) Log.w(TAG, "Stream error: ${e.message}")
        } finally {
            activeSession?.sockets?.remove(socket)
            runCatching { socket.close() }
        }
    }

    private fun readHeaders(input: BufferedInputStream): String? {
        val buffer = StringBuilder()
        var last4 = IntArray(4) { -1 }
        while (buffer.length < 16_384) {
            val b = input.read()
            if (b < 0) return null
            buffer.append(b.toChar())
            last4[0] = last4[1]
            last4[1] = last4[2]
            last4[2] = last4[3]
            last4[3] = b
            if (last4[0] == 13 && last4[1] == 10 && last4[2] == 13 && last4[3] == 10) {
                return buffer.toString()
            }
        }
        return null
    }

    /** Devuelve [start, end] inclusivo, o null si el rango es inválido. */
    private fun parseRange(header: String?, size: Long): Pair<Long, Long>? {
        if (size <= 0) return null
        if (header.isNullOrBlank()) return 0L to (size - 1)
        val value = header.trim()
        if (!value.startsWith("bytes=", ignoreCase = true)) return 0L to (size - 1)
        val spec = value.substringAfter('=').substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startPart = spec.substring(0, dash).trim()
        val endPart = spec.substring(dash + 1).trim()
        if (startPart.isEmpty()) {
            val suffix = endPart.toLongOrNull() ?: return null
            if (suffix <= 0) return null
            val start = (size - suffix).coerceAtLeast(0)
            return start to (size - 1)
        }
        val start = startPart.toLongOrNull() ?: return null
        if (start < 0 || start >= size) return null
        val end = if (endPart.isEmpty()) size - 1 else (endPart.toLongOrNull() ?: return null).coerceAtMost(size - 1)
        if (end < start) return null
        return start to end
    }

    private suspend fun streamBytes(
        session: StreamSession,
        start: Long,
        end: Long,
        output: BufferedOutputStream
    ) {
        var pos = start
        try {
            while (pos <= end) {
                if (session.released.get()) return
                val part = session.parts.firstOrNull { pos >= it.offset && pos < it.offset + it.size }
                    ?: throw IOException("Posición $pos fuera de las partes del archivo")
                val fileId = session.fileIds[part.messageId] ?: resolveFileId(session, part.messageId)
                if (fileId == 0) throw IOException("El mensaje no tiene un archivo descargable")
                val partEndGlobal = minOf(end, part.offset + part.size - 1)
                var localPos = pos - part.offset
                val localEnd = partEndGlobal - part.offset
                while (localPos <= localEnd) {
                    if (session.released.get()) return
                    val availableEnd = ensureAvailable(session, fileId, part.size, localPos)
                    if (availableEnd < localPos) {
                        throw IOException("La descarga parcial no avanzó")
                    }
                    val chunkEnd = minOf(localEnd, availableEnd)
                    val path = currentLocalPath(session, fileId)
                        ?: throw IOException("TDLib no devolvió la ruta local")
                    val length = (chunkEnd - localPos + 1).coerceAtMost(512L * 1024L)
                    val bytes = readLocal(path, localPos, length.toInt())
                    if (bytes.isEmpty()) throw IOException("No se pudieron leer los bytes descargados")
                    output.write(bytes)
                    output.flush()
                    session.servedBytes.addAndGet(bytes.size.toLong())
                    val max = session.maxBytes
                    if (max != null && session.servedBytes.get() > max) {
                        throw IOException("Límite de datos del stream temporal alcanzado")
                    }
                    localPos += bytes.size
                    pos += bytes.size
                    if (pos > end) break
                }
            }
        } catch (e: IOException) {
            // El reproductor cerró la conexión (seek, stop) o hubo un fallo de red.
            Log.d(TAG, "Stream cortado ${session.name.take(40)} en $pos: ${e.message}")
        }
    }

    private suspend fun resolveFileId(session: StreamSession, messageId: Long): Int {
        session.fileIds[messageId]?.let { return it }
        val id = runCatching { fileIdFor(messageId) }.getOrNull() ?: 0
        if (id != 0) session.fileIds[messageId] = id
        return id
    }

    /** Lee el estado actual de TDLib para saber hasta dónde hay bytes listos. */
    private suspend fun queryFile(fileId: Int): JSONObject? =
        client.request("getFile", mapOf("file_id" to fileId), timeoutMs = 20_000)

    private suspend fun currentLocalPath(session: StreamSession, fileId: Int): String? {
        val file = queryFile(fileId) ?: return null
        val local = file.optJSONObject("local") ?: return null
        val path = local.optString("path").takeIf { it.isNotBlank() } ?: return null
        session.localPaths[fileId] = path
        return path
    }

    /**
     * Garantiza que el byte `localOffset` esté disponible en el archivo
     * parcial (o completo) y devuelve el último offset contiguo listo.
     */
    private suspend fun ensureAvailable(
        session: StreamSession,
        fileId: Int,
        partSize: Long,
        localOffset: Long
    ): Long {
        val state = fileStates.computeIfAbsent(fileId) { FileState() }
        val startedAt = System.currentTimeMillis()
        while (true) {
            if (session.released.get()) throw IOException("Stream liberado")
            val file = queryFile(fileId)
            if (file == null) {
                delay(120)
                continue
            }
            val local = file.optJSONObject("local")
            val path = local?.optString("path").orEmpty()
            val pathExists = path.isNotBlank() && File(path).exists()
            if (pathExists) session.localPaths[fileId] = path
            val completed = local?.optBoolean("is_downloading_completed") == true
            if (completed && pathExists) {
                synchronized(state.lock) {
                    state.windowStart = 0L
                    state.windowLimit = partSize
                }
                return partSize - 1
            }
            val downloadOffset = local?.optLong("download_offset") ?: 0L
            val prefix = local?.optLong("downloaded_prefix_size") ?: 0L
            if (pathExists && downloadOffset <= localOffset && localOffset < downloadOffset + prefix) {
                return minOf(partSize - 1, downloadOffset + prefix - 1)
            }
            if (!pathExists && (completed || prefix > 0)) {
                // TDLib cree tener bytes listos pero la ruta local ya no existe
                // (por ejemplo, un archivo subido desde este móvil cuyo
                // temporal se borró al terminar la subida). Se resetea el
                // estado local y se vuelve a pedir la ventana.
                resetStaleLocalFile(session, fileId, partSize, localOffset, state)
                delay(120)
                continue
            }
            val active = local?.optBoolean("is_downloading_active") == true
            val now = System.currentTimeMillis()
            if (now - startedAt > 120_000) {
                throw IOException("La descarga parcial tardó demasiado")
            }
            var issueOffset = -1L
            var issueLimit = 0L
            synchronized(state.lock) {
                val windowEnd = if (state.windowStart >= 0) state.windowStart + state.windowLimit else -1L
                val insideWindow = state.windowStart >= 0 &&
                    localOffset >= state.windowStart && localOffset < windowEnd
                val stalled = !active && now - state.lastIssuedAt > 1_500
                val expired = now - state.lastIssuedAt > 60_000
                val shouldIssue = if (insideWindow) {
                    // Ya estamos pidiendo esta zona: solo reintentar si TDLib se quedó quieto.
                    stalled || expired
                } else if (state.windowStart < 0 || localOffset >= windowEnd) {
                    // Sin ventana previa o la anterior ya se consumió hasta su final.
                    true
                } else {
                    // Retroceso o salto (seek / sondeo de libVLC): esperar a que la
                    // ventana actual tenga un tiempo mínimo para no cancelarla en bucle.
                    stalled || now - state.lastSwitchAt >= MIN_WINDOW_HOLD_MS
                }
                if (shouldIssue) {
                    val limit = minOf(STREAM_CHUNK_BYTES, partSize - localOffset).coerceAtLeast(1L)
                    if (state.windowStart != localOffset || state.windowLimit != limit) {
                        state.lastSwitchAt = now
                        state.windowStart = localOffset
                        state.windowLimit = limit
                    }
                    state.lastIssuedAt = now
                    issueOffset = localOffset
                    issueLimit = limit
                }
            }
            if (issueOffset >= 0 && !session.released.get()) {
                runCatching {
                    client.request(
                        "downloadFile",
                        mapOf(
                            "file_id" to fileId,
                            "priority" to 32,
                            "offset" to issueOffset,
                            "limit" to issueLimit,
                            "synchronous" to false
                        ),
                        timeoutMs = 15_000
                    )
                }
            }
            delay(120)
        }
    }

    private suspend fun resetStaleLocalFile(
        session: StreamSession,
        fileId: Int,
        partSize: Long,
        localOffset: Long,
        state: FileState
    ) {
        if (session.released.get()) throw IOException("Stream liberado")
        runCatching {
            client.request(
                "deleteFile",
                mapOf("file_id" to fileId, "synchronous" to true),
                timeoutMs = 20_000
            )
        }
        if (session.released.get()) throw IOException("Stream liberado")
        val limit = minOf(STREAM_CHUNK_BYTES, partSize - localOffset).coerceAtLeast(1L)
        val now = System.currentTimeMillis()
        synchronized(state.lock) {
            state.windowStart = localOffset
            state.windowLimit = limit
            state.lastIssuedAt = now
            state.lastSwitchAt = now
        }
        runCatching {
            client.request(
                "downloadFile",
                mapOf(
                    "file_id" to fileId,
                    "priority" to 32,
                    "offset" to localOffset,
                    "limit" to limit,
                    "synchronous" to false
                ),
                timeoutMs = 15_000
            )
        }
    }

    private fun readLocal(path: String, offset: Long, length: Int): ByteArray {
        val file = File(path)
        if (!file.exists()) return ByteArray(0)
        return RandomAccessFile(file, "r").use { raf ->
            if (offset >= raf.length()) return ByteArray(0)
            raf.seek(offset)
            val want = minOf(length.toLong(), raf.length() - offset).toInt()
            val buffer = ByteArray(want)
            var read = 0
            while (read < want) {
                val n = raf.read(buffer, read, want - read)
                if (n <= 0) break
                read += n
            }
            if (read == want) buffer else buffer.copyOf(read)
        }
    }

    private fun writeSimple(output: BufferedOutputStream, code: Int, text: String) {
        val body = text.toByteArray(Charsets.UTF_8)
        val reason = when (code) {
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            else -> "Error"
        }
        output.write(
            ("HTTP/1.1 $code $reason\r\nContent-Type: text/plain\r\n" +
                "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
        )
        output.write(body)
        output.flush()
    }

    companion object {
        private const val TAG = "TGPlusDrive"
        /** Tamaño de cada petición parcial a TDLib (buffer de streaming). */
        private const val STREAM_CHUNK_BYTES = 8L * 1024L * 1024L
        /** Tiempo mínimo que una ventana de descarga permanece antes de cambiarla. */
        private const val MIN_WINDOW_HOLD_MS = 2_000L
    }
}
