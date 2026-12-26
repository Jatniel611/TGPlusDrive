package com.tgplusdrive.app.telegram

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
    }

    suspend fun loadIndexText(): Result<String> {
        val me = client.request("getMe")
            ?: return Result.failure(IllegalStateException("Sin sesión de Telegram"))
        val selfId = me.optLong("id")

        val found = client.requestOrError(
            method = "searchChatMessages",
            params = mapOf(
                "chat_id" to selfId,
                "topic_id" to mapOf("@type" to "messageTopicThread", "message_thread_id" to 0),
                "query" to "TGPlusDrive Index",
                "sender_id" to mapOf("@type" to "messageSenderUser", "user_id" to selfId),
                "from_message_id" to 0,
                "offset" to 0,
                "limit" to 20,
                "filter" to mapOf("@type" to "searchMessagesFilterDocument")
            ),
            timeoutMs = 45_000
        ).getOrElse {
            return Result.failure(IllegalStateException("No pude buscar el índice: ${it.message}"))
        }

        val messages = found.optJSONArray("messages")
            ?: return Result.failure(IllegalStateException("Respuesta sin mensajes"))

        var fileId = 0
        var path: String? = null
        for (i in 0 until messages.length()) {
            val content = messages.getJSONObject(i).optJSONObject("content") ?: continue
            if (content.optString("@type") != "messageDocument") continue
            val document = content.optJSONObject("document") ?: continue
            val name = document.optString("file_name")
            // El PC lo sube como `tgplusdrive-index.json` (ver INDEX_JSON en telegram.ts).
            if (!name.equals("tgplusdrive-index.json", ignoreCase = true)) continue
            val file = document.optJSONObject("document") ?: continue
            fileId = file.optInt("id")
            val local = file.optJSONObject("local")
            path = local?.optString("path")?.takeIf { it.isNotBlank() }
            val done = local?.optBoolean("is_downloading_completed") ?: false
            if (!done) path = null
            break
        }

        if (fileId == 0) return Result.failure(IllegalStateException("No encontré el índice en Mensajes guardados"))
        if (path == null) {
            path = download(fileId)
                ?: return Result.failure(IllegalStateException("No pude descargar el índice"))
        }
        return runCatching { File(path).readText() }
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
        result?.optJSONObject("local")?.optString("path")
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }

        val file = client.request("getFile", mapOf("file_id" to fileId), timeoutMs = 20_000)
        return file?.optJSONObject("local")?.optString("path")?.takeIf { it.isNotBlank() }
    }

    private fun parse(text: String): List<DriveNode> {
        val root = JSONObject(text)
        val array = root.optJSONArray("nodes")
            ?: return emptyList()
        val out = ArrayList<DriveNode>(array.length())
        for (i in 0 until array.length()) {
            val node = array.optJSONObject(i) ?: continue
            val kind = if (node.optString("kind") == "folder") NodeKind.Folder else NodeKind.File
            val parts = node.optJSONObject("storage")?.optJSONArray("parts")?.length() ?: 0
            val parent = node.optString("parentId").takeIf { it.isNotBlank() && it != "null" }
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
                    updatedAt = node.optLong("updatedAt").takeIf { it > 0 }
                        ?: node.optLong("createdAt")
                )
            )
        }
        return out
    }
}
