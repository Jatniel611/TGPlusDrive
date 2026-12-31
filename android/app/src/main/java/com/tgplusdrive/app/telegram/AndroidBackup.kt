package com.tgplusdrive.app.telegram

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import com.tgplusdrive.app.data.DriveDb
import com.tgplusdrive.app.data.DriveStore
import com.tgplusdrive.app.data.NodeKind
import com.tgplusdrive.app.data.VfsNode
import com.tgplusdrive.app.data.sanitizeName
import com.tgplusdrive.app.work.BackgroundWork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

private data class BackupEntry(
    val size: Long,
    val mtimeMs: Long,
    val sha256: String,
    val nodeId: String,
    val parentId: String?
)

private data class SkipEntry(
    val size: Long,
    val mtimeMs: Long,
    val sha256: String
)

private class SafeFile(
    val docId: String,
    val name: String,
    val size: Long,
    val mtimeMs: Long,
    val rel: String
)

private class SafeDir(
    val docId: String,
    val name: String,
    val rel: String,
    val dirs: MutableList<SafeDir> = ArrayList(),
    val files: MutableList<SafeFile> = ArrayList()
)

data class AndroidBackupInfo(
    val enabled: Boolean,
    val paused: Boolean,
    val treeUri: String,
    val folderName: String,
    val sourceValid: Boolean,
    val files: Int,
    val skipped: Int,
    val lastScanAt: Long,
    val lastError: String?,
    val uploading: Boolean,
    val currentFile: String?,
    val currentIndex: Int,
    val currentTotal: Int
)

/**
 * Respaldo automático de una carpeta del teléfono (SAF) a Mensajes guardados.
 *
 * Es el equivalente en Android del `BackupManager` del PC:
 * - copia los archivos nuevos o modificados a la carpeta raíz marcada como
 *   respaldo (`backupOwner = "android"`), conservando subcarpetas;
 * - detecta renombres por hash y adopta archivos existentes si se pierde el
 *   manifiesto;
 * - no borra en Telegram lo que se borra en el teléfono;
 * - si el usuario borra un archivo del respaldo desde la app, lo apunta en
 *   `skipped` para no volver a subirlo mientras no cambie;
 * - publica su configuración y `skipped` en `db.androidBackup` dentro del
 *   índice para que el PC lo muestre, lo proteja y comparta los omitidos.
 *
 * El manifiesto local (carpetas, archivos y omitidos) se guarda en
 * `filesDir/android_backup.json`.
 */
class AndroidBackupManager(
    private val context: Context,
    private val store: DriveStore,
    private val host: TdDrive
) {
    private val manifestFile = File(context.filesDir, "android_backup.json")
    private val stateLock = Any()
    private val syncMutex = Mutex()
    private val generation = AtomicLong(0)

    private var enabled = false
    private var treeUri = ""
    private var folderName = ""
    private var rootFolderId: String? = null
    private var token: String? = null
    private val folders = LinkedHashMap<String, String>()
    private val entries = LinkedHashMap<String, BackupEntry>()
    private val skipped = LinkedHashMap<String, SkipEntry>()
    private var lastScanAt = 0L
    private var lastError: String? = null
    /** `updatedAt` del último metadato de respaldo propio o adoptado del índice. */
    private var metaUpdatedAt = 0L

    @Volatile
    private var paused = false
    @Volatile
    private var uploading = false
    @Volatile
    private var currentFile: String? = null
    @Volatile
    private var currentIndex = 0
    @Volatile
    private var currentTotal = 0
    @Volatile
    private var sourceValidCache = true
    @Volatile
    private var lastAttemptAt = 0L

    init {
        loadManifest()
    }

    private inline fun <T> locked(block: () -> T): T = synchronized(stateLock) { block() }

    // ------------------------------------------------------------- manifiesto

    private fun loadManifest() {
        val meta = runCatching { host.db.androidBackup }.getOrNull()
        val root = if (manifestFile.exists()) {
            runCatching { JSONObject(manifestFile.readText(Charsets.UTF_8)) }.getOrNull()
        } else {
            null
        }
        locked {
            if (root != null) {
                enabled = root.optBoolean("enabled", false)
                treeUri = root.optString("treeUri").takeIf { it.isNotBlank() && it != "null" } ?: ""
                folderName = root.optString("folderName").takeIf { it.isNotBlank() && it != "null" } ?: ""
                rootFolderId = root.optString("rootFolderId").takeIf { it.isNotBlank() && it != "null" }
                token = root.optString("token").takeIf { it.isNotBlank() && it != "null" }
                lastScanAt = root.optLong("lastScanAt")
                lastError = root.optString("lastError").takeIf { it.isNotBlank() && it != "null" }
                metaUpdatedAt = root.optLong("metaUpdatedAt")
                parseFolders(root.optJSONObject("folders")).forEach { (k, v) -> folders[k] = v }
                parseEntries(root.optJSONObject("entries")).forEach { (k, v) -> entries[k] = v }
                parseSkipped(root.optJSONObject("skipped")).forEach { (k, v) -> skipped[k] = v }
            }
            if (meta != null) adoptMetaLocked(meta, replaceSkipped = true)
            sourceValidCache = true
        }
    }

    private fun adoptMetaLocked(meta: JSONObject, replaceSkipped: Boolean) {
        val remoteUpdatedAt = meta.optLong("updatedAt", 0L)
        // Un índice remoto con metadato más antiguo (p. ej. de un dispositivo
        // que aún no vio nuestro cambio) no debe pisar una configuración local
        // más reciente (activar/desactivar, skipped, etc.).
        if (metaUpdatedAt > 0L && remoteUpdatedAt < metaUpdatedAt) return
        val metaUri = jsonString(meta, "treeUri")
        if (treeUri.isBlank()) {
            if (!metaUri.isNullOrBlank()) {
                treeUri = metaUri
                enabled = meta.optBoolean("enabled", enabled)
                folderName = jsonString(meta, "folderName") ?: folderName
                token = jsonString(meta, "token") ?: token
                rootFolderId = rootFolderId ?: jsonString(meta, "rootFolderId")
            }
        } else if (metaUri == treeUri && meta.has("enabled")) {
            // Misma carpeta: el índice manda si se desactivó desde el PC.
            enabled = meta.optBoolean("enabled", enabled)
            jsonString(meta, "folderName")?.let { if (it.isNotBlank()) folderName = it }
        }
        if (rootFolderId.isNullOrBlank()) {
            rootFolderId = jsonString(meta, "rootFolderId")
        }
        if (replaceSkipped && meta.has("skipped")) {
            val parsed = parseSkipped(meta.optJSONObject("skipped"))
            val previous = LinkedHashMap(skipped)
            skipped.clear()
            for ((rel, item) in parsed) {
                val prev = previous[rel]
                skipped[rel] = if (prev != null && prev.sha256 == item.sha256 &&
                    prev.size == item.size && prev.mtimeMs > 0
                ) {
                    item.copy(mtimeMs = prev.mtimeMs)
                } else {
                    item
                }
            }
        }
        metaUpdatedAt = maxOf(metaUpdatedAt, remoteUpdatedAt)
    }

    private fun persistManifestLocked() {
        runCatching {
            val root = JSONObject().apply {
                put("enabled", enabled)
                put("treeUri", treeUri)
                put("folderName", folderName)
                put("rootFolderId", rootFolderId ?: JSONObject.NULL)
                put("token", token ?: JSONObject.NULL)
                put("folders", JSONObject().apply {
                    for ((key, value) in folders) put(key, value)
                })
                put("entries", JSONObject().apply {
                    for ((rel, entry) in entries) {
                        put(rel, JSONObject().apply {
                            put("size", entry.size)
                            put("mtimeMs", entry.mtimeMs)
                            put("sha256", entry.sha256)
                            put("nodeId", entry.nodeId)
                            put("parentId", entry.parentId ?: JSONObject.NULL)
                        })
                    }
                })
                put("skipped", skippedToJson(skipped))
                put("lastScanAt", lastScanAt)
                put("lastError", lastError ?: JSONObject.NULL)
                put("metaUpdatedAt", metaUpdatedAt)
            }
            val tmp = File(manifestFile.parentFile, "android_backup.json.tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (manifestFile.exists()) manifestFile.delete()
            if (!tmp.renameTo(manifestFile)) {
                manifestFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        }.onFailure { Log.w(TAG, "No se pudo guardar el manifiesto del respaldo", it) }
    }

    private fun parseFolders(obj: JSONObject?): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        if (obj == null) return out
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = obj.optString(key)
            if (value.isNotBlank() && value != "null") out[key] = value
        }
        return out
    }

    private fun parseEntries(obj: JSONObject?): Map<String, BackupEntry> {
        val out = LinkedHashMap<String, BackupEntry>()
        if (obj == null) return out
        val keys = obj.keys()
        while (keys.hasNext()) {
            val rel = keys.next()
            val item = obj.optJSONObject(rel) ?: continue
            val sha = item.optString("sha256")
            val nodeId = item.optString("nodeId")
            if (sha.isBlank() || nodeId.isBlank() || nodeId == "null") continue
            out[rel] = BackupEntry(
                size = item.optLong("size"),
                mtimeMs = item.optLong("mtimeMs"),
                sha256 = sha,
                nodeId = nodeId,
                parentId = jsonString(item, "parentId")
            )
        }
        return out
    }

    private fun parseSkipped(obj: JSONObject?): LinkedHashMap<String, SkipEntry> {
        val out = LinkedHashMap<String, SkipEntry>()
        if (obj == null) return out
        val keys = obj.keys()
        while (keys.hasNext()) {
            val rel = keys.next()
            val item = obj.optJSONObject(rel) ?: continue
            val sha = item.optString("sha256")
            if (sha.isBlank()) continue
            out[rel] = SkipEntry(
                size = item.optLong("size"),
                mtimeMs = item.optLong("mtimeMs"),
                sha256 = sha
            )
        }
        return out
    }

    private fun skippedToJson(map: Map<String, SkipEntry>): JSONObject = JSONObject().apply {
        for ((rel, item) in map) {
            put(rel, JSONObject().apply {
                put("size", item.size)
                put("mtimeMs", item.mtimeMs)
                put("sha256", item.sha256)
            })
        }
    }

    private fun jsonString(obj: JSONObject?, key: String): String? {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return null
        val value = obj.optString(key)
        return value.takeIf { it.isNotBlank() && it != "null" }
    }

    // ------------------------------------------------------------- estado/info

    fun info(): AndroidBackupInfo = locked {
        AndroidBackupInfo(
            enabled = enabled,
            paused = paused,
            treeUri = treeUri,
            folderName = folderName,
            sourceValid = if (!enabled) true else sourceValidCache,
            files = entries.size,
            skipped = skipped.size,
            lastScanAt = lastScanAt,
            lastError = lastError,
            uploading = uploading,
            currentFile = currentFile,
            currentIndex = currentIndex,
            currentTotal = currentTotal
        )
    }

    private suspend fun publishInfo() {
        val info = info()
        withContext(Dispatchers.Main) {
            store.androidBackupEnabled = info.enabled
            store.androidBackupPaused = info.paused
            store.androidBackupFolderName = info.folderName.takeIf { it.isNotBlank() }
            store.androidBackupSourceUri = info.treeUri.takeIf { it.isNotBlank() }
            store.androidBackupSourceValid = info.sourceValid
            store.androidBackupFiles = info.files
            store.androidBackupSkipped = info.skipped
            store.androidBackupLastScanAt = info.lastScanAt
            store.androidBackupLastError = info.lastError
            store.androidBackupUploading = info.uploading
            store.androidBackupCurrentFile = info.currentFile
            store.androidBackupCurrentIndex = info.currentIndex
            store.androidBackupCurrentTotal = info.currentTotal
        }
    }

    private suspend fun persistMeta() {
        val snapshot = locked {
            MetaSnapshot(
                enabled = enabled,
                treeUri = treeUri,
                folderName = folderName,
                rootFolderId = rootFolderId,
                token = token,
                skipped = LinkedHashMap(skipped)
            )
        }
        if (snapshot.treeUri.isBlank() && snapshot.rootFolderId == null && !snapshot.enabled && snapshot.skipped.isEmpty()) {
            return
        }
        var stampedAt = 0L
        host.withBackupDb { db ->
            val current = db.androidBackup
            val same = current != null &&
                current.optBoolean("enabled") == snapshot.enabled &&
                current.optString("treeUri") == snapshot.treeUri &&
                current.optString("folderName") == snapshot.folderName &&
                jsonString(current, "rootFolderId") == snapshot.rootFolderId &&
                (jsonString(current, "token") ?: "") == (snapshot.token ?: "") &&
                parseSkipped(current.optJSONObject("skipped")) == snapshot.skipped
            if (same) return@withBackupDb false to Unit
            val updatedAt = maxOf(System.currentTimeMillis(), (current?.optLong("updatedAt") ?: 0L) + 1L)
            stampedAt = updatedAt
            val next = JSONObject().apply {
                put("enabled", snapshot.enabled)
                put("treeUri", snapshot.treeUri)
                put("folderName", snapshot.folderName)
                put("rootFolderId", snapshot.rootFolderId ?: JSONObject.NULL)
                if (!snapshot.token.isNullOrBlank()) put("token", snapshot.token)
                put("skipped", skippedToJson(snapshot.skipped))
                put("updatedAt", updatedAt)
            }
            db.androidBackup = next
            // El cambio de metadato forma parte del índice: hay que subirlo.
            db.markDirty()
            true to Unit
        }
        if (stampedAt > 0L) {
            locked {
                metaUpdatedAt = maxOf(metaUpdatedAt, stampedAt)
                persistManifestLocked()
            }
        }
    }

    private data class MetaSnapshot(
        val enabled: Boolean,
        val treeUri: String,
        val folderName: String,
        val rootFolderId: String?,
        val token: String?,
        val skipped: LinkedHashMap<String, SkipEntry>
    )

    // ------------------------------------------------------------- acciones

    fun isEnabled(): Boolean = locked { enabled }

    fun isPaused(): Boolean = paused

    /** Configura el respaldo con una carpeta elegida con SAF (permiso persistente). */
    suspend fun configure(uri: Uri): Result<String> = runCatching {
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            runCatching {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val nextUri = uri.toString()
            val nextName = queryRootName(uri)
                ?: throw IllegalStateException("La carpeta elegida no es accesible")
            val nextToken = sha256Hex(nextUri.toByteArray(Charsets.UTF_8)).take(16)
            generation.incrementAndGet()
            val previous = locked { treeUri to rootFolderId }
            val sourceChanged = previous.first.isNotBlank() && previous.first != nextUri
            var renameId: String? = null
            locked {
                if (sourceChanged || previous.first.isBlank()) {
                    rootFolderId = null
                    folders.clear()
                    entries.clear()
                    skipped.clear()
                    lastScanAt = 0L
                } else if (rootFolderId != null && folderName.isNotBlank() && folderName != nextName) {
                    renameId = rootFolderId
                }
                enabled = true
                paused = false
                treeUri = nextUri
                token = nextToken
                folderName = nextName
                lastError = null
                persistManifestLocked()
            }
            if (previous.first.isNotBlank() && (sourceChanged || previous.first != nextUri)) {
                host.withBackupDb { db -> db.setBackupRoot(null, null, "android") to Unit }
            }
            val idToRename = renameId
            if (idToRename != null) {
                host.withBackupDb { db ->
                    val node = db.node(idToRename)
                    if (node != null && node.kind == NodeKind.Folder && !node.trashed) {
                        db.rename(node.id, nextName)
                        true to Unit
                    } else {
                        false to Unit
                    }
                }
            }
            sourceValidCache = true
            persistMeta()
            publishInfo()
            BackgroundWork.schedulePeriodicBackup(context, true)
            BackgroundWork.schedule(context)
            nextName
        }
    }

    suspend fun disable() {
        generation.incrementAndGet()
        locked {
            enabled = false
            paused = false
            lastError = null
            persistManifestLocked()
        }
        persistMeta()
        publishInfo()
        BackgroundWork.schedulePeriodicBackup(context, false)
    }

    suspend fun pause() {
        if (!isEnabled()) return
        paused = true
        publishInfo()
    }

    suspend fun resume() {
        if (!isEnabled()) return
        paused = false
        publishInfo()
    }

    /** Sincroniza ahora (reanudando si estaba en pausa). */
    suspend fun runNow() {
        if (!isEnabled()) return
        paused = false
        publishInfo()
        sync()
    }

    suspend fun syncIfEnabled() {
        if (!isEnabled() || paused) return
        sync()
    }

    /** Escaneo automático mientras la app está visible (con límite de frecuencia). */
    suspend fun maybeAutoRun() {
        if (!isEnabled() || paused) return
        val now = System.currentTimeMillis()
        if (now - lastAttemptAt < AUTO_SCAN_INTERVAL_MS) return
        lastAttemptAt = now
        sync()
    }

    suspend fun resetSkipped() {
        locked {
            skipped.clear()
            persistManifestLocked()
        }
        persistMeta()
        publishInfo()
    }

    /** Limpia el manifiesto local al cerrar sesión. */
    fun resetLocalState() {
        generation.incrementAndGet()
        locked {
            enabled = false
            treeUri = ""
            folderName = ""
            rootFolderId = null
            token = null
            folders.clear()
            entries.clear()
            skipped.clear()
            lastScanAt = 0L
            lastError = null
            paused = false
            uploading = false
            currentFile = null
            currentIndex = 0
            currentTotal = 0
            sourceValidCache = true
            lastAttemptAt = 0L
            runCatching { manifestFile.delete() }
        }
    }

    // ------------------------------------------------------------- escaneo

    private suspend fun sync() {
        if (!syncMutex.tryLock()) return
        val gen = generation.get()
        try {
            if (!isEnabled() || paused) return
            lastAttemptAt = System.currentTimeMillis()

            // El índice remoto puede traer cambios de `skipped` hechos en el PC
            // (o un reinicio que perdió el manifiesto local).
            val meta = host.readBackupDb { db -> db.androidBackup?.let { JSONObject(it.toString()) } }
            var adopted = false
            locked {
                if (meta != null) {
                    val beforeEnabled = enabled
                    val beforeTree = treeUri
                    val beforeRoot = rootFolderId
                    val beforeSkipped = LinkedHashMap(skipped)
                    val beforeUpdatedAt = metaUpdatedAt
                    adoptMetaLocked(meta, replaceSkipped = meta.has("skipped"))
                    if (enabled != beforeEnabled || treeUri != beforeTree || rootFolderId != beforeRoot ||
                        skipped != beforeSkipped || metaUpdatedAt != beforeUpdatedAt
                    ) {
                        adopted = true
                    }
                }
                if (adopted) persistManifestLocked()
            }
            if (adopted) publishInfo()
            if (!isEnabled() || paused) return

            val tree = locked { treeUri }
            if (tree.isBlank()) {
                sourceValidCache = false
                locked {
                    lastError = "La carpeta de respaldo no está configurada"
                    persistManifestLocked()
                }
                publishInfo()
                persistMeta()
                return
            }
            val treeData = withContext(Dispatchers.IO) {
                runCatching { readSafeTree(Uri.parse(tree)) }.getOrNull()
            }
            if (treeData == null) {
                sourceValidCache = false
                locked {
                    lastError = "La carpeta de respaldo no existe o no es válida"
                    persistManifestLocked()
                }
                publishInfo()
                persistMeta()
                return
            }
            sourceValidCache = true
            if (gen != generation.get()) return

            uploading = false
            currentFile = null
            currentIndex = 0
            currentTotal = 0
            locked {
                lastError = null
                persistManifestLocked()
            }

            val allRels = HashSet<String>()
            val allFiles = ArrayList<SafeFile>()
            collectFiles(treeData, allRels, allFiles)

            val rootId = ensureRoot(gen) ?: return
            if (gen != generation.get()) return

            val activeIds = host.readBackupDb { db ->
                db.nodes.filter { !it.trashed }.map { it.id }.toHashSet()
            }
            val entrySnap = locked { HashMap(entries) }
            val skipSnap = locked { HashMap(skipped) }
            var pending = 0
            for (file in allFiles) {
                val entry = entrySnap[file.rel]
                if (entry != null && entry.nodeId in activeIds &&
                    entry.size == file.size && entry.mtimeMs == file.mtimeMs
                ) {
                    continue
                }
                val skip = skipSnap[file.rel]
                if (skip != null && skip.size == file.size && skip.mtimeMs > 0 &&
                    skip.mtimeMs == file.mtimeMs
                ) {
                    continue
                }
                pending++
            }
            currentTotal = pending
            publishInfo()

            withContext(Dispatchers.IO) {
                syncDir(treeData, rootId, gen, allRels)
            }

            if (gen == generation.get() && !paused) {
                locked {
                    lastScanAt = System.currentTimeMillis()
                    persistManifestLocked()
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Respaldo Android falló: ${e.message}", e)
            if (gen == generation.get()) {
                locked {
                    lastError = e.message ?: "Error del respaldo automático"
                    persistManifestLocked()
                }
            }
        } finally {
            if (gen == generation.get()) {
                uploading = false
                currentFile = null
                if (!paused && currentTotal > 0) currentIndex = currentTotal
                locked { persistManifestLocked() }
                runCatching { persistMeta() }
                runCatching { publishInfo() }
            }
            syncMutex.unlock()
        }
    }

    private suspend fun ensureRoot(gen: Long): String? {
        val current = locked { rootFolderId }
        if (current != null) {
            val valid = host.readBackupDb { db ->
                val node = db.node(current)
                node != null && node.kind == NodeKind.Folder && !node.trashed
            }
            if (valid) {
                val currentToken = locked { token }
                host.withBackupDb { db -> db.setBackupRoot(current, currentToken, "android") to Unit }
                locked {
                    folders[""] = current
                    persistManifestLocked()
                }
                persistMeta()
                return current
            }
        }
        if (gen != generation.get()) return null
        var chosenId: String? = null
        var chosenName: String? = null
        host.withBackupDb { db ->
            val configuredName = locked { folderName.ifBlank { "Respaldo" } }
            val currentToken = locked { token }
            var recovered: VfsNode? = db.nodes.firstOrNull {
                it.kind == NodeKind.Folder && !it.trashed && it.backup && it.backupOwner == "android"
            }
            if (recovered == null) {
                val pattern = Regex(
                    "^${Regex.escape(configuredName.trim())}(?: \\(\\d+\\))?$",
                    RegexOption.IGNORE_CASE
                )
                val candidates = db.nodes.filter { node ->
                    node.kind == NodeKind.Folder && !node.trashed && node.parentId == null &&
                        pattern.matches(node.name) &&
                        !(node.backup && (node.backupOwner ?: "pc") != "android")
                }
                if (candidates.isNotEmpty()) {
                    fun contentCount(folder: VfsNode): Int = db.descendants(folder.id)
                        .count { it.kind == NodeKind.File && !it.trashed }
                    recovered = candidates.sortedWith(
                        compareByDescending<VfsNode> { contentCount(it) }.thenBy { it.createdAt }
                    ).firstOrNull()
                }
            }
            var changed = false
            val folder = if (recovered != null) {
                recovered
            } else {
                changed = true
                db.createFolder(null, configuredName)
            }
            val marked = db.setBackupRoot(folder.id, currentToken, "android")
            chosenId = folder.id
            chosenName = folder.name
            (changed || marked) to Unit
        }
        val rootId = chosenId ?: return null
        locked {
            rootFolderId = rootId
            folders[""] = rootId
            if (!chosenName.isNullOrBlank()) folderName = chosenName!!
            persistManifestLocked()
        }
        persistMeta()
        return rootId
    }

    private suspend fun ensureFolder(rel: String, name: String, parentId: String, gen: Long): String {
        val saved = locked { folders[rel] }
        if (saved != null) {
            val valid = host.readBackupDb { db ->
                val node = db.node(saved)
                node != null && node.kind == NodeKind.Folder && !node.trashed
            }
            if (valid) return saved
        }
        if (gen != generation.get()) return parentId
        var folderId: String? = null
        host.withBackupDb { db ->
            val clean = sanitizeName(name)
            val target = clean.lowercase()
            val existing = db.children(parentId).firstOrNull {
                it.kind == NodeKind.Folder && it.name.lowercase() == target
            }
            if (existing != null) {
                folderId = existing.id
                false to Unit
            } else {
                val created = db.createFolder(parentId, clean)
                folderId = created.id
                true to Unit
            }
        }
        val id = folderId ?: return parentId
        locked {
            folders[rel] = id
            persistManifestLocked()
        }
        return id
    }

    private suspend fun syncDir(dir: SafeDir, parentId: String, gen: Long, allRels: Set<String>) {
        for (sub in dir.dirs) {
            if (gen != generation.get() || paused) return
            val childId = ensureFolder(sub.rel, sub.name, parentId, gen)
            syncDir(sub, childId, gen, allRels)
        }
        for (file in dir.files) {
            if (gen != generation.get() || paused) return
            syncFile(file, parentId, gen, allRels)
            if (paused) return
        }
    }

    private suspend fun syncFile(file: SafeFile, parentId: String, gen: Long, allRels: Set<String>) {
        val entry = locked { entries[file.rel] }
        val node = entry?.let { e -> host.readBackupDb { db -> db.node(e.nodeId) } }
        val tombstonedAt = if (entry != null) {
            host.readBackupDb { db -> db.tombstones[entry.nodeId] }
        } else {
            null
        }
        val tombstoned = tombstonedAt != null &&
            (node == null || node.trashed || node.updatedAt <= tombstonedAt)
        if (entry != null && tombstoned &&
            entry.size == file.size && entry.mtimeMs == file.mtimeMs
        ) {
            // Borrado definitivamente (aquí o en el PC) y la lápida llegó por
            // el índice: no re-subir el archivo desde la carpeta del teléfono.
            locked {
                skipped[file.rel] = SkipEntry(entry.size, entry.mtimeMs, entry.sha256)
                entries.remove(file.rel)
                persistManifestLocked()
            }
            return
        }
        if (entry != null && node != null && !node.trashed && !tombstoned &&
            entry.size == file.size && entry.mtimeMs == file.mtimeMs
        ) {
            return
        }
        val skipBefore = locked { skipped[file.rel] }
        if (skipBefore != null && (node == null || node.trashed || tombstoned) &&
            skipBefore.size == file.size && skipBefore.mtimeMs > 0 &&
            skipBefore.mtimeMs == file.mtimeMs
        ) {
            return
        }
        if (gen != generation.get() || paused) return
        currentIndex += 1
        currentFile = file.rel
        publishInfo()

        val tree = Uri.parse(locked { treeUri })
        val maxBytes = if (store.premium) 4L * 1024L * 1024L * 1024L else 2L * 1024L * 1024L * 1024L
        // Archivos que se dividen: no se copian enteros a filesDir (con poco
        // espacio libre fallaba con ENOSPC). Se calcula el hash leyendo el SAF
        // sin escribir y cada parte se extrae a un temporal de su tamaño.
        val large = file.size > splitThresholdBytes(maxBytes)
        val tempDir = if (large) null else host.newBackupPendingDir("bk-${UUID.randomUUID()}")
        val tempFile = tempDir?.let { File(it, sanitizeName(file.name)) }
        val copied = withContext(Dispatchers.IO) {
            runCatching {
                if (large) hashDocument(tree, file.docId) else copyDocument(tree, file.docId, tempFile!!)
            }.getOrNull()
        }
        fun cleanTemp() {
            if (tempDir != null && tempDir.exists()) runCatching { tempDir.deleteRecursively() }
        }
        if (copied == null) {
            cleanTemp()
            locked {
                lastError = "No se pudo leer ${file.rel}"
                persistManifestLocked()
            }
            publishInfo()
            return
        }
        val actualSize = copied.first
        val hash = copied.second
        if (gen != generation.get()) {
            cleanTemp()
            return
        }

        if (entry != null && tombstoned && entry.sha256 == hash) {
            cleanTemp()
            locked {
                skipped[file.rel] = SkipEntry(actualSize, file.mtimeMs, hash)
                entries.remove(file.rel)
                persistManifestLocked()
            }
            return
        }

        if (entry != null && node != null && !node.trashed && !tombstoned && entry.sha256 == hash) {
            cleanTemp()
            locked {
                entries[file.rel] = entry.copy(size = actualSize, mtimeMs = file.mtimeMs)
                persistManifestLocked()
            }
            return
        }

        val skip = locked { skipped[file.rel] }
        if (skip != null && skip.sha256 == hash) {
            cleanTemp()
            locked {
                // Mismo contenido que el usuario borró del respaldo: omitir y
                // recordar tamaño/fecha para no rehacer el hash en cada escaneo.
                skipped[file.rel] = SkipEntry(actualSize, file.mtimeMs, hash)
                if (node == null || node.trashed || tombstoned) entries.remove(file.rel)
                persistManifestLocked()
            }
            return
        }

        val needsAdoption = entry == null || node == null || node.trashed
        if (needsAdoption) {
            // Manifiesto perdido o nodo antiguo en papelera: adoptar el archivo
            // que ya está en la carpeta de respaldo en vez de subirlo otra vez.
            val adopted = host.readBackupDb { db ->
                val target = file.name.lowercase()
                db.children(parentId).firstOrNull { candidate ->
                    candidate.kind == NodeKind.File &&
                        candidate.name.lowercase() == target &&
                        candidate.size == actualSize &&
                        (candidate.storage?.sha256.isNullOrBlank() || candidate.storage?.sha256 == hash)
                }
            }
            if (adopted != null) {
                cleanTemp()
                val oldId = entry?.nodeId?.takeIf { it != adopted.id }
                locked {
                    skipped.remove(file.rel)
                    entries[file.rel] = BackupEntry(actualSize, file.mtimeMs, hash, adopted.id, parentId)
                    persistManifestLocked()
                }
                if (oldId != null) runCatching { host.deleteBackupOldNode(oldId) }
                publishInfo()
                return
            }

            if (entry == null) {
                // Renombre en el teléfono: mismo contenido con otro nombre.
                val missingRel = locked {
                    entries.entries.firstOrNull { (rel, item) ->
                        rel != file.rel && item.sha256 == hash && rel !in allRels
                    }?.key
                }
                if (missingRel != null) {
                    val prev = locked { entries[missingRel] }
                    if (prev != null) {
                        val moved = runCatching {
                            host.withBackupDb { db ->
                                val previousNode = db.node(prev.nodeId)
                                if (previousNode == null || previousNode.trashed) {
                                    false to false
                                } else {
                                    val movedCount = db.moveTo(setOf(prev.nodeId), parentId)
                                    val renamed = db.rename(prev.nodeId, file.name)
                                    (movedCount > 0 || renamed.name != previousNode.name) to true
                                }
                            }
                        }.getOrDefault(false)
                        if (moved) {
                            cleanTemp()
                            locked {
                                entries.remove(missingRel)
                                skipped.remove(file.rel)
                                entries[file.rel] = BackupEntry(actualSize, file.mtimeMs, hash, prev.nodeId, parentId)
                                persistManifestLocked()
                            }
                            publishInfo()
                            return
                        }
                    }
                }
            }
        }

        val oldId = entry?.nodeId
        if (oldId != null) {
            host.withBackupDb { db ->
                if (db.node(oldId) != null) {
                    db.trash(setOf(oldId))
                    true to Unit
                } else {
                    false to Unit
                }
            }
        }
        uploading = true
        publishInfo()
        val transferId = "bk-${UUID.randomUUID()}"
        val createdId = try {
            if (large) {
                val docUri = DocumentsContract.buildDocumentUriUsingTree(tree, file.docId)
                host.uploadBackupUri(parentId, docUri, file.name, hash, actualSize, transferId)
            } else {
                host.uploadBackupFile(parentId, tempFile!!, file.name, hash, actualSize, transferId)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Respaldo: fallo subiendo ${file.rel}", e)
            null
        }
        cleanTemp()
        if (createdId == null) {
            if (oldId != null) {
                host.withBackupDb { db ->
                    if (db.node(oldId)?.trashed == true) {
                        db.restore(setOf(oldId))
                        true to Unit
                    } else {
                        false to Unit
                    }
                }
            }
            if (gen == generation.get() && !paused) {
                locked {
                    lastError = "No se pudo subir ${file.rel}"
                    persistManifestLocked()
                }
            }
            publishInfo()
            return
        }
        if (oldId != null) {
            runCatching { host.deleteBackupOldNode(oldId) }
        }
        if (gen != generation.get()) return
        locked {
            skipped.remove(file.rel)
            entries[file.rel] = BackupEntry(actualSize, file.mtimeMs, hash, createdId, parentId)
            persistManifestLocked()
        }
        publishInfo()
    }

    // ------------------------------------------------------------- SAF

    private fun queryRootName(tree: Uri): String? {
        val resolver = context.contentResolver
        val rootDocId = DocumentsContract.getTreeDocumentId(tree)
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, rootDocId)
        resolver.query(
            uri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            ),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val name = cursor.getString(0)
                val mime = cursor.getString(1).orEmpty()
                if (!name.isNullOrBlank() &&
                    (mime == DocumentsContract.Document.MIME_TYPE_DIR || mime.isBlank())
                ) {
                    return name
                }
            }
        }
        return null
    }

    private fun readSafeTree(tree: Uri): SafeDir? {
        val resolver = context.contentResolver
        val rootDocId = DocumentsContract.getTreeDocumentId(tree)
        val rootName = queryRootName(tree) ?: return null
        val visited = HashSet<String>()
        fun build(docId: String, name: String, rel: String, depth: Int): SafeDir {
            val dir = SafeDir(docId, name, rel)
            if (depth > 64 || !visited.add(docId)) return dir
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
            )
            data class Row(
                val id: String,
                val name: String,
                val mime: String,
                val size: Long,
                val mtime: Long
            )
            val rows = ArrayList<Row>()
            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0) ?: continue
                    val childName = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2).orEmpty()
                    val size = if (cursor.isNull(3)) 0L else cursor.getLong(3)
                    val mtime = if (cursor.isNull(4)) 0L else cursor.getLong(4)
                    rows.add(Row(id, childName, mime, size, mtime))
                }
            }
            rows.sortBy { it.name.lowercase() }
            for (row in rows) {
                val childRel = if (rel.isBlank()) row.name else "$rel/${row.name}"
                if (row.mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    dir.dirs.add(build(row.id, row.name, childRel, depth + 1))
                } else {
                    dir.files.add(SafeFile(row.id, row.name, row.size, row.mtime, childRel))
                }
            }
            return dir
        }
        return build(rootDocId, rootName, "", 0)
    }

    private fun collectFiles(dir: SafeDir, rels: MutableSet<String>, files: MutableList<SafeFile>) {
        for (file in dir.files) {
            rels.add(file.rel)
            files.add(file)
        }
        for (sub in dir.dirs) collectFiles(sub, rels, files)
    }

    private fun hashDocument(tree: Uri, docId: String): Pair<Long, String> {
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
                size += read
            }
        } ?: throw IllegalStateException("No se pudo abrir el documento")
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        return size to hash
    }

    private fun copyDocument(tree: Uri, docId: String, dest: File): Pair<Long, String> {
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        dest.parentFile?.mkdirs()
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output ->
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    size += read
                }
            }
        } ?: throw IllegalStateException("No se pudo abrir el documento")
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        return size to hash
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "TGPlusDrive"
        private const val AUTO_SCAN_INTERVAL_MS = 60_000L
    }
}
