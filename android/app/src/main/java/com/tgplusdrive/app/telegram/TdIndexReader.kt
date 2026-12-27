package com.tgplusdrive.app.telegram

import android.util.Log
import com.tgplusdrive.app.data.DriveDb
import com.tgplusdrive.app.data.normalizeStoredMessageId
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Índice remoto ya interpretado, junto al id del mensaje que lo contiene. */
data class RemoteIndex(val db: DriveDb, val messageId: Long)

/** El índice vigente y los ids de todos los mensajes de índice encontrados. */
data class RemoteIndexBundle(val index: RemoteIndex, val messageIds: List<Long>)

/**
 * Lee el índice de la VFS desde Mensajes guardados.
 *
 * El PC sube un archivo `tgplusdrive-index.json` cuyo caption empieza por
 * `TGPlusDrive Index`. Aquí se busca el más reciente, se descarga y se
 * convierte en el mismo `DriveDb` que usa el PC (nodos con storage, settings,
 * backup y revision).
 */
class TdIndexReader(private val client: TdClient) {

    @Volatile
    private var cachedSelfId: Long = 0L
    @Volatile
    private var cachedChatId: Long = 0L

    /** Se llama al cerrar sesión para no reutilizar el chat de otra cuenta. */
    fun resetCache() {
        cachedSelfId = 0L
        cachedChatId = 0L
    }

    /** Id del chat de Mensajes guardados, preparado para buscar e historial. */
    suspend fun savedMessagesChatId(): Long {
        // La cuenta ya la conoce TdClient al quedar lista; no hace falta pedir
        // getMe en cada miniatura, búsqueda o lectura del índice.
        if (cachedChatId != 0L && cachedSelfId != 0L) return cachedChatId
        val readyId = (client.auth.value as? AuthState.Ready)?.me?.id?.takeIf { it != 0L }
        val selfId = readyId ?: client.requestOrError("getMe")
            .getOrElse { throw IllegalStateException("Sin sesión de Telegram") }
            .optLong("id")
        if (selfId == 0L) throw IllegalStateException("Sin sesión de Telegram")
        if (selfId == cachedSelfId && cachedChatId != 0L) return cachedChatId
        // Trampa: en una sesión recién iniciada TDLib todavía no tiene cargado
        // el diálogo de Mensajes guardados y searchChatMessages/getChatHistory
        // responden "Chat not found". createPrivateChat(force=true) con tu
        // propio id lo crea como Saved Messages.
        val prepared = client.requestOrError(
            method = "createPrivateChat",
            params = mapOf("user_id" to selfId, "force" to true),
            timeoutMs = 30_000
        )
        val chatId = prepared.getOrNull()?.optLong("id")?.takeIf { it != 0L } ?: selfId
        if (prepared.isFailure) {
            Log.w(TAG, "No pude preparar el chat de Mensajes guardados: ${prepared.exceptionOrNull()?.message}")
        }
        cachedSelfId = selfId
        cachedChatId = chatId
        return chatId
    }

    suspend fun loadIndex(): Result<RemoteIndex> =
        loadIndexBundle().map { it.index }

    /**
     * Trae el índice vigente (el mensaje de índice más reciente que se pueda
     * interpretar) y la lista de ids de todos los índices encontrados, para
     * poder borrar duplicados antiguos después de sincronizar.
     */
    suspend fun loadIndexBundle(): Result<RemoteIndexBundle> =
        loadIndexBundle(listIndexMessages())

    /** Igual que [loadIndexBundle] pero reutiliza una lista ya consultada. */
    suspend fun loadIndexBundle(messages: List<JSONObject>): Result<RemoteIndexBundle> {
        if (messages.isEmpty()) {
            return Result.failure(IllegalStateException("No encontré el índice en Mensajes guardados"))
        }
        val ids = messages.map { serverIdOf(it) }.filter { it > 0 }
        var lastError: Throwable? = null
        for (message in messages) {
            val result = readMessageIndex(message)
            if (result.isSuccess) {
                return Result.success(RemoteIndexBundle(result.getOrThrow(), ids))
            }
            lastError = result.exceptionOrNull()
        }
        return Result.failure(lastError ?: IllegalStateException("No se pudo leer el índice"))
    }

    /** Todos los mensajes que contienen un índice, del más reciente al más antiguo. */
    suspend fun listIndexMessages(): List<JSONObject> {
        val chatId = savedMessagesChatId()
        // 1) Búsqueda normal (como getMessages('me', {search}) en el PC).
        // Trampa: en Mensajes guardados NO se pasa topic_id (TDLib responde
        // 400 "Chat doesn't have threads"). Sin topic_id busca en todo el chat.
        val found = client.requestOrError(
            method = "searchChatMessages",
            params = mapOf(
                "chat_id" to chatId,
                "query" to INDEX_TOKEN,
                "from_message_id" to 0,
                "offset" to 0,
                "limit" to 100,
                "filter" to mapOf("@type" to "searchMessagesFilterDocument")
            ),
            timeoutMs = 45_000
        )
        if (found.isSuccess) {
            val messages = found.getOrNull()?.optJSONArray("messages")
            val list = ArrayList<JSONObject>()
            if (messages != null) {
                for (i in 0 until messages.length()) {
                    val message = messages.optJSONObject(i) ?: continue
                    if (isIndexMessage(message)) list.add(message)
                }
            }
            if (list.isNotEmpty()) return list.sortedByDescending { it.optLong("id") }
        } else {
            Log.w(TAG, "La búsqueda del índice falló: ${found.exceptionOrNull()?.message}")
        }
        // 2) Respaldo: recorrer el historial de Mensajes guardados.
        return listIndexInHistory(chatId)
    }

    private suspend fun listIndexInHistory(chatId: Long): List<JSONObject> {
        var fromMessageId = 0L
        for (page in 0 until MAX_HISTORY_PAGES) {
            val result = client.requestOrError(
                method = "getChatHistory",
                params = mapOf(
                    "chat_id" to chatId,
                    "from_message_id" to fromMessageId,
                    "offset" to 0,
                    "limit" to 100,
                    "only_local" to false
                ),
                timeoutMs = 45_000
            ).getOrNull() ?: return emptyList()
            val messages = result.optJSONArray("messages") ?: return emptyList()
            if (messages.length() == 0) return emptyList()
            val list = ArrayList<JSONObject>()
            var nextFrom = 0L
            for (i in 0 until messages.length()) {
                val message = messages.optJSONObject(i) ?: continue
                if (isIndexMessage(message)) list.add(message)
                val id = message.optLong("id")
                if (id > 0 && (nextFrom == 0L || id < nextFrom)) nextFrom = id
            }
            if (list.isNotEmpty()) return list.sortedByDescending { it.optLong("id") }
            if (nextFrom == 0L || nextFrom == fromMessageId) return emptyList()
            fromMessageId = nextFrom
        }
        return emptyList()
    }

    fun serverIdOf(message: JSONObject): Long =
        normalizeStoredMessageId(message.optLong("id"))

    /** Lee un mensaje de Mensajes guardados por su id de servidor. */
    suspend fun getSavedMessage(messageId: Long): JSONObject? {
        val chatId = savedMessagesChatId()
        return client.request(
            method = "getMessage",
            params = mapOf("chat_id" to chatId, "message_id" to (messageId shl 20)),
            timeoutMs = 30_000
        )
    }

    /** El documento del índice: por nombre o por el caption `TGPlusDrive Index…`. */
    fun isIndexMessage(message: JSONObject): Boolean {
        val content = message.optJSONObject("content") ?: return false
        if (content.optString("@type") == "messageDocument") {
            val document = content.optJSONObject("document") ?: return false
            val name = document.optString("file_name")
            if (name.equals(INDEX_FILE_NAME, ignoreCase = true)) return true
            val caption = content.optJSONObject("caption")?.optString("text").orEmpty()
            if (caption.trimStart().startsWith(INDEX_TOKEN)) return true
        }
        return false
    }

    suspend fun readMessageIndex(message: JSONObject): Result<RemoteIndex> = readIndex(message)

    private suspend fun readIndex(message: JSONObject): Result<RemoteIndex> {
        val messageId = message.optLong("id")
        val json = readMessageText(message).getOrElse { return Result.failure(it) }
        return runCatching {
            val db = DriveDb.parse(json)
            // El índice del PC usa el id de servidor; TDLib devuelve id << 20.
            val serverId = normalizeStoredMessageId(messageId)
            db.indexMessageId = serverId.takeIf { it > 0 }
            db.dirty = false
            RemoteIndex(db, serverId)
        }.onFailure { Log.w(TAG, "No se pudo interpretar el índice", it) }
    }

    private suspend fun readMessageText(message: JSONObject): Result<String> {
        val content = message.optJSONObject("content")
            ?: return Result.failure(IllegalStateException("El mensaje del índice no tiene contenido"))
        val document = content.optJSONObject("document")
            ?: return Result.failure(IllegalStateException("El mensaje del índice no es un documento"))
        val file = document.optJSONObject("document")
            ?: return Result.failure(IllegalStateException("El documento del índice no tiene archivo"))
        val fileId = file.optInt("id")
        if (fileId == 0) return Result.failure(IllegalStateException("Archivo del índice sin identificador"))
        val path = ensureFileDownloaded(file)?.takeIf { it.isNotBlank() }
            ?: return Result.failure(IllegalStateException("No pude descargar el índice"))
        return runCatching { File(path).readText(Charsets.UTF_8) }
            .onFailure { Log.w(TAG, "No se pudo leer el índice descargado", it) }
    }

    /** Descarga un archivo de TDLib (índice) y devuelve su ruta local. */
    suspend fun ensureFileDownloaded(file: JSONObject): String? {
        val fileId = file.optInt("id")
        if (fileId == 0) return null
        val local = file.optJSONObject("local")
        if (local?.optBoolean("is_downloading_completed") == true) {
            val path = local.optString("path")
            if (path.isNotBlank() && File(path).exists()) return path
            // TDLib cree que está descargado pero el archivo ya no está (caché
            // borrada, etc.): resetear el estado local y volver a descargarlo.
            deleteCachedFile(fileId)
        }
        // Síncrono: el índice pesa poco y evita el sondeo de 300 ms por vuelta.
        val downloaded = client.request(
            method = "downloadFile",
            params = mapOf(
                "file_id" to fileId,
                "priority" to 32,
                "offset" to 0,
                "limit" to 0,
                "synchronous" to true
            ),
            timeoutMs = 45_000
        )
        downloaded?.let { result ->
            val resultLocal = result.optJSONObject("local")
            if (resultLocal?.optBoolean("is_downloading_completed") == true) {
                val path = resultLocal.optString("path")
                if (path.isNotBlank() && File(path).exists()) return path
                deleteCachedFile(fileId)
            }
        }
        // Respaldo: si el síncrono caducó o TDLib seguía descargando, esperar.
        client.request(
            method = "downloadFile",
            params = mapOf(
                "file_id" to fileId,
                "priority" to 32,
                "offset" to 0,
                "limit" to 0,
                "synchronous" to false
            ),
            timeoutMs = 30_000
        )
        repeat(120) {
            val current = client.request("getFile", mapOf("file_id" to fileId), timeoutMs = 20_000)
                ?: return null
            val currentLocal = current.optJSONObject("local")
            if (currentLocal?.optBoolean("is_downloading_completed") == true) {
                val path = currentLocal.optString("path")
                if (path.isNotBlank() && File(path).exists()) return path
                if (it > 3) deleteCachedFile(fileId)
            }
            if (currentLocal?.optBoolean("is_downloading_active") == false && it > 6) return null
            delay(250)
        }
        return null
    }

    private suspend fun deleteCachedFile(fileId: Int) {
        runCatching {
            client.request(
                method = "deleteFile",
                params = mapOf("file_id" to fileId),
                timeoutMs = 20_000
            )
        }
    }

    companion object {
        const val TAG = "TGPlusDrive"
        const val INDEX_FILE_NAME = "tgplusdrive-index.json"
        const val INDEX_TOKEN = "TGPlusDrive Index"
        const val INDEX_CAPTION = "TGPlusDrive Index v1 — NO BORRAR / DO NOT DELETE"
        private const val MAX_HISTORY_PAGES = 100
    }
}
