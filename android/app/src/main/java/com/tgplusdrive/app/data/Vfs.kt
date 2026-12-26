package com.tgplusdrive.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * TDLib usa `id = server_id << 20` para los mensajes (ver MessageId.h), pero
 * el índice compartido con el PC guarda el id de servidor. Si llega un id de
 * TDLib (mayor que 2^31-1) se normaliza al id de servidor.
 */
fun normalizeStoredMessageId(id: Long): Long =
    if (id > 2_147_483_647L) id ushr 20 else id

/** Una parte de un archivo dividido en Mensajes guardados (mismo contrato que el PC). */
data class StoragePart(
    val messageId: Long,
    val fileId: String? = null,
    val size: Long = 0L,
    val offset: Long = 0L
)

/** Referencia al contenido real de un archivo en Telegram. */
data class StorageRef(
    val provider: String = "telegram",
    val messageId: Long? = null,
    val fileId: String? = null,
    val localName: String? = null,
    val parts: List<StoragePart> = emptyList(),
    val partsComplete: Boolean? = null,
    val toolMessageId: Long? = null,
    val sha256: String? = null
) {
    companion object {
        fun fromJson(obj: JSONObject): StorageRef {
            val parts = ArrayList<StoragePart>()
            obj.optJSONArray("parts")?.let { array ->
                for (i in 0 until array.length()) {
                    val part = array.optJSONObject(i) ?: continue
                    val messageId = normalizeStoredMessageId(part.optLong("messageId"))
                    if (messageId == 0L) continue
                    parts.add(
                        StoragePart(
                            messageId = messageId,
                            fileId = part.optString("fileId").takeIf { it.isNotBlank() && it != "null" },
                            size = part.optLong("size"),
                            offset = part.optLong("offset")
                        )
                    )
                }
            }
            return StorageRef(
                provider = obj.optString("provider").ifBlank { "telegram" },
                messageId = normalizeStoredMessageId(obj.optLong("messageId")).takeIf { it > 0 },
                fileId = obj.optString("fileId").takeIf { it.isNotBlank() && it != "null" },
                localName = obj.optString("localName").takeIf { it.isNotBlank() && it != "null" },
                parts = parts,
                partsComplete = if (obj.has("partsComplete")) obj.optBoolean("partsComplete") else null,
                toolMessageId = normalizeStoredMessageId(obj.optLong("toolMessageId")).takeIf { it > 0 },
                sha256 = obj.optString("sha256").takeIf { it.isNotBlank() && it != "null" }
            )
        }
    }
}

/** Nodo completo de la VFS, con los mismos campos que `VfsNode` del PC. */
data class VfsNode(
    val id: String,
    val parentId: String?,
    val kind: NodeKind,
    val name: String,
    val size: Long,
    val mime: String,
    val createdAt: Long,
    val updatedAt: Long,
    val starred: Boolean = false,
    val trashed: Boolean = false,
    val backup: Boolean = false,
    val backupToken: String? = null,
    val caption: String? = null,
    val storage: StorageRef? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("parentId", parentId ?: JSONObject.NULL)
        put("kind", if (kind == NodeKind.Folder) "folder" else "file")
        put("name", name)
        put("size", size)
        put("mime", mime)
        put("createdAt", createdAt)
        put("updatedAt", updatedAt)
        put("starred", starred)
        put("trashed", trashed)
        if (backup) put("backup", true)
        if (!backupToken.isNullOrBlank()) put("backupToken", backupToken)
        if (!caption.isNullOrBlank()) put("caption", caption)
        storage?.let { put("storage", it.toJson()) }
    }

    companion object {
        fun fromJson(node: JSONObject): VfsNode {
            val kind = if (node.optString("kind") == "folder") NodeKind.Folder else NodeKind.File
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
            val rawToken = node.optString("backupToken")
            val token = if (node.isNull("backupToken") || rawToken.isBlank() || rawToken == "null") {
                null
            } else {
                rawToken
            }
            return VfsNode(
                id = node.optString("id"),
                parentId = parent,
                kind = kind,
                name = node.optString("name"),
                size = node.optLong("size"),
                mime = node.optString("mime").ifBlank {
                    if (kind == NodeKind.Folder) "folder" else "application/octet-stream"
                },
                createdAt = node.optLong("createdAt"),
                updatedAt = node.optLong("updatedAt").takeIf { it > 0 } ?: node.optLong("createdAt"),
                starred = node.optBoolean("starred"),
                trashed = node.optBoolean("trashed"),
                backup = node.optBoolean("backup"),
                backupToken = token,
                caption = caption,
                storage = node.optJSONObject("storage")?.let { StorageRef.fromJson(it) }
            )
        }
    }
}

fun StorageRef.toJson(): JSONObject = JSONObject().apply {
    put("provider", provider)
    messageId?.let { put("messageId", it) }
    if (!fileId.isNullOrBlank()) put("fileId", fileId)
    if (!localName.isNullOrBlank()) put("localName", localName)
    if (parts.isNotEmpty()) {
        put("parts", JSONArray().apply {
            for (part in parts) {
                put(JSONObject().apply {
                    put("messageId", part.messageId)
                    if (!part.fileId.isNullOrBlank()) put("fileId", part.fileId)
                    put("size", part.size)
                    put("offset", part.offset)
                })
            }
        })
    }
    partsComplete?.let { put("partsComplete", it) }
    toolMessageId?.let { put("toolMessageId", it) }
    if (!sha256.isNullOrBlank()) put("sha256", sha256)
}

/**
 * Base local de la unidad: los mismos campos que `VfsDb` del PC.
 *
 * `indexMessageId` y `dirty` son locales (no viajan dentro del índice de
 * Telegram) y sirven para borrar el índice anterior al subir el nuevo y para
 * saber si hay cambios pendientes de sincronizar.
 */
class DriveDb {
    var version: Int = 1
    var revision: Long = 0
    var nodes: MutableList<VfsNode> = mutableListOf()
    var settings: JSONObject = JSONObject().put("theme", "light").put("view", "grid")
    var backup: JSONObject? = null
    var indexMessageId: Long? = null
    var dirty: Boolean = false

    fun node(id: String): VfsNode? = nodes.firstOrNull { it.id == id }

    fun children(parentId: String?): List<VfsNode> =
        nodes.filter { it.parentId == parentId && !it.trashed }

    fun descendants(id: String): List<VfsNode> {
        val out = ArrayList<VfsNode>()
        fun walk(parentId: String) {
            for (child in nodes.filter { it.parentId == parentId }) {
                out.add(child)
                if (child.kind == NodeKind.Folder) walk(child.id)
            }
        }
        walk(id)
        return out
    }

    fun ancestors(id: String): List<VfsNode> {
        val out = ArrayList<VfsNode>()
        var current = node(id)
        val guard = HashSet<String>()
        while (current?.parentId != null && guard.add(current.id)) {
            current = node(current.parentId)
            if (current == null) break
            out.add(0, current)
        }
        return out
    }

    fun uniqueName(parentId: String?, rawName: String, excludeId: String? = null): String {
        val base = sanitizeName(rawName)
        val siblings = nodes.filter {
            it.parentId == parentId && it.id != excludeId && !it.trashed
        }
        val taken = siblings.map { it.name.lowercase() }.toMutableSet()
        if (!taken.contains(base.lowercase())) return base
        val dot = base.lastIndexOf('.')
        val stem = if (dot > 0) base.substring(0, dot) else base
        val ext = if (dot > 0) base.substring(dot) else ""
        var i = 1
        while (taken.contains("$stem ($i)$ext".lowercase())) i++
        return "$stem ($i)$ext"
    }

    private fun touch(now: Long = System.currentTimeMillis()) {
        revision += 1
        dirty = true
        // `now` se deja como parámetro para que las operaciones usen la misma
        // marca de tiempo en todos los nodos que tocan a la vez.
    }

    fun createFolder(parentId: String?, name: String, now: Long = System.currentTimeMillis()): VfsNode {
        if (parentId != null) {
            val parent = node(parentId)
            require(parent != null && parent.kind == NodeKind.Folder) { "Carpeta destino no válida" }
        }
        val folder = VfsNode(
            id = UUID.randomUUID().toString(),
            parentId = parentId,
            kind = NodeKind.Folder,
            name = uniqueName(parentId, name),
            size = 0,
            mime = "folder",
            createdAt = now,
            updatedAt = now
        )
        nodes.add(folder)
        touch(now)
        return folder
    }

    fun addFile(
        parentId: String?,
        input: VfsNode,
        now: Long = System.currentTimeMillis()
    ): VfsNode {
        if (parentId != null) {
            val parent = node(parentId)
            require(parent != null && parent.kind == NodeKind.Folder) { "Carpeta destino no válida" }
        }
        val existing = node(input.id)
        if (existing != null) {
            val updated = existing.copy(
                parentId = parentId,
                name = input.name,
                size = input.size,
                mime = input.mime,
                updatedAt = now,
                storage = input.storage
            )
            nodes[nodes.indexOf(existing)] = updated
            touch(now)
            return updated
        }
        val created = input.copy(
            parentId = parentId,
            name = uniqueName(parentId, input.name, input.id),
            createdAt = if (input.createdAt > 0) input.createdAt else now,
            updatedAt = now
        )
        nodes.add(created)
        touch(now)
        return created
    }

    fun rename(id: String, name: String, now: Long = System.currentTimeMillis()): VfsNode {
        val node = node(id) ?: throw IllegalStateException("Elemento no encontrado")
        val updated = node.copy(
            name = uniqueName(node.parentId, name, id),
            updatedAt = now
        )
        nodes[nodes.indexOf(node)] = updated
        touch(now)
        return updated
    }

    fun setStarred(ids: Set<String>, starred: Boolean, now: Long = System.currentTimeMillis()) {
        var changed = false
        for (i in nodes.indices) {
            if (nodes[i].id in ids) {
                nodes[i] = nodes[i].copy(starred = starred, updatedAt = now)
                changed = true
            }
        }
        if (changed) touch(now)
    }

    fun moveTo(ids: Set<String>, targetId: String?, now: Long = System.currentTimeMillis()): Int {
        if (targetId != null) {
            val target = node(targetId)
            require(target != null && target.kind == NodeKind.Folder) { "Solo puedes mover a una carpeta" }
        }
        var moved = 0
        for (id in ids) {
            val node = node(id) ?: continue
            if (node.trashed) continue
            if (id == targetId) continue
            if (node.parentId == targetId) continue
            if (targetId != null && descendants(id).any { it.id == targetId }) {
                throw IllegalStateException("No puedes mover una carpeta dentro de sí misma")
            }
            val updated = node.copy(
                parentId = targetId,
                name = uniqueName(targetId, node.name, id),
                updatedAt = now
            )
            nodes[nodes.indexOf(node)] = updated
            moved++
        }
        if (moved > 0) touch(now)
        return moved
    }

    fun trash(ids: Set<String>, now: Long = System.currentTimeMillis()) {
        var changed = false
        for (id in ids) {
            val node = node(id) ?: continue
            val affected = listOf(node) + descendants(id)
            for (item in affected) {
                if (!item.trashed) {
                    nodes[nodes.indexOf(item)] = item.copy(trashed = true, updatedAt = now)
                    changed = true
                }
            }
        }
        if (changed) touch(now)
    }

    fun restore(ids: Set<String>, now: Long = System.currentTimeMillis()) {
        var changed = false
        for (id in ids) {
            val node = node(id) ?: continue
            val parentMissing = node.parentId != null && node(node.parentId) == null
            val affected = listOf(node) + descendants(id)
            for (item in affected) {
                val parentId = if (item.id == node.id && parentMissing) null else item.parentId
                if (item.trashed || parentId != item.parentId) {
                    nodes[nodes.indexOf(item)] =
                        item.copy(trashed = false, parentId = parentId, updatedAt = now)
                    changed = true
                }
            }
        }
        if (changed) touch(now)
    }

    fun deleteForever(ids: Set<String>, now: Long = System.currentTimeMillis()): List<VfsNode> {
        val removeSet = HashSet<String>()
        for (id in ids) {
            val node = node(id) ?: continue
            removeSet.add(id)
            descendants(id).forEach { removeSet.add(it.id) }
        }
        if (removeSet.isEmpty()) return emptyList()
        val removed = nodes.filter { it.id in removeSet }
        nodes.removeAll { it.id in removeSet }
        touch(now)
        return removed
    }

    // ------------------------------------------------------------------ respaldo

    val backupEnabled: Boolean get() = backup?.optBoolean("enabled") == true

    val backupRootId: String?
        get() {
            val fromMeta = backup?.optString("rootFolderId").orEmpty()
            val fromMetaNode = fromMeta.takeIf { it.isNotBlank() }?.let { node(it) }
            if (fromMetaNode != null && fromMetaNode.kind == NodeKind.Folder && !fromMetaNode.trashed) {
                return fromMetaNode.id
            }
            return nodes.firstOrNull { it.kind == NodeKind.Folder && it.backup && !it.trashed }?.id
        }

    fun isBackupRoot(id: String): Boolean {
        val node = node(id) ?: return false
        if (node.kind != NodeKind.Folder) return false
        return node.backup || backupRootId == id
    }

    fun backupAncestorOf(id: String): VfsNode? {
        val guard = HashSet<String>()
        var current = node(id)
        while (current != null && guard.add(current.id)) {
            if (current.kind == NodeKind.Folder && current.backup) return current
            current = current.parentId?.let { node(it) }
        }
        return null
    }

    fun relPathOf(node: VfsNode): String? {
        val rootId = backupRootId ?: return null
        val parts = ArrayList<String>()
        val guard = HashSet<String>()
        var current: VfsNode? = node
        while (current != null && guard.add(current.id)) {
            if (current.id == rootId) return if (parts.isEmpty()) null else parts.reversed().joinToString("/")
            parts.add(current.name)
            current = current.parentId?.let { node(it) }
        }
        return null
    }

    /** Registra archivos borrados del respaldo para no volver a subirlos. */
    fun noteDeletedFromBackup(ids: Set<String>) {
        val rootId = backupRootId ?: return
        val meta = backup ?: return
        val affected = ArrayList<VfsNode>()
        for (id in ids) {
            if (id == rootId) continue
            val node = node(id) ?: continue
            if (relPathOf(node) == null) continue
            affected.add(node)
            affected.addAll(descendants(id))
        }
        val files = affected.filter { it.kind == NodeKind.File }
        if (files.isEmpty()) return
        val skipped = meta.optJSONObject("skipped") ?: JSONObject()
        var changed = false
        for (file in files) {
            val rel = relPathOf(file) ?: continue
            val sha = file.storage?.sha256 ?: continue
            skipped.put(rel, JSONObject().apply {
                put("size", file.size)
                put("mtimeMs", 0L)
                put("sha256", sha)
            })
            changed = true
        }
        if (changed) {
            meta.put("skipped", skipped)
            backup = meta
            touch()
        }
    }

    fun noteRestoredFromBackup(ids: Set<String>) {
        val meta = backup ?: return
        val skipped = meta.optJSONObject("skipped") ?: return
        var changed = false
        val affected = ArrayList<VfsNode>()
        for (id in ids) {
            val node = node(id) ?: continue
            affected.add(node)
            affected.addAll(descendants(id))
        }
        for (file in affected) {
            if (file.kind != NodeKind.File) continue
            val rel = relPathOf(file) ?: continue
            if (skipped.has(rel)) {
                skipped.remove(rel)
                changed = true
            }
        }
        if (changed) {
            meta.put("skipped", skipped)
            backup = meta
            touch()
        }
    }

    // ------------------------------------------------------------ persistencia

    /** JSON completo que se sube a Telegram como índice. */
    fun toIndexJson(): String {
        val root = JSONObject()
        root.put(
            "_aviso",
            "NO BORRAR ESTE ARCHIVO. Es el índice de TGPlusDrive: guarda la organización de tu unidad " +
                "(nombres, carpetas y posiciones de cada archivo). Si lo borras, tendrás que volver a " +
                "escanear Mensajes guardados para reconstruirla."
        )
        root.put(
            "_aviso_en",
            "DO NOT DELETE THIS FILE. It is the TGPlusDrive index that stores your drive layout. " +
                "Deleting it forces a rescan of Saved Messages."
        )
        root.put("version", version)
        root.put("revision", revision)
        root.put("generatedAt", isoNow())
        root.put("nodes", JSONArray().apply { nodes.forEach { put(it.toJson()) } })
        root.put("settings", settings)
        backup?.let { root.put("backup", it) }
        return root.toString(2)
    }

    /** JSON local (incluye el id del índice y si hay cambios pendientes). */
    fun toLocalJson(): String {
        val root = JSONObject(toIndexJson())
        indexMessageId?.let { root.put("_localIndexMessageId", it) }
        root.put("_localDirty", dirty)
        return root.toString()
    }

    fun replaceWith(remote: DriveDb) {
        version = remote.version
        revision = remote.revision
        nodes = remote.nodes.toMutableList()
        settings = remote.settings
        backup = remote.backup
        indexMessageId = remote.indexMessageId
        dirty = false
    }

    /** Igual que el PC: al restaurar el remoto se conservan captions locales. */
    fun adoptRemote(remote: DriveDb) {
        val localCaptions = HashMap<String, String>()
        for (node in nodes) {
            if (!node.caption.isNullOrBlank()) localCaptions[node.id] = node.caption
        }
        val merged = remote.nodes.map { node ->
            val caption = node.caption ?: localCaptions[node.id]
            if (caption != null && caption != node.caption) node.copy(caption = caption) else node
        }
        version = remote.version
        revision = remote.revision
        nodes = merged.toMutableList()
        settings = remote.settings
        backup = remote.backup
        indexMessageId = remote.indexMessageId
        dirty = false
    }

    companion object {
        fun parse(json: String): DriveDb {
            val root = JSONObject(json)
            val db = DriveDb()
            db.version = root.optInt("version", 1).takeIf { it > 0 } ?: 1
            db.revision = root.optLong("revision")
            val array = root.optJSONArray("nodes") ?: JSONArray()
            for (i in 0 until array.length()) {
                val node = array.optJSONObject(i) ?: continue
                db.nodes.add(VfsNode.fromJson(node))
            }
            db.settings = root.optJSONObject("settings")?.let { JSONObject(it.toString()) }
                ?: JSONObject().put("theme", "light").put("view", "grid")
            db.backup = root.optJSONObject("backup")?.let { JSONObject(it.toString()) }
            db.indexMessageId = normalizeStoredMessageId(root.optLong("_localIndexMessageId")).takeIf { it > 0 }
            db.dirty = root.optBoolean("_localDirty", false)
            return db
        }

        private fun isoNow(): String {
            val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            format.timeZone = TimeZone.getTimeZone("UTC")
            return format.format(Date())
        }
    }
}

fun sanitizeName(name: String): String {
    val clean = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
    return clean.take(200).ifBlank { "Sin nombre" }
}
