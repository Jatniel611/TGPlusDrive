package com.tgplusdrive.app.telegram

import android.util.Log
import com.tgplusdrive.app.data.BackupState
import com.tgplusdrive.app.data.DriveNode
import com.tgplusdrive.app.data.NodeKind
import org.json.JSONObject
import java.io.File

/**
 * Lee el índice de la VFS desde los Mensajes guardados.
 *
 * El PC sube un archivo `TGPlusDrive Index v1` (con un aviso dentro de no
 * borrarlo). Aquí se busca ese documento, se descarga y se convierte en la
 * misma lista de nodos que usa la interfaz. Todavía **no** se escribe nada:
 * la sincronización de subida llega en la siguiente fase.
 */
class TdIndexReader(private val client: TdClient) {

    suspend fun load(): Result<List<DriveNode>> {
        val json = loadIndexText().getOrElse { return Result.failure(it) }
        return runCatching { parse(json) }
            .onFailure { Log.w(TAG, "No se pudo interpretar el índice", it) }
    }

    suspend fun loadIndexText(): Result<String> {
        val me = client.request("getMe")
            ?: return Result.failure(IllegalStateException("Sin sesión de Telegram"))
        val selfId = me.optLong("id")

        // Trampa: en una sesión recién iniciada TDLib todavía no tiene cargado
        // el diálogo de Mensajes guardados en memoria/DB y searchChatMessages
        // (y getChatHistory) responden "Chat not found" para el id propio.
        // createPrivateChat(force = true) con tu propio id lo crea como Saved
        // Messages y deja el chat listo para buscar/historial.
        val prepared = client.requestOrError(
            method = "createPrivateChat",
            params = mapOf("user_id" to selfId, "force" to true),
            timeoutMs = 30_000
        )
        val selfChatId = prepared.getOrNull()?.optLong("id")?.takeIf { it != 0L } ?: selfId
        if (prepared.isFailure) {
            Log.w(TAG, "No pude preparar el chat de Mensajes guardados: ${prepared.exceptionOrNull()?.message}")
        }

        // 1) Búsqueda normal (como hace el PC con getMessages('me', {search})).
        //
        // Trampa: en los Mensajes guardados NO se puede pasar un `topic_id` de
        // tipo `messageTopicThread`; TDLib responde 400 "Chat doesn't have
        // threads". Sin `topic_id` (vacío) busca en todo el chat.
        val searchError = StringBuilder()
        val found = client.requestOrError(
            method = "searchChatMessages",
            params = mapOf(
                "chat_id" to selfChatId,
                "query" to "TGPlusDrive Index",
                "from_message_id" to 0,
                "offset" to 0,
                "limit" to 50,
                "filter" to mapOf("@type" to "searchMessagesFilterDocument")
            ),
            timeoutMs = 45_000
        )
        if (found.isSuccess) {
            findIndexMessage(found.getOrNull()?.optJSONArray("messages"))?.let { message ->
                Log.i(TAG, "Índice encontrado por búsqueda (mensaje ${message.optLong("id")})")
                return readFromMessage(message)
            }
        } else {
            val error = found.exceptionOrNull()?.message.orEmpty()
            searchError.append(error)
            Log.w(TAG, "La búsqueda del índice falló: $error")
        }

        // 2) Respaldo: recorrer el historial de Mensajes guardados por si el
        // servidor no indexa la búsqueda por texto del caption. Se limita para
        // no recorrer miles de mensajes en cada sincronización.
        findIndexInHistory(selfChatId)?.let { message ->
            Log.i(TAG, "Índice encontrado en el historial (mensaje ${message.optLong("id")})")
            return readFromMessage(message)
        }

        val detail = searchError.toString().takeIf { it.isNotBlank() }
        return Result.failure(
            IllegalStateException(
                if (detail != null) {
                    "No encontré el índice en Mensajes guardados ($detail)"
                } else {
                    "No encontré tgplusdrive-index.json en Mensajes guardados. " +
                        "Sincroniza el índice desde el PC y vuelve a intentarlo."
                }
            )
        )
    }

    private fun findIndexMessage(messages: org.json.JSONArray?): JSONObject? {
        if (messages == null) return null
        var best: JSONObject? = null
        var bestId = -1L
        for (i in 0 until messages.length()) {
            val message = messages.optJSONObject(i) ?: continue
            if (!isIndexMessage(message)) continue
            val id = message.optLong("id")
            if (id > bestId) {
                best = message
                bestId = id
            }
        }
        return best
    }

    private suspend fun findIndexInHistory(selfId: Long): JSONObject? {
        var fromMessageId = 0L
        for (page in 0 until MAX_HISTORY_PAGES) {
            val result = client.requestOrError(
                method = "getChatHistory",
                params = mapOf(
                    "chat_id" to selfId,
                    "from_message_id" to fromMessageId,
                    "offset" to 0,
                    "limit" to 100,
                    "only_local" to false
                ),
                timeoutMs = 45_000
            ).getOrNull() ?: return null
            val messages = result.optJSONArray("messages") ?: return null
            if (messages.length() == 0) return null
            var nextFrom = 0L
            for (i in 0 until messages.length()) {
                val message = messages.optJSONObject(i) ?: continue
                if (isIndexMessage(message)) return message
                val id = message.optLong("id")
                if (id > 0 && (nextFrom == 0L || id < nextFrom)) nextFrom = id
            }
            if (nextFrom == 0L || nextFrom == fromMessageId) return null
            fromMessageId = nextFrom
        }
        return null
    }

    /** El documento del índice: por nombre o por el caption `TGPlusDrive Index…`. */
    private fun isIndexMessage(message: JSONObject): Boolean {
        val content = message.optJSONObject("content") ?: return false
        if (content.optString("@type") != "messageDocument") return false
        val document = content.optJSONObject("document") ?: return false
        val name = document.optString("file_name")
        if (name.equals(INDEX_FILE_NAME, ignoreCase = true)) return true
        val caption = content.optJSONObject("caption")?.optString("text").orEmpty()
        return caption.trimStart().startsWith(INDEX_TOKEN)
    }

    private suspend fun readFromMessage(message: JSONObject): Result<String> {
        val content = message.optJSONObject("content")
            ?: return Result.failure(IllegalStateException("El mensaje del índice no tiene contenido"))
        val document = content.optJSONObject("document")
            ?: return Result.failure(IllegalStateException("El mensaje del índice no es un documento"))
        val file = document.optJSONObject("document")
            ?: return Result.failure(IllegalStateException("El documento del índice no tiene archivo"))
        val fileId = file.optInt("id")
        if (fileId == 0) return Result.failure(IllegalStateException("Archivo del índice sin identificador"))

        val local = file.optJSONObject("local")
        val done = local?.optBoolean("is_downloading_completed") ?: false
        var path = local?.optString("path")?.takeIf { done && it.isNotBlank() }
        if (path == null) {
            path = download(fileId)
                ?: return Result.failure(IllegalStateException("No pude descargar el índice"))
        }
        return runCatching { File(path).readText(Charsets.UTF_8) }
            .onFailure { Log.w(TAG, "No se pudo leer el índice descargado", it) }
    }

    private suspend fun download(fileId: Int): String? {
        val result = client.request(
            method = "downloadFile",
            params = mapOf(
                "file_id" to fileId,
                "priority" to 32,
                "offset" to 0,
                "limit" to 0,
                "synchronous" to true
            ),
            timeoutMs = 120_000
        )
        val direct = result?.optJSONObject("local")
        if (direct?.optBoolean("is_downloading_completed") == true) {
            direct.optString("path").takeIf { it.isNotBlank() }?.let { return it }
        }

        // Si la respuesta todavía no está completa, se consulta getFile hasta
        // que TDLib termine (descargas grandes o con progreso asíncrono).
        repeat(60) { attempt ->
            val file = client.request("getFile", mapOf("file_id" to fileId), timeoutMs = 20_000)
            val local = file?.optJSONObject("local")
            if (local?.optBoolean("is_downloading_completed") == true) {
                local.optString("path").takeIf { it.isNotBlank() }?.let { return it }
            }
            if (local?.optBoolean("is_downloading_active") == false && attempt > 3) return null
            kotlinx.coroutines.delay(500)
        }
        return null
    }

    private fun parse(text: String): List<DriveNode> {
        val root = JSONObject(text)
        val array = root.optJSONArray("nodes")
            ?: return emptyList()
        val out = ArrayList<DriveNode>(array.length())
        for (i in 0 until array.length()) {
            val node = array.optJSONObject(i) ?: continue
            val kind = if (node.optString("kind") == "folder") NodeKind.Folder else NodeKind.File
            val storage = node.optJSONObject("storage")
            val parts = storage?.optJSONArray("parts")?.length() ?: 0
            val rawParent = node.optString("parentId")
            val parent = if (node.isNull("parentId") || rawParent.isBlank() || rawParent == "null") {
                null
            } else {
                rawParent
            }
            val rawCaption = node.optString("caption")
            val caption = if (node.isNull("caption") || rawCaption.isBlank() || rawCaption == "null") {
                null
            } else {
                rawCaption
            }
            out.add(
                DriveNode(
                    id = node.optString("id"),
                    name = node.optString("name"),
                    kind = kind,
                    parentId = parent,
                    size = node.optLong("size"),
                    parts = parts,
                    starred = node.optBoolean("starred"),
                    trashed = node.optBoolean("trashed"),
                    backup = if (node.optBoolean("backup")) BackupState.Synced else null,
                    createdAt = node.optLong("createdAt"),
                    updatedAt = node.optLong("updatedAt").takeIf { it > 0 }
                        ?: node.optLong("createdAt"),
                    caption = caption
                )
            )
        }
        return out
    }

    private companion object {
        const val TAG = "TGPlusDrive"
        const val INDEX_FILE_NAME = "tgplusdrive-index.json"
        const val INDEX_TOKEN = "TGPlusDrive Index"
        // 100 páginas × ~100 mensajes: suficiente para una unidad con miles de
        // archivos si la búsqueda por caption del servidor no devuelve nada.
        const val MAX_HISTORY_PAGES = 100
    }
}
