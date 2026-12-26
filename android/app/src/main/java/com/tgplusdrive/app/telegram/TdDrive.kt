package com.tgplusdrive.app.telegram

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import com.tgplusdrive.app.data.DriveDb
import com.tgplusdrive.app.data.DriveNode
import com.tgplusdrive.app.data.DriveStore
import com.tgplusdrive.app.data.NodeKind
import com.tgplusdrive.app.data.StoragePart
import com.tgplusdrive.app.data.StorageRef
import com.tgplusdrive.app.data.TransferItem
import com.tgplusdrive.app.data.VfsNode
import com.tgplusdrive.app.data.formatSize
import com.tgplusdrive.app.data.guessMime
import com.tgplusdrive.app.data.sanitizeName
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class OperationCanceled : Exception("Cancelado")

data class SentMessage(val messageId: Long, val fileId: String?)

/** Entrada de una carpeta elegida con SAF para subirla entera. */
data class UploadTreeItem(
    val relativePath: String,
    val isFolder: Boolean,
    val uri: Uri? = null
)

private const val UPLOAD_UNIT = 512L * 1024L
private const val MAX_SINGLE_UPLOAD_BYTES = 4000L * UPLOAD_UNIT - 8L * 1024L * 1024L
private const val MAX_SAFE_PART_BYTES = 1536L * 1024L * 1024L
private const val MIN_PART_BYTES = 64L * 1024L * 1024L
private const val UPLOAD_TIMEOUT_MS = 90L * 60L * 1000L
private const val DOWNLOAD_POLL_MS = 250L

/** Mismo techo que `splitThresholdBytes` del PC (4000 fragmentos de 512 KiB). */
fun splitThresholdBytes(maxBytes: Long): Long {
    val ceiling = minOf(maxBytes, MAX_SINGLE_UPLOAD_BYTES)
    return (ceiling / UPLOAD_UNIT) * UPLOAD_UNIT
}

/** Mismo tamaño de parte que `partSafeBytes` del PC (1.5 GiB con margen). */
fun partSafeBytes(maxBytes: Long): Long {
    val ceiling = minOf(maxBytes - 64L * 1024L * 1024L, MAX_SAFE_PART_BYTES)
    val aligned = (ceiling / UPLOAD_UNIT) * UPLOAD_UNIT
    return maxOf(MIN_PART_BYTES, aligned)
}

fun partFileName(originalName: String, offset: Long): String {
    val padded = maxOf(0L, offset).toString().padStart(12, '0')
    return "$originalName.part-$padded"
}

/**
 * Motor de escritura y sincronización de la unidad en Android.
 *
 * Mantiene el mismo `DriveDb` que el índice del PC: cada cambio local sube el
 * índice (con 3 s de debounce) y el botón de sincronizar trae primero el índice
 * remoto si es más nuevo. Las subidas respetan el contrato de captions y partes
 * del PC para que ambos dispositivos vean exactamente los mismos archivos.
 */
class TdDrive(
    private val context: Context,
    private val client: TdClient,
    val store: DriveStore,
    private val reader: TdIndexReader = TdIndexReader(client)
) {
    val db = DriveDb()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dbMutex = Mutex()
    private val pushMutex = Mutex()
    private val syncMutex = Mutex()
    private val thumbnails = ThumbnailLoader(context, client, reader)
    @Volatile
    private var lastSyncAt = 0L
    private val localFile = File(context.filesDir, "vfs.json")
    private var pushJob: Job? = null
    private val sendingCounter = AtomicInteger(1000)
    private val canceledTransfers: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Detiene una subida o descarga en curso (lo que esté en el panel de transferencias). */
    fun cancelTransfer(id: String) {
        canceledTransfers.add(id)
    }

    private fun isCanceled(id: String): Boolean = id in canceledTransfers

    init {
        runCatching {
            if (localFile.exists()) {
                val parsed = DriveDb.parse(localFile.readText(Charsets.UTF_8))
                db.replaceWith(parsed)
                db.indexMessageId = parsed.indexMessageId
                db.dirty = parsed.dirty
            }
        }.onFailure { Log.w(TAG, "No se pudo leer la caché local del índice", it) }
    }

    fun reset() {
        pushJob?.cancel()
        scope.coroutineContext[Job]?.cancelChildren()
        db.replaceWith(DriveDb())
        db.indexMessageId = null
        db.dirty = false
        runCatching { localFile.delete() }
    }

    // ------------------------------------------------------------------ sync

    suspend fun loadInitial() {
        withContext(Dispatchers.Main) {
            store.loading = true
            store.syncing = true
            store.error = null
        }
        val result = syncMutex.withLock {
            runCatching { syncInternal(initial = true, manual = false) }
        }
        lastSyncAt = System.currentTimeMillis()
        val error = result.exceptionOrNull()?.message
        withContext(Dispatchers.Main) {
            store.loading = false
            store.syncing = false
            store.error = error
        }
    }

    suspend fun syncNow() {
        withContext(Dispatchers.Main) {
            if (store.syncing) return@withContext
            store.loading = true
            store.syncing = true
            store.error = null
        }
        val result = syncMutex.withLock {
            runCatching { syncInternal(initial = false, manual = true) }
        }
        lastSyncAt = System.currentTimeMillis()
        val error = result.exceptionOrNull()?.message
        withContext(Dispatchers.Main) {
            store.loading = false
            store.syncing = false
            store.error = error
        }
    }

    /**
     * Sincronización silenciosa (al volver a la app y cada cierto tiempo):
     * trae lo que haya publicado el PC y sube cambios locales pendientes sin
     * mostrar pantalla de carga ni pisar el mensaje de error de la UI.
     */
    suspend fun syncQuietly() {
        if (System.currentTimeMillis() - lastSyncAt < 5_000) return
        if (!syncMutex.tryLock()) return
        try {
            withContext(Dispatchers.Main) { store.syncing = true }
            val result = runCatching { syncInternal(initial = false, manual = false) }
            lastSyncAt = System.currentTimeMillis()
            result.onFailure { Log.w(TAG, "Sincronización automática falló: ${it.message}") }
        } finally {
            withContext(Dispatchers.Main) { store.syncing = false }
            syncMutex.unlock()
        }
    }

    private suspend fun syncInternal(initial: Boolean, manual: Boolean) {
        // Datos de la cuenta (premium cambia el límite de subida).
        client.request("getMe")?.let { me ->
            val premium = me.optBoolean("premium")
            withContext(Dispatchers.Main) { store.premium = premium }
        }
        val bundleResult = reader.loadIndexBundle()
        val bundle = bundleResult.getOrNull()
        var mustPush = false
        if (bundle != null) {
            val remote = bundle.index
            Log.i(
                TAG,
                "Índice remoto: rev=${remote.db.revision} msg=${remote.messageId} " +
                    "índices=${bundle.messageIds} · local rev=${db.revision} dirty=${db.dirty}"
            )
            var keepId: Long? = null
            dbMutex.withLock {
                when {
                    db.nodes.isEmpty() -> {
                        db.replaceWith(remote.db)
                        db.indexMessageId = remote.messageId
                        db.dirty = false
                        saveLocalLocked()
                        keepId = remote.messageId
                    }
                    remote.db.revision > db.revision -> {
                        if (db.dirty) {
                            mergeRemoteLocked(remote.db, remote.messageId)
                            mustPush = true
                        } else {
                            db.adoptRemote(remote.db)
                            db.indexMessageId = remote.messageId
                            db.dirty = false
                            saveLocalLocked()
                            keepId = remote.messageId
                        }
                    }
                    remote.db.revision == db.revision -> {
                        if (db.dirty) {
                            mustPush = true
                        } else {
                            db.indexMessageId = remote.messageId
                            saveLocalLocked()
                            keepId = remote.messageId
                        }
                    }
                    else -> {
                        // El local va por delante del índice remoto.
                        mustPush = true
                    }
                }
            }
            if (mustPush) {
                pushNow()
            } else if (keepId != null) {
                cleanupIndexMessages(keepId!!, bundle.messageIds)
            }
        } else {
            val error = bundleResult.exceptionOrNull()
            val notFound = error?.message?.contains("No encontré") == true
            if (db.nodes.isNotEmpty()) {
                if (notFound || db.dirty || manual) {
                    runCatching { pushNow() }.onFailure { err ->
                        if (manual) throw err else Log.w(TAG, "Sin conexión para subir el índice", err)
                    }
                }
            } else {
                throw error ?: IllegalStateException("No se pudo leer el índice")
            }
        }
        publish()
    }

    private fun mergeRemoteLocked(remote: DriveDb, remoteMessageId: Long) {
        val merged = LinkedHashMap<String, VfsNode>()
        for (node in remote.nodes) merged[node.id] = node
        for (node in db.nodes) {
            val other = merged[node.id]
            if (other == null || node.updatedAt >= other.updatedAt) merged[node.id] = node
        }
        val localBackup = db.backup
        db.nodes = merged.values.toMutableList()
        db.backup = localBackup ?: remote.backup
        db.revision = maxOf(db.revision, remote.revision) + 1
        db.indexMessageId = remoteMessageId
        db.dirty = true
        saveLocalLocked()
    }

    /** Borra todos los mensajes de índice anteriores; deja vivo solo `keepId`. */
    private suspend fun cleanupIndexMessages(keepId: Long, knownIds: List<Long>) {
        val tracked = dbMutex.withLock { db.indexMessageId }
        val extras = (knownIds + listOfNotNull(tracked))
            .filter { it > 0 && it != keepId }
            .distinct()
        if (extras.isEmpty()) return
        runCatching { deleteMessages(extras) }
            .onFailure { Log.w(TAG, "No se pudieron borrar los índices antiguos", it) }
        Log.i(TAG, "Índices duplicados borrados: $extras (queda $keepId)")
    }

    private fun saveLocalLocked() {
        runCatching {
            val tmp = File(localFile.parentFile, "vfs.json.tmp")
            tmp.writeText(db.toLocalJson(), Charsets.UTF_8)
            if (localFile.exists()) localFile.delete()
            if (!tmp.renameTo(localFile)) {
                localFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        }.onFailure { Log.w(TAG, "No se pudo guardar la caché local", it) }
    }

    private suspend fun publish() {
        withContext(Dispatchers.Main) { store.publish(db) }
    }

    fun schedulePush() {
        pushJob?.cancel()
        pushJob = scope.launch {
            delay(3000)
            runCatching { pushNow() }
                .onFailure {
                    Log.w(TAG, "No se pudo sincronizar el índice: ${it.message}")
                    withContext(Dispatchers.Main) {
                        store.emitMessage("No se pudo subir el índice: ${it.message}")
                    }
                }
        }
    }

    private suspend fun pushNow() {
        pushMutex.withLock {
            var skipUpload = false
            var keepId: Long? = null
            val oldIds = ArrayList<Long>()
            val bundle = runCatching { reader.loadIndexBundle().getOrNull() }.getOrNull()
            if (bundle != null) {
                oldIds.addAll(bundle.messageIds)
                val remote = bundle.index
                dbMutex.withLock {
                    when {
                        db.nodes.isEmpty() && db.revision == 0L -> skipUpload = true
                        remote.db.revision > db.revision -> {
                            if (db.dirty) {
                                mergeRemoteLocked(remote.db, remote.messageId)
                            } else {
                                db.adoptRemote(remote.db)
                                db.indexMessageId = remote.messageId
                                db.dirty = false
                                saveLocalLocked()
                                skipUpload = true
                                keepId = remote.messageId
                            }
                        }
                        remote.db.revision == db.revision -> {
                            if (db.dirty) {
                                // Misma revisión con cambios en ambos lados:
                                // fusionar antes de subir para no perder nada.
                                mergeRemoteLocked(remote.db, remote.messageId)
                            } else {
                                db.indexMessageId = remote.messageId
                                saveLocalLocked()
                                skipUpload = true
                                keepId = remote.messageId
                            }
                        }
                        else -> {
                            // El local está por delante: se sube tal cual.
                        }
                    }
                }
            } else {
                dbMutex.withLock {
                    oldIds.addAll(listOfNotNull(db.indexMessageId))
                    if (db.nodes.isEmpty() && db.revision == 0L) skipUpload = true
                }
            }
            if (skipUpload) {
                if (keepId != null) cleanupIndexMessages(keepId!!, oldIds)
                publish()
                return@withLock
            }
            val (payload, revision, previous) = dbMutex.withLock {
                if (db.nodes.isEmpty() && db.revision == 0L) {
                    Triple("", 0L, null)
                } else {
                    Triple(db.toIndexJson(), db.revision, db.indexMessageId)
                }
            }
            if (payload.isEmpty()) {
                publish()
                return@withLock
            }
            val dir = File(context.cacheDir, "index").apply { mkdirs() }
            // El archivo NO se borra tras subirlo: TDLib guarda como ruta local
            // del mensaje enviado la ruta de origen, y si se elimina, la
            // siguiente lectura del propio índice falla con ENOENT.
            val file = File(dir, TdIndexReader.INDEX_FILE_NAME)
            file.writeText(payload, Charsets.UTF_8)
            val sent = sendDocumentToSaved(file, TdIndexReader.INDEX_CAPTION, {}, { false })
            // Un solo índice en Mensajes guardados: borrar todos los anteriores,
            // no solo el último que recordaba esta instalación.
            val deleteIds = (oldIds + listOfNotNull(previous))
                .filter { it > 0 && it != sent.messageId }
                .distinct()
            if (deleteIds.isNotEmpty()) {
                runCatching { deleteMessages(deleteIds) }
                    .onFailure { Log.w(TAG, "No se pudieron borrar los índices antiguos", it) }
            }
            Log.i(TAG, "Índice subido: rev=$revision msg=${sent.messageId} borrados=$deleteIds")
            var dirtyAgain = false
            dbMutex.withLock {
                db.indexMessageId = sent.messageId
                if (db.revision == revision) {
                    db.dirty = false
                } else {
                    dirtyAgain = true
                }
                saveLocalLocked()
            }
            publish()
            if (dirtyAgain) schedulePush()
        }
    }

    // -------------------------------------------------------------- acciones

    /** Archivo de miniatura local para la rejilla (o null si no hay). */
    suspend fun thumbnailFile(node: DriveNode): File? = thumbnails.load(node)

    suspend fun createFolder(parentId: String?, name: String) {
        val clean = sanitizeName(name)
        if (clean.isBlank()) return
        dbMutex.withLock {
            db.createFolder(parentId, clean)
            saveLocalLocked()
        }
        publish()
        schedulePush()
    }

    suspend fun renameNode(id: String, name: String) {
        if (store.backupEnabled && db.isBackupRoot(id)) {
            reportError("La carpeta de respaldo está protegida: no se puede renombrar.")
            return
        }
        val (updated, messageIds) = dbMutex.withLock {
            val node = db.node(id) ?: throw IllegalStateException("Elemento no encontrado")
            val updated = db.rename(id, name)
            val ids = node.storage?.let { storage ->
                if (storage.parts.isNotEmpty()) storage.parts.map { it.messageId }
                else listOfNotNull(storage.messageId)
            } ?: emptyList()
            saveLocalLocked()
            updated to ids
        }
        publish()
        schedulePush()
        // El nombre en Telegram vive en el caption: se actualiza sin bloquear.
        scope.launch {
            for (messageId in messageIds) {
                runCatching { renameInCaption(messageId, updated.name) }
            }
        }
    }

    suspend fun setStarred(ids: Set<String>, starred: Boolean) {
        if (ids.isEmpty()) return
        dbMutex.withLock {
            db.setStarred(ids, starred)
            saveLocalLocked()
        }
        publish()
        schedulePush()
    }

    suspend fun trashNodes(ids: Set<String>) {
        if (ids.isEmpty()) return
        if (store.backupEnabled && ids.any { db.isBackupRoot(it) }) {
            reportError("La carpeta de respaldo está protegida. Desactiva el respaldo antes de moverla a la papelera.")
            return
        }
        dbMutex.withLock {
            if (db.backupEnabled) db.noteDeletedFromBackup(ids)
            db.trash(ids)
            saveLocalLocked()
        }
        publish()
        schedulePush()
    }

    suspend fun restoreNodes(ids: Set<String>) {
        if (ids.isEmpty()) return
        dbMutex.withLock {
            db.restore(ids)
            if (db.backupEnabled) db.noteRestoredFromBackup(ids)
            saveLocalLocked()
        }
        publish()
        schedulePush()
    }

    suspend fun deleteForever(ids: Set<String>) {
        if (ids.isEmpty()) return
        if (store.backupEnabled && ids.any { db.isBackupRoot(it) }) {
            reportError("La carpeta de respaldo está protegida. Desactiva el respaldo antes de eliminarla definitivamente.")
            return
        }
        val removed = dbMutex.withLock {
            if (db.backupEnabled) db.noteDeletedFromBackup(ids)
            val removed = db.deleteForever(ids)
            saveLocalLocked()
            removed
        }
        publish()
        schedulePush()
        val toDelete = ArrayList<Long>()
        for (node in removed) {
            val storage = node.storage ?: continue
            if (storage.provider != "telegram") continue
            if (storage.parts.isNotEmpty()) storage.parts.forEach { toDelete.add(it.messageId) }
            else storage.messageId?.let { toDelete.add(it) }
            storage.toolMessageId?.let { toDelete.add(it) }
        }
        if (toDelete.isNotEmpty()) {
            scope.launch {
                runCatching { deleteMessages(toDelete.toSet().toList()) }
                    .onFailure { Log.w(TAG, "No se pudieron borrar algunos mensajes de Telegram", it) }
            }
        }
    }

    suspend fun moveNodes(ids: Set<String>, targetId: String?) {
        if (ids.isEmpty()) return
        if (store.backupEnabled && ids.any { db.backupAncestorOf(it) != null }) {
            reportError("La carpeta de respaldo está protegida: no se puede mover. Desactiva el respaldo automático.")
            return
        }
        try {
            dbMutex.withLock {
                db.moveTo(ids, targetId)
                saveLocalLocked()
            }
        } catch (e: Throwable) {
            reportError(e.message ?: "No se pudo mover")
            return
        }
        publish()
        schedulePush()
    }

    suspend fun resetBackupSkipped() {
        dbMutex.withLock {
            val meta = db.backup ?: return@withLock
            meta.put("skipped", JSONObject())
            db.backup = meta
            saveLocalLocked()
        }
        publish()
        schedulePush()
    }

    // -------------------------------------------------------------- subidas

    suspend fun uploadFile(parentId: String?, uri: Uri) {
        withContext(Dispatchers.IO) {
            val transferId = "up-${UUID.randomUUID()}"
            val name = displayNameOf(uri) ?: "archivo"
            try {
                val copied = copyUriToTemp(uri, name)
                val nodeId = UUID.randomUUID().toString()
                uploadPrepared(transferId, parentId, copied.file, copied.name, copied.sha256, nodeId, copied.size)
            } catch (e: Throwable) {
                Log.w(TAG, "Error subiendo archivo", e)
                finishTransfer(transferId, "error", e.message ?: "Error de subida")
                reportError("No se pudo subir «$name»: ${e.message ?: "error"}")
            }
        }
    }

    suspend fun uploadTree(parentId: String?, items: List<UploadTreeItem>) {
        if (items.isEmpty()) return
        withContext(Dispatchers.IO) {
            val folderIds = HashMap<String, String>()
            for (item in items) {
                val path = item.relativePath.trim('/')
                if (path.isBlank()) continue
                if (item.isFolder) {
                    val parentPath = path.substringBeforeLast('/', "")
                    val parentFolderId = if (parentPath.isBlank()) null else folderIds[parentPath] ?: parentId
                    val folderId = dbMutex.withLock {
                        val existing = db.nodes.firstOrNull {
                            it.kind == NodeKind.Folder && it.parentId == parentFolderId &&
                                !it.trashed && it.name.equals(path.substringAfterLast('/'), ignoreCase = true)
                        }
                        if (existing != null) {
                            existing.id
                        } else {
                            val created = db.createFolder(parentFolderId, path.substringAfterLast('/'))
                            saveLocalLocked()
                            created.id
                        }
                    }
                    folderIds[path] = folderId
                    publish()
                    schedulePush()
                } else {
                    val uri = item.uri ?: continue
                    val parentPath = path.substringBeforeLast('/', "")
                    val targetParent = if (parentPath.isBlank()) parentId else folderIds[parentPath] ?: parentId
                    val transferId = "up-${UUID.randomUUID()}"
                    try {
                        val name = displayNameOf(uri) ?: path.substringAfterLast('/')
                        val copied = copyUriToTemp(uri, name)
                        val nodeId = UUID.randomUUID().toString()
                        uploadPrepared(transferId, targetParent, copied.file, copied.name, copied.sha256, nodeId, copied.size)
                    } catch (e: Throwable) {
                        Log.w(TAG, "Error subiendo $path", e)
                        finishTransfer(transferId, "error", e.message ?: "Error de subida")
                        reportError("No se pudo subir «${path.substringAfterLast('/')}»: ${e.message ?: "error"}")
                    }
                }
            }
        }
    }

    private data class CopiedFile(val file: File, val name: String, val size: Long, val sha256: String)

    private fun copyUriToTemp(uri: Uri, rawName: String): CopiedFile {
        val name = sanitizeName(rawName)
        val dir = File(context.cacheDir, "uploads/${UUID.randomUUID()}").apply { mkdirs() }
        val dest = File(dir, name)
        val digest = MessageDigest.getInstance("SHA-256")
        val resolver = context.contentResolver
        var size = 0L
        resolver.openInputStream(uri)?.use { input ->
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
        } ?: throw IllegalStateException("No se pudo abrir el archivo")
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        return CopiedFile(dest, name, size, sha)
    }

    private suspend fun uploadPrepared(
        transferId: String,
        parentId: String?,
        source: File,
        name: String,
        sha256: String,
        nodeId: String,
        size: Long
    ) {
        val mime = guessMime(name)
        setTransfer(TransferItem(transferId, name, "upload", 0f, "uploading", "Preparando…"))
        val uploadedIds = ArrayList<Long>()
        var committed = false
        try {
            val maxBytes = if (store.premium) 4L * 1024L * 1024L * 1024L else 2L * 1024L * 1024L * 1024L
            val splitLimit = splitThresholdBytes(maxBytes)
            val partSize = partSafeBytes(maxBytes)
            val split = size > splitLimit
            val storage: StorageRef
            if (!split) {
                val caption = "TGPLUSDRIVE|$nodeId|$name"
                val sent = sendDocumentToSaved(source, caption, { p ->
                    setTransfer(TransferItem(transferId, name, "upload", p, "uploading", sizeLabel(p, size)))
                }) { isCanceled(transferId) }
                uploadedIds.add(sent.messageId)
                if (isCanceled(transferId)) throw OperationCanceled()
                storage = StorageRef(
                    provider = "telegram",
                    messageId = sent.messageId,
                    fileId = sent.fileId,
                    sha256 = sha256
                )
            } else {
                val totalParts = ((size + partSize - 1) / partSize).toInt()
                val parts = ArrayList<StoragePart>()
                val chunkRoot = File(source.parentFile, "chunks-${UUID.randomUUID()}").apply { mkdirs() }
                var doneBytes = 0L
                try {
                    for (index in 0 until totalParts) {
                        if (isCanceled(transferId)) throw OperationCanceled()
                        val offset = index.toLong() * partSize
                        val length = minOf(partSize, size - offset)
                        val chunkDir = File(chunkRoot, "p$index").apply { mkdirs() }
                        val chunk = File(chunkDir, partFileName(name, offset))
                        RandomAccessFile(source, "r").use { input ->
                            chunk.outputStream().use { output ->
                                input.seek(offset)
                                val buffer = ByteArray(1024 * 1024)
                                var left = length
                                while (left > 0) {
                                    val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                                    if (read <= 0) break
                                    output.write(buffer, 0, read)
                                    left -= read
                                }
                            }
                        }
                        val caption = "TGPLUSDRIVE|$nodeId|$name|PART|$index|$totalParts|$offset|$length"
                        val completedBefore = doneBytes
                        val sent = sendDocumentToSaved(chunk, caption, { p ->
                            val totalDone = completedBefore + (p * length).toLong()
                            val overall = if (size > 0) (totalDone.toFloat() / size.toFloat()).coerceIn(0f, 1f) else 0f
                            setTransfer(
                                TransferItem(
                                    transferId,
                                    name,
                                    "upload",
                                    overall,
                                    "uploading",
                                    "Parte ${index + 1}/$totalParts · ${sizeLabel(overall, size)}"
                                )
                            )
                        }) { isCanceled(transferId) }
                        chunk.delete()
                        chunkDir.delete()
                        uploadedIds.add(sent.messageId)
                        doneBytes += length
                        parts.add(StoragePart(sent.messageId, sent.fileId, length, offset))
                        setTransfer(
                            TransferItem(
                                transferId,
                                name,
                                "upload",
                                (doneBytes.toFloat() / size.toFloat()).coerceIn(0f, 1f),
                                "uploading",
                                "Parte ${index + 1}/$totalParts · ${sizeLabel(doneBytes.toFloat() / size.toFloat(), size)}"
                            )
                        )
                    }
                } finally {
                    chunkRoot.deleteRecursively()
                }
                if (isCanceled(transferId)) throw OperationCanceled()
                storage = StorageRef(
                    provider = "telegram",
                    messageId = parts.firstOrNull()?.messageId,
                    fileId = parts.firstOrNull()?.fileId,
                    parts = parts,
                    partsComplete = true,
                    sha256 = sha256
                )
            }
            val now = System.currentTimeMillis()
            dbMutex.withLock {
                db.addFile(
                    parentId,
                    VfsNode(
                        id = nodeId,
                        parentId = parentId,
                        kind = NodeKind.File,
                        name = name,
                        size = size,
                        mime = mime,
                        createdAt = now,
                        updatedAt = now,
                        storage = storage
                    ),
                    now
                )
                saveLocalLocked()
            }
            committed = true
            publish()
            schedulePush()
            finishTransfer(transferId, "done")
            scheduleRemoveTransfer(transferId)
        } catch (e: Throwable) {
            val canceled = e is OperationCanceled
            if (!committed && uploadedIds.isNotEmpty()) {
                runCatching { deleteMessages(uploadedIds.toList()) }
                    .onFailure { Log.w(TAG, "No se pudieron limpiar las partes subidas", it) }
            }
            if (canceled) {
                Log.i(TAG, "Subida cancelada: $name")
                finishTransfer(transferId, "cancelled")
            } else {
                Log.w(TAG, "Error subiendo $name", e)
                finishTransfer(transferId, "error", e.message ?: "Error de subida")
                reportError("No se pudo subir «$name»: ${e.message ?: "error"}")
            }
            scheduleRemoveTransfer(transferId)
        } finally {
            source.parentFile?.deleteRecursively()
        }
    }

    private fun sizeLabel(progress: Float, size: Long): String {
        val done = (progress * size).toLong()
        return "${formatSize(done)} / ${formatSize(size)}"
    }

    // ------------------------------------------------------------ descargas

    suspend fun openFile(nodeId: String): Result<File> {
        val node = dbMutex.withLock { db.node(nodeId) }
            ?: return Result.failure(IllegalStateException("Elemento no encontrado"))
        val transferId = "dl-${UUID.randomUUID()}"
        setTransfer(TransferItem(transferId, node.name, "download", 0f, "downloading", "Iniciando…"))
        return try {
            val file = resolveFile(node, transferId, { isCanceled(transferId) })
            finishTransfer(transferId, "done")
            scheduleRemoveTransfer(transferId)
            Result.success(file)
        } catch (e: Throwable) {
            if (e is OperationCanceled) {
                finishTransfer(transferId, "cancelled")
            } else {
                finishTransfer(transferId, "error", e.message ?: "Error de descarga")
                reportError("No se pudo abrir «${node.name}»: ${e.message ?: "error"}")
            }
            scheduleRemoveTransfer(transferId)
            Result.failure(e)
        }
    }

    suspend fun saveToDownloads(ids: Set<String>): Result<Int> {
        return runCatching {
            val snapshot = dbMutex.withLock { db.nodes.toList() }
            val targets = ArrayList<Triple<VfsNode, String, String>>() // nodo, carpeta relativa, ruta rel
            fun walk(node: VfsNode, dir: String) {
                if (node.kind == NodeKind.Folder) {
                    val next = if (dir.isEmpty()) node.name else "$dir/${node.name}"
                    for (child in snapshot.filter { it.parentId == node.id && !it.trashed }) {
                        walk(child, next)
                    }
                } else {
                    targets.add(Triple(node, dir, if (dir.isEmpty()) node.name else "$dir/${node.name}"))
                }
            }
            for (id in ids) {
                val node = snapshot.firstOrNull { it.id == id } ?: continue
                if (node.trashed) continue
                if (node.kind == NodeKind.Folder) {
                    for (child in snapshot.filter { it.parentId == node.id && !it.trashed }) {
                        walk(child, node.name)
                    }
                } else {
                    targets.add(Triple(node, "", node.name))
                }
            }
            var saved = 0
            var canceledCount = 0
            for ((node, dir, rel) in targets) {
                val transferId = "save-${UUID.randomUUID()}"
                setTransfer(TransferItem(transferId, node.name, "download", 0f, "downloading", "Iniciando…"))
                try {
                    val file = resolveFile(node, transferId, { isCanceled(transferId) })
                    saveIntoDownloads(file, node.name, dir, node.mime)
                    saved++
                    finishTransfer(transferId, "done")
                    scheduleRemoveTransfer(transferId)
                } catch (e: Throwable) {
                    if (e is OperationCanceled) {
                        canceledCount++
                        finishTransfer(transferId, "cancelled")
                    } else {
                        finishTransfer(transferId, "error", e.message ?: "Error")
                        Log.w(TAG, "No se pudo guardar $rel", e)
                    }
                    scheduleRemoveTransfer(transferId)
                }
            }
            if (saved > 0) {
                reportMessage("Guardado en Descargas/TGPlusDrive ($saved archivo${if (saved == 1) "" else "s"})")
            } else if (targets.isNotEmpty() && canceledCount == targets.size) {
                reportMessage("Descarga cancelada")
            } else {
                reportError("No se pudo guardar ningún archivo")
            }
            saved
        }
    }

    /** Copia local con el nombre real (para abrir PDF/documentos con otra app). */
    suspend fun materializeNamed(nodeId: String): Result<File> = runCatching {
        val node = dbMutex.withLock { db.node(nodeId) } ?: throw IllegalStateException("Elemento no encontrado")
        val dir = File(context.cacheDir, "open/${node.id}").apply { mkdirs() }
        val dest = File(dir, sanitizeName(node.name))
        if (dest.exists() && (node.size <= 0 || dest.length() == node.size)) return@runCatching dest
        val source = openFile(nodeId).getOrThrow()
        source.inputStream().use { input -> dest.outputStream().use { output -> input.copyTo(output) } }
        dest
    }

    private suspend fun resolveFile(
        node: VfsNode,
        transferId: String,
        isCanceled: () -> Boolean
    ): File {
        val storage = node.storage
            ?: throw IllegalStateException("Este archivo no está en Telegram")
        if (storage.provider != "telegram") throw IllegalStateException("Proveedor no soportado")
        val parts = storage.parts
        if (parts.size > 1) {
            val dest = File(context.cacheDir, "files/${node.id}/${sanitizeName(node.name)}")
            if (dest.exists() && node.size > 0 && dest.length() == node.size) return dest
            dest.parentFile?.mkdirs()
            if (dest.exists()) dest.delete()
            val total = parts.sumOf { it.size }.takeIf { it > 0 } ?: node.size.coerceAtLeast(1)
            var done = 0L
            try {
                RandomAccessFile(dest, "rw").use { raf ->
                    raf.setLength(total)
                    val ordered = parts.sortedBy { it.offset }
                    for ((index, part) in ordered.withIndex()) {
                        val temp = downloadMessageFile(part.messageId, { downloaded, _ ->
                            val fraction = ((done + downloaded).toFloat() / total.toFloat()).coerceIn(0f, 1f)
                            setTransfer(
                                TransferItem(
                                    transferId,
                                    node.name,
                                    "download",
                                    fraction,
                                    "downloading",
                                    "Parte ${index + 1}/${ordered.size} · ${sizeLabel(fraction, total)}"
                                )
                            )
                        }, isCanceled)
                        raf.seek(part.offset)
                        temp.inputStream().use { input ->
                            val buffer = ByteArray(1024 * 1024)
                            var left = part.size
                            while (left > 0) {
                                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                                if (read <= 0) break
                                raf.write(buffer, 0, read)
                                left -= read
                            }
                        }
                        done += part.size
                    }
                }
            } catch (e: Throwable) {
                dest.delete()
                throw e
            }
            return dest
        }
        val messageId = parts.firstOrNull()?.messageId ?: storage.messageId
            ?: throw IllegalStateException("Archivo sin mensaje en Telegram")
        return downloadMessageFile(messageId, { downloaded, total ->
            val size = total.takeIf { it > 0 } ?: node.size.coerceAtLeast(1)
            val fraction = if (size > 0) (downloaded.toFloat() / size.toFloat()).coerceIn(0f, 1f) else 0f
            setTransfer(
                TransferItem(
                    transferId,
                    node.name,
                    "download",
                    fraction,
                    "downloading",
                    sizeLabel(fraction, size)
                )
            )
        }, isCanceled)
    }

    private suspend fun downloadMessageFile(
        messageId: Long,
        onProgress: suspend (Long, Long) -> Unit,
        isCanceled: () -> Boolean
    ): File {
        val message = getMessage(messageId)
        val fileId = fileIdFromMessage(message)
        if (fileId == 0) throw IllegalStateException("El mensaje no tiene un archivo descargable")
        val initial = client.requestOrError(
            "downloadFile",
            mapOf(
                "file_id" to fileId,
                "priority" to 32,
                "offset" to 0,
                "limit" to 0,
                "synchronous" to false
            ),
            timeoutMs = 30_000
        )
        initial.getOrNull()?.optJSONObject("local")?.takeIf {
            it.optBoolean("is_downloading_completed")
        }?.optString("path")?.takeIf { it.isNotBlank() }?.let { return File(it) }
        var idleAttempts = 0
        val startedAt = System.currentTimeMillis()
        while (true) {
            if (isCanceled()) {
                runCatching {
                    client.request("cancelDownloadFile", mapOf("file_id" to fileId, "only_if_pending" to true), 10_000)
                }
                throw OperationCanceled()
            }
            val current = client.request("getFile", mapOf("file_id" to fileId), timeoutMs = 20_000)
                ?: throw IllegalStateException("Sin respuesta de Telegram")
            val local = current.optJSONObject("local")
            if (local?.optBoolean("is_downloading_completed") == true) {
                val path = local.optString("path")
                if (path.isBlank()) throw IllegalStateException("Telegram no devolvió la ruta del archivo")
                val size = current.optLong("size")
                onProgress(size, size)
                return File(path)
            }
            val downloaded = local?.optLong("downloaded_size") ?: 0L
            val size = current.optLong("size").takeIf { it > 0 } ?: downloaded
            onProgress(downloaded, size)
            val active = local?.optBoolean("is_downloading_active") == true
            if (!active) {
                idleAttempts++
                if (idleAttempts == 3) {
                    runCatching {
                        client.request(
                            "downloadFile",
                            mapOf(
                                "file_id" to fileId,
                                "priority" to 32,
                                "offset" to 0,
                                "limit" to 0,
                                "synchronous" to false
                            ),
                            15_000
                        )
                    }
                }
                if (idleAttempts > 40) throw IllegalStateException("La descarga no avanza")
            } else {
                idleAttempts = 0
            }
            if (System.currentTimeMillis() - startedAt > 3L * 60L * 60L * 1000L) {
                throw IllegalStateException("La descarga tardó demasiado")
            }
            delay(DOWNLOAD_POLL_MS)
        }
    }

    private suspend fun saveIntoDownloads(source: File, name: String, relDir: String, mime: String) {
        val resolver = context.contentResolver
        val relative = buildString {
            append(Environment.DIRECTORY_DOWNLOADS)
            append("/TGPlusDrive")
            if (relDir.isNotBlank()) append("/").append(relDir)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, sanitizeName(name))
                put(MediaStore.MediaColumns.MIME_TYPE, mime.ifBlank { guessMime(name) })
                put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = resolver.insert(collection, values)
                ?: throw IllegalStateException("No se pudo crear el archivo en Descargas")
            try {
                resolver.openOutputStream(uri)?.use { output ->
                    source.inputStream().use { input -> input.copyTo(output) }
                } ?: throw IllegalStateException("No se pudo escribir en Descargas")
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
        } else {
            val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: File(context.filesDir, "downloads")
            val dir = if (relDir.isBlank()) File(base, "TGPlusDrive") else File(File(base, "TGPlusDrive"), relDir)
            dir.mkdirs()
            val dest = File(dir, sanitizeName(name))
            source.inputStream().use { input -> dest.outputStream().use { output -> input.copyTo(output) } }
        }
    }

    // ------------------------------------------------------------ Telegram

    /** `messageId` es el id de servidor guardado en la VFS (TDLib usa id << 20). */
    private suspend fun getMessage(messageId: Long): JSONObject {
        val chatId = reader.savedMessagesChatId()
        val result = client.requestOrError(
            "getMessage",
            mapOf("chat_id" to chatId, "message_id" to (messageId shl 20)),
            timeoutMs = 30_000
        )
        return result.getOrElse { throw IllegalStateException("No se pudo leer el mensaje en Telegram: ${it.message}") }
    }

    /** Borra mensajes usando el id de servidor de la VFS. */
    private suspend fun deleteMessages(messageIds: List<Long>) {
        if (messageIds.isEmpty()) return
        deleteTdMessages(messageIds.distinct().map { it shl 20 })
    }

    /** Borra mensajes usando el id de TDLib (ya desplazado). */
    private suspend fun deleteTdMessages(messageIds: List<Long>) {
        if (messageIds.isEmpty()) return
        val chatId = reader.savedMessagesChatId()
        for (chunk in messageIds.distinct().chunked(100)) {
            client.requestOrError(
                "deleteMessages",
                mapOf("chat_id" to chatId, "message_ids" to chunk, "revoke" to true),
                timeoutMs = 30_000
            )
        }
    }

    private suspend fun renameInCaption(messageId: Long, newName: String) {
        val message = getMessage(messageId)
        val content = message.optJSONObject("content") ?: return
        val caption = captionTextOf(content) ?: return
        val match = Regex("^(TGPLUSDRIVE\\|[0-9a-fA-F-]{36}\\|)(.+)$").find(caption) ?: return
        val prefix = match.groupValues[1]
        val rest = match.groupValues[2]
        val partIndex = rest.indexOf("|PART|")
        val updated = if (partIndex >= 0) {
            prefix + newName + rest.substring(partIndex)
        } else {
            prefix + newName
        }
        if (updated == caption) return
        val chatId = reader.savedMessagesChatId()
        client.requestOrError(
            "editMessageCaption",
            mapOf(
                "chat_id" to chatId,
                "message_id" to (messageId shl 20),
                "reply_markup" to null,
                "caption" to mapOf(
                    "@type" to "formattedText",
                    "text" to updated,
                    "entities" to emptyList<Any>()
                ),
                "show_caption_above_media" to false
            ),
            timeoutMs = 30_000
        )
    }

    private suspend fun sendDocumentToSaved(
        file: File,
        caption: String,
        onProgress: suspend (Float) -> Unit,
        isCanceled: () -> Boolean
    ): SentMessage {
        val chatId = reader.savedMessagesChatId()
        val sendingId = sendingCounter.incrementAndGet().toInt()
        val buffered = ArrayList<JSONObject>()
        val done = CompletableDeferred<JSONObject>()
        var tempId = 0L
        var fileId = 0
        var lastProgress = -1f
        fun matches(update: JSONObject, id: Long): Boolean {
            if (update.optLong("old_message_id") == id) return true
            return update.optJSONObject("message")?.optLong("id") == id
        }
        val collector = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.collect { update ->
                when (update.optString("@type")) {
                    "updateFile" -> {
                        val f = update.optJSONObject("file") ?: return@collect
                        if (fileId != 0 && f.optInt("id") == fileId) {
                            val size = f.optLong("size").takeIf { it > 0 } ?: file.length()
                            val uploaded = f.optJSONObject("remote")?.optLong("uploaded_size") ?: 0L
                            if (size > 0 && uploaded >= 0) {
                                val p = (uploaded.toFloat() / size.toFloat()).coerceIn(0f, 1f)
                                if (p - lastProgress >= 0.005f || p >= 1f) {
                                    lastProgress = p
                                    onProgress(p)
                                }
                            }
                        }
                    }
                    "updateMessageSendSucceeded", "updateMessageSendFailed" -> {
                        if (tempId == 0L) {
                            synchronized(buffered) { buffered.add(update) }
                        } else if (matches(update, tempId)) {
                            done.complete(update)
                        }
                    }
                }
            }
        }
        try {
            if (isCanceled()) throw OperationCanceled()
            val params = mapOf(
                "chat_id" to chatId,
                "topic_id" to null,
                "reply_to" to null,
                "options" to mapOf(
                    "@type" to "messageSendOptions",
                    "suggested_post_info" to null,
                    "disable_notification" to true,
                    "from_background" to false,
                    "protect_content" to false,
                    "allow_paid_broadcast" to false,
                    "paid_message_star_count" to 0L,
                    "update_order_of_installed_sticker_sets" to false,
                    "scheduling_state" to null,
                    "effect_id" to 0L,
                    "sending_id" to sendingId,
                    "only_preview" to false
                ),
                "reply_markup" to null,
                "input_message_content" to mapOf(
                    "@type" to "inputMessageDocument",
                    "document" to mapOf(
                        "@type" to "inputDocument",
                        "document" to mapOf(
                            "@type" to "inputFileLocal",
                            "path" to file.absolutePath
                        ),
                        "thumbnail" to null,
                        "disable_content_type_detection" to true
                    ),
                    "caption" to mapOf(
                        "@type" to "formattedText",
                        "text" to caption,
                        "entities" to emptyList<Any>()
                    )
                )
            )
            val response = client.requestOrError("sendMessage", params, timeoutMs = 60_000)
            val message = response.getOrElse {
                throw IllegalStateException("Telegram rechazó la subida: ${it.message}")
            }
            tempId = message.optLong("id")
            fileId = fileIdFromMessage(message)
            val pending = synchronized(buffered) { buffered.toList() }
            for (u in pending) {
                if (matches(u, tempId)) done.complete(u)
            }
            if (isCanceled()) {
                runCatching { deleteTdMessages(listOf(tempId)) }
                throw OperationCanceled()
            }
            var terminal: JSONObject? = null
            val deadline = System.currentTimeMillis() + UPLOAD_TIMEOUT_MS
            while (terminal == null) {
                if (isCanceled()) {
                    runCatching { deleteTdMessages(listOf(tempId)) }
                    throw OperationCanceled()
                }
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0L) throw IllegalStateException("La subida tardó demasiado")
                terminal = withTimeoutOrNull(minOf(500L, remaining)) { done.await() }
            }
            if (terminal.optString("@type") == "updateMessageSendFailed") {
                val error = terminal.optJSONObject("error")?.optString("message") ?: "Error de Telegram"
                throw IllegalStateException(error)
            }
            onProgress(1f)
            val finalMessage = terminal.optJSONObject("message")
                ?: throw IllegalStateException("Telegram no confirmó el mensaje")
            val finalTdId = finalMessage.optLong("id").takeIf { it > 0 } ?: tempId
            if (isCanceled()) {
                runCatching { deleteTdMessages(listOf(finalTdId)) }
                throw OperationCanceled()
            }
            // En la VFS se guarda el id de servidor (como el PC), no el de TDLib.
            val finalId = finalTdId ushr 20
            val finalFileId = fileIdFromMessage(finalMessage).takeIf { it != 0 } ?: fileId
            return SentMessage(finalId, finalFileId.takeIf { it != 0 }?.toString())
        } finally {
            collector.cancel()
        }
    }

    private fun fileIdFromMessage(message: JSONObject): Int {
        val content = message.optJSONObject("content") ?: return 0
        return when (content.optString("@type")) {
            "messageDocument" ->
                content.optJSONObject("document")?.optJSONObject("document")?.optInt("id") ?: 0
            "messagePhoto" -> {
                val sizes = content.optJSONObject("photo")?.optJSONArray("sizes") ?: return 0
                var bestId = 0
                var bestArea = -1L
                for (i in 0 until sizes.length()) {
                    val size = sizes.optJSONObject(i) ?: continue
                    val area = size.optInt("width").toLong() * size.optInt("height").toLong()
                    if (area > bestArea) {
                        val id = size.optJSONObject("photo")?.optInt("id") ?: 0
                        if (id != 0) {
                            bestArea = area
                            bestId = id
                        }
                    }
                }
                bestId
            }
            "messageVideo" -> content.optJSONObject("video")?.optJSONObject("video")?.optInt("id") ?: 0
            "messageAudio" -> content.optJSONObject("audio")?.optJSONObject("audio")?.optInt("id") ?: 0
            "messageAnimation" -> content.optJSONObject("animation")?.optJSONObject("animation")?.optInt("id") ?: 0
            "messageVoiceNote" -> content.optJSONObject("voice_note")?.optJSONObject("voice")?.optInt("id") ?: 0
            else -> 0
        }
    }

    private fun captionTextOf(content: JSONObject): String? {
        content.optJSONObject("caption")?.optString("text")?.takeIf { it.isNotBlank() }?.let { return it }
        if (content.optString("@type") == "messageText") {
            content.optJSONObject("text")?.optString("text")?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return null
    }

    // ------------------------------------------------------------ utilidades

    private fun displayNameOf(uri: Uri): String? {
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) return cursor.getString(index)
                }
            }
        }
        val last = uri.lastPathSegment ?: return null
        return last.substringAfterLast('/')
    }

    private suspend fun setTransfer(item: TransferItem) {
        withContext(Dispatchers.Main) {
            if (item.status == "uploading" && item.progress > 0f) {
                val current = store.transfers.firstOrNull { it.id == item.id }
                if (current != null && item.progress < current.progress && current.status == "uploading") return@withContext
            }
            store.upsertTransfer(item)
        }
    }

    private suspend fun finishTransfer(id: String, status: String, error: String? = null) {
        withContext(Dispatchers.Main) { store.finishTransfer(id, status, error) }
    }

    private fun scheduleRemoveTransfer(id: String) {
        scope.launch {
            delay(2800)
            withContext(Dispatchers.Main) { store.removeTransfer(id) }
        }
    }

    private suspend fun reportMessage(message: String) {
        withContext(Dispatchers.Main) { store.emitMessage(message) }
    }

    private suspend fun reportError(message: String) {
        withContext(Dispatchers.Main) { store.emitMessage(message) }
    }

    companion object {
        private const val TAG = "TGPlusDrive"
    }
}
