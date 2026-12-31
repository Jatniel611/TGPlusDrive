package com.tgplusdrive.app.telegram

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.DocumentsContract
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
import com.tgplusdrive.app.data.normalizeStoredMessageId
import com.tgplusdrive.app.data.sanitizeName
import com.tgplusdrive.app.work.BackgroundWork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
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
/** Restos de TDLib en `telegram/files`: nunca deben acumular GB al explorar. */
private const val TD_FILE_CACHE_MAX_AGE_MS = 60L * 60L * 1000L
private const val TD_FILE_CACHE_MAX_BYTES = 64L * 1024L * 1024L
private const val TD_FILE_CACHE_TARGET_BYTES = 32L * 1024L * 1024L
private const val TD_FILE_ACTIVE_GRACE_MS = 5L * 60L * 1000L
private const val CACHE_MAINTENANCE_INTERVAL_MS = 60L * 1000L
private const val SCAN_FALLBACK_INTERVAL_MS = 45L * 1000L
/** Copias para abrir PDF/documentos con otra app: acotadas para que no crezcan sin fin. */
private const val OPEN_CACHE_MAX_BYTES = 64L * 1024L * 1024L
private const val OPEN_CACHE_TARGET_BYTES = 32L * 1024L * 1024L
private const val OPEN_CACHE_ACTIVE_GRACE_MS = 2L * 60L * 1000L
/** Tope de bytes servidos por un stream temporal para extraer una miniatura de video. */
private const val THUMB_STREAM_MAX_BYTES = 24L * 1024L * 1024L

/**
 * Tamaño real en disco de un archivo. En Android los archivos parciales de
 * TDLib pueden ser dispersos (sparse): `File.length()` devuelve el tamaño
 * lógico (p. ej. 4 GB) aunque solo ocupen unos MB. `st_blocks` es lo que
 * cuenta el sistema de archivos.
 */
fun allocatedFileBytes(file: File): Long = runCatching {
    val stat = android.system.Os.stat(file.absolutePath)
    stat.st_blocks * 512L
}.getOrElse { file.length() }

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
    private val streams = MediaStreamServer(client) { fileIdForMessage(it) }
    private val thumbnails = ThumbnailLoader(
        context,
        client,
        reader,
        openVideoStream = { node -> registerThumbnailStream(node) },
        releaseVideoStream = { token -> streams.release(token) }
    )
    private val activeStreams = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile
    private var activeViewerNodeId: String? = null
    internal val backups: AndroidBackupManager by lazy { AndroidBackupManager(context, store, this) }
    @Volatile
    private var lastSyncAt = 0L
    @Volatile
    private var lastScanAt = 0L
    private val localFile = File(context.filesDir, "vfs.json")
    private var pushJob: Job? = null
    @Volatile
    private var premiumLoaded = false
    private var indexWatchJob: Job? = null
    private var maintenanceJob: Job? = null
    private val remoteSyncLock = Any()
    private var remoteSyncJob: Job? = null
    private var remoteSyncQueued = false
    private val ownIndexIds: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()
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
        // Limpieza de arranque y mantenimiento periódico: quita cachés viejas,
        // restos de TDLib y copias de PDF/documentos sin bloquear la interfaz.
        // Si hay un visor/stream activo no se poda para no borrar su archivo.
        startMaintenance()
    }

    private fun startMaintenance() {
        if (maintenanceJob?.isActive == true) return
        maintenanceJob = scope.launch {
            runCatching { thumbnails.maintenance() }
            runCatching { pruneTdlibFiles() }
            runCatching { pruneOpenCache() }
            while (isActive) {
                delay(CACHE_MAINTENANCE_INTERVAL_MS)
                if (activeViewerNodeId != null || activeStreams.isNotEmpty()) continue
                runCatching { thumbnails.maintenance() }
                runCatching { pruneTdlibFiles() }
                runCatching { pruneOpenCache() }
            }
        }
    }

    fun reset() {
        pushJob?.cancel()
        indexWatchJob?.cancel()
        indexWatchJob = null
        maintenanceJob?.cancel()
        maintenanceJob = null
        synchronized(remoteSyncLock) {
            remoteSyncQueued = false
            remoteSyncJob?.cancel()
            remoteSyncJob = null
        }
        ownIndexIds.clear()
        premiumLoaded = false
        reader.resetCache()
        thumbnails.clearFailures()
        streams.releaseAll()
        activeStreams.clear()
        activeViewerNodeId = null
        scope.coroutineContext[Job]?.cancelChildren()
        canceledTransfers.clear()
        synchronized(queueLock) {
            readQueueLocked().forEach { releaseUriPermission(it.sourceUri) }
            writeQueueLocked(emptyList())
        }
        runCatching { pendingDir.deleteRecursively() }
        backups.resetLocalState()
        db.replaceWith(DriveDb())
        db.indexMessageId = null
        db.dirty = false
        runCatching { localFile.delete() }
    }

    // ------------------------------------------------------------------ sync

    suspend fun loadInitial() {
        startMaintenance()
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
        // Igual que el PC: tras abrir la unidad, revisar en segundo plano los
        // archivos añadidos/borrados manualmente en Mensajes guardados.
        if (error == null) {
            scope.launch {
                delay(2_000)
                if (!syncMutex.tryLock()) return@launch
                try {
                    lastScanAt = System.currentTimeMillis()
                    runCatching { scanSavedAndReconcileLocked() }
                        .onSuccess { outcome ->
                            if (outcome.added > 0 || outcome.removed > 0) {
                                runCatching { pushNow() }
                                    .onFailure {
                                        Log.w(TAG, "No se pudo subir el índice tras el escaneo inicial: ${it.message}")
                                        schedulePush()
                                    }
                            }
                        }
                        .onFailure { Log.w(TAG, "El escaneo inicial falló: ${it.message}") }
                } finally {
                    syncMutex.unlock()
                }
            }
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
            runCatching {
                syncInternal(initial = false, manual = true)
                // El botón de sincronizar también escanea Mensajes guardados:
                // indexa archivos enviados directamente a Telegram y retira los
                // nodos cuyo mensaje se borró a mano.
                lastScanAt = System.currentTimeMillis()
                val outcome = scanSavedAndReconcileLocked()
                if (outcome.added > 0 || outcome.removed > 0) {
                    try {
                        pushNow()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Log.w(TAG, "No se pudo subir el índice tras el escaneo: ${e.message}")
                        schedulePush()
                    }
                }
            }
        }
        lastSyncAt = System.currentTimeMillis()
        val error = result.exceptionOrNull()?.message
        withContext(Dispatchers.Main) {
            store.loading = false
            store.syncing = false
            store.error = error
        }
    }

    private data class ScanOutcome(val added: Int, val removed: Int)

    private fun knownMessageIdsLocked(): MutableSet<Long> {
        val known = HashSet<Long>()
        for (node in db.nodes) {
            val storage = node.storage ?: continue
            if (storage.provider != "telegram") continue
            storage.messageId?.let { known.add(it) }
            storage.parts.forEach { known.add(it.messageId) }
        }
        return known
    }

    /** Añade el archivo escaneado a la VFS si su mensaje aún no está indexado. */
    private fun addScannedFileLocked(file: ScannedFile, known: MutableSet<Long>): Boolean {
        val primaryIds = if (file.parts.isNotEmpty()) {
            file.parts.map { it.messageId }
        } else {
            listOf(file.messageId)
        }
        if (primaryIds.all { it in known }) return false
        val nodeId = file.nodeId ?: UUID.randomUUID().toString()
        if (file.nodeId != null) {
            val deletedAt = db.tombstones[nodeId]
            if (deletedAt != null && (file.createdAt <= 0L || file.createdAt <= deletedAt)) {
                known.addAll(primaryIds)
                return false
            }
            if (db.node(nodeId) != null) {
                known.addAll(primaryIds)
                return false
            }
        }
        db.addFile(
            null,
            VfsNode(
                id = nodeId,
                parentId = null,
                kind = NodeKind.File,
                name = file.name,
                size = file.size,
                mime = file.mime,
                createdAt = file.createdAt,
                updatedAt = file.createdAt,
                caption = file.caption,
                storage = StorageRef(
                    provider = "telegram",
                    messageId = file.messageId,
                    fileId = file.fileId,
                    parts = file.parts.map {
                        StoragePart(it.messageId, it.fileId, it.size, it.offset)
                    },
                    partsComplete = if (file.parts.isNotEmpty()) file.partsComplete else null
                )
            ),
            now = file.createdAt
        )
        known.addAll(primaryIds)
        return true
    }

    /**
     * Escanea Mensajes guardados con el contrato del PC: crea nodos para los
     * archivos nuevos (respetando `TGPLUSDRIVE|<id>|<nombre>` y las partes) y,
     * si el historial se recorrió completo, retira con lápida los nodos cuyo
     * mensaje ya no existe. Nunca retira nada si una página falló o el
     * historial quedó truncado. Debe llamarse con `syncMutex` tomado.
     */
    private suspend fun scanSavedAndReconcileLocked(): ScanOutcome {
        val scan = reader.scanSavedMessages()
        var added = 0
        var removed = 0
        val orphanMessageIds = ArrayList<Long>()
        val now = System.currentTimeMillis()
        dbMutex.withLock {
            val known = knownMessageIdsLocked()
            for (file in scan.files) {
                val deletedAt = file.nodeId?.let { db.tombstones[it] }
                if (deletedAt != null && (file.createdAt <= 0L || file.createdAt <= deletedAt)) {
                    if (file.parts.isNotEmpty()) {
                        file.parts.forEach { orphanMessageIds.add(it.messageId) }
                    } else {
                        orphanMessageIds.add(file.messageId)
                    }
                }
                if (addScannedFileLocked(file, known)) added += 1
            }
            if (scan.complete) {
                val missing = ArrayList<String>()
                for (node in db.nodes) {
                    if (node.kind != NodeKind.File || node.trashed) continue
                    val storage = node.storage ?: continue
                    if (storage.provider != "telegram") continue
                    val ids = ArrayList<Long>()
                    storage.messageId?.let { ids.add(it) }
                    storage.parts.forEach { ids.add(it.messageId) }
                    if (ids.isEmpty()) continue
                    if (ids.any { it !in scan.seenMessageIds }) missing.add(node.id)
                }
                if (missing.isNotEmpty()) {
                    removed = db.deleteForever(missing.toSet(), now).size
                }
            }
            if (added > 0 || removed > 0) saveLocalLocked()
        }
        if (orphanMessageIds.isNotEmpty()) {
            // Mensajes de la propia app cuyo nodo ya tiene lápida pero cuyo
            // borrado en Telegram no llegó a completarse: limpiarlos de verdad.
            runCatching { deleteMessages(orphanMessageIds) }
        }
        if (added > 0 || removed > 0) publish()
        return ScanOutcome(added, removed)
    }

    /**
     * Sincronización silenciosa (al volver a la app y cada cierto tiempo):
     * trae lo que haya publicado el PC y sube cambios locales pendientes sin
     * mostrar pantalla de carga ni pisar el mensaje de error de la UI.
     */
    suspend fun syncQuietly(force: Boolean = false) {
        if (!force && System.currentTimeMillis() - lastSyncAt < 5_000) return
        if (force) {
            syncMutex.withLock { runQuietSync(force) }
            return
        }
        if (!syncMutex.tryLock()) return
        try {
            runQuietSync(false)
        } finally {
            syncMutex.unlock()
        }
    }

    private suspend fun runQuietSync(force: Boolean) {
        withContext(Dispatchers.Main) { store.syncing = true }
        try {
            val result = runCatching {
                syncInternal(initial = false, manual = false)
                // Respaldo periódico (y al volver a la app): si Telegram perdió
                // algún aviso de borrado o se envió un archivo directo desde la
                // app de Telegram, se reconcilia/escanea como mucho cada ~1 min.
                val now = System.currentTimeMillis()
                if (!force && now - lastScanAt >= SCAN_FALLBACK_INTERVAL_MS) {
                    lastScanAt = now
                    val outcome = scanSavedAndReconcileLocked()
                    if (outcome.added > 0 || outcome.removed > 0) {
                        try {
                            pushNow()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            Log.w(TAG, "No se pudo subir el índice tras el escaneo periódico: ${e.message}")
                            schedulePush()
                        }
                    }
                }
            }
            lastSyncAt = System.currentTimeMillis()
            result.onFailure { Log.w(TAG, "Sincronización automática falló: ${it.message}") }
        } finally {
            withContext(Dispatchers.Main) { store.syncing = false }
        }
    }

    private suspend fun <T> safeCall(block: suspend () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }

    private suspend fun ensureAccountInfo() {
        if (premiumLoaded) return
        client.request("getMe")?.let { me ->
            val premium = me.optBoolean("premium")
            withContext(Dispatchers.Main) { store.premium = premium }
            premiumLoaded = true
        }
    }

    /**
     * Escucha los índices nuevos que publica el otro dispositivo para traerlos
     * al instante (sin esperar al bucle de 30 s ni a reabrir la app) y los
     * borrados de mensajes de Mensajes guardados (hechos desde la app de
     * Telegram) para retirar el nodo con lápida en segundos.
     */
    fun startIndexWatcher() {
        if (indexWatchJob?.isActive == true) return
        indexWatchJob = scope.launch {
            client.updates.collect { update ->
                val type = update.optString("@type")
                if (
                    type != "updateDeleteMessages" &&
                    type != "updateNewMessage" &&
                    type != "updateNewChannelMessage"
                ) return@collect
                val chatId = try {
                    reader.savedMessagesChatId()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    return@collect
                }
                if (type == "updateDeleteMessages") {
                    if (update.optLong("chat_id") != chatId) return@collect
                    val rawIds = update.optJSONArray("message_ids") ?: return@collect
                    val serverIds = HashSet<Long>()
                    for (i in 0 until rawIds.length()) {
                        val id = normalizeStoredMessageId(rawIds.optLong(i))
                        if (id > 0) serverIds.add(id)
                    }
                    if (serverIds.isNotEmpty()) handleDeletedMessages(serverIds)
                    return@collect
                }
                val message = update.optJSONObject("message") ?: return@collect
                if (message.optLong("chat_id") != chatId) return@collect
                // Los mensajes propios aún enviándose no son de otro equipo.
                if (message.optJSONObject("sending_state") != null) return@collect
                if (!reader.isIndexMessage(message)) {
                    handleIncomingSavedMessage(message)
                    return@collect
                }
                val serverId = reader.serverIdOf(message)
                if (serverId in ownIndexIds) return@collect
                if (dbMutex.withLock { db.indexMessageId == serverId }) return@collect
                scheduleRemotePull()
            }
        }
    }

    /**
     * Un archivo enviado manualmente a Mensajes guardados desde la app de
     * Telegram llega como `updateNewMessage`: se añade al instante sin esperar
     * al escaneo periódico. Los archivos subidos por la propia app (caption
     * `TGPLUSDRIVE|...`), el índice y la herramienta se ignoran: ya llegan por
     * su propio flujo o por el índice compartido.
     */
    private suspend fun handleIncomingSavedMessage(message: JSONObject) {
        val content = message.optJSONObject("content") ?: return
        val caption = content.optJSONObject("caption")?.optString("text").orEmpty().trimStart()
        if (caption.startsWith("TGPLUSDRIVE")) return
        if (caption.startsWith(TdIndexReader.INDEX_CAPTION)) return
        val file = reader.scannedFileFromMessage(message) ?: return
        var added = false
        dbMutex.withLock {
            val known = knownMessageIdsLocked()
            added = addScannedFileLocked(file, known)
            if (added) saveLocalLocked()
        }
        if (added) {
            publish()
            schedulePush()
        }
    }

    /**
     * Retira con lápida los nodos cuyo mensaje (o parte de un archivo dividido)
     * acaba de borrarse en Mensajes guardados. Si el nodo ya no existe (borrado
     * desde la propia app) no hace nada.
     */
    private suspend fun handleDeletedMessages(serverIds: Set<Long>) {
        if (serverIds.isEmpty()) return
        val removedNodes = dbMutex.withLock {
            val matching = ArrayList<String>()
            for (node in db.nodes) {
                if (node.kind != NodeKind.File || node.trashed) continue
                val storage = node.storage ?: continue
                if (storage.provider != "telegram") continue
                val mainHit = storage.messageId?.let { it in serverIds } == true
                val partHit = storage.parts.any { it.messageId in serverIds }
                if (mainHit || partHit) matching.add(node.id)
            }
            if (matching.isEmpty()) {
                emptyList()
            } else {
                val removed = db.deleteForever(matching.toSet())
                if (removed.isNotEmpty()) saveLocalLocked()
                removed
            }
        }
        if (removedNodes.isNotEmpty()) {
            publish()
            schedulePush()
        }
    }

    private fun scheduleRemotePull(delayMs: Long = 400) {
        synchronized(remoteSyncLock) {
            if (remoteSyncJob?.isActive == true) {
                remoteSyncQueued = true
                return
            }
            remoteSyncJob = scope.launch {
                try {
                    delay(delayMs)
                    syncQuietly(force = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "Sincronización por índice remoto falló: ${e.message}")
                } finally {
                    var again = false
                    synchronized(remoteSyncLock) {
                        remoteSyncJob = null
                        if (remoteSyncQueued) {
                            remoteSyncQueued = false
                            again = true
                        }
                    }
                    if (again) scheduleRemotePull(150)
                }
            }
        }
    }

    private suspend fun syncInternal(initial: Boolean, manual: Boolean) {
        // Datos de la cuenta (premium cambia el límite de subida).
        ensureAccountInfo()
        val messages = safeCall { reader.listIndexMessages() }
        val latestId = messages
            ?.mapNotNull { reader.serverIdOf(it).takeIf { id -> id > 0 } }
            ?.maxOrNull() ?: 0L
        val (localId, localDirty, localEmpty) = dbMutex.withLock {
            Triple(db.indexMessageId, db.dirty, db.nodes.isEmpty())
        }
        if (latestId > 0L && latestId == localId) {
            if (localDirty) {
                // El remoto es la misma base que ya tenemos: solo publicar lo local.
                pushNow()
                publish()
                return
            }
            if (!localEmpty) {
                // Mismo índice y sin cambios locales: no hace falta descargarlo.
                val ids = messages.orEmpty().map { reader.serverIdOf(it) }.filter { it > 0 }
                cleanupIndexMessages(latestId, ids)
                publish()
                return
            }
        }
        val bundleResult = if (messages != null) {
            reader.loadIndexBundle(messages)
        } else {
            reader.loadIndexBundle()
        }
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
        db.mergeTombstones(remote.tombstones)
        val merged = LinkedHashMap<String, VfsNode>()
        for (node in remote.nodes) merged[node.id] = node
        for (node in db.nodes) {
            val other = merged[node.id]
            if (other == null || node.updatedAt >= other.updatedAt) merged[node.id] = node
        }
        val localBackup = db.backup
        db.nodes = merged.values.toMutableList()
        db.applyTombstones()
        db.backup = localBackup ?: remote.backup
        val localAndroid = db.androidBackup
        val remoteAndroid = remote.androidBackup
        db.androidBackup = when {
            localAndroid == null -> remoteAndroid?.let { JSONObject(it.toString()) }
            remoteAndroid == null -> localAndroid
            else -> {
                // Para enabled/folder/token gana el metadato con updatedAt más
                // reciente; los skipped de ambos lados se conservan.
                val localNewer = localAndroid.optLong("updatedAt", 0L) >=
                    remoteAndroid.optLong("updatedAt", 0L)
                val base = if (localNewer) localAndroid else remoteAndroid
                val other = if (localNewer) remoteAndroid else localAndroid
                JSONObject(base.toString()).apply {
                    val mergedSkipped = JSONObject()
                    other.optJSONObject("skipped")?.let { os ->
                        val keys = os.keys()
                        while (keys.hasNext()) {
                            val key = keys.next()
                            os.optJSONObject(key)?.let { mergedSkipped.put(key, it) }
                        }
                    }
                    base.optJSONObject("skipped")?.let { bs ->
                        val keys = bs.keys()
                        while (keys.hasNext()) {
                            val key = keys.next()
                            bs.optJSONObject(key)?.let { mergedSkipped.put(key, it) }
                        }
                    }
                    put("skipped", mergedSkipped)
                }
            }
        }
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
            delay(1000)
            try {
                pushNow()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "No se pudo sincronizar el índice: ${e.message}")
                withContext(Dispatchers.Main) {
                    store.emitMessage("No se pudo subir el índice: ${e.message}")
                }
            }
        }
    }

    private suspend fun pushNow() {
        pushMutex.withLock {
            var skipUpload = false
            var keepId: Long? = null
            val oldIds = ArrayList<Long>()
            val messages = safeCall { reader.listIndexMessages() }
            val latestId = messages
                ?.mapNotNull { reader.serverIdOf(it).takeIf { id -> id > 0 } }
                ?.maxOrNull() ?: 0L
            val localId = dbMutex.withLock { db.indexMessageId }
            if (latestId > 0L && latestId == localId) {
                // El remoto es el índice base que ya tenemos: no hace falta
                // descargarlo; si hay cambios locales se sube directamente.
                oldIds.addAll(messages.orEmpty().map { reader.serverIdOf(it) }.filter { it > 0 })
                dbMutex.withLock {
                    when {
                        db.nodes.isEmpty() && db.revision == 0L -> skipUpload = true
                        !db.dirty -> {
                            db.indexMessageId = latestId
                            saveLocalLocked()
                            skipUpload = true
                            keepId = latestId
                        }
                    }
                }
            } else {
                val bundle = safeCall {
                    if (messages != null) reader.loadIndexBundle(messages)
                    else reader.loadIndexBundle()
                }?.getOrNull()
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
            if (ownIndexIds.size > 50) ownIndexIds.clear()
            ownIndexIds.add(sent.messageId)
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

    private fun localCacheDirs(): List<File> = listOf(
        File(context.filesDir, "telegram/files"),
        File(context.cacheDir, "thumbs"),
        File(context.cacheDir, "files"),
        File(context.cacheDir, "open")
    )

    /** Tamaño de la caché local (TDLib + copias propias de miniaturas/visor). */
    fun localCacheBytes(): Long = localCacheDirs().sumOf { dirSize(it) }

    /**
     * Libera la caché local sin tocar Telegram. Conserva `cache/index` porque
     * TDLib guarda ahí la ruta del último índice subido.
     */
    suspend fun clearLocalCache(): Long {
        thumbnails.clearCache()
        withContext(Dispatchers.IO) {
            for (dir in localCacheDirs()) {
                runCatching { dir.listFiles()?.forEach { it.deleteRecursively() } }
                runCatching { dir.mkdirs() }
            }
        }
        return localCacheBytes()
    }

    private fun dirSize(dir: File): Long {
        var total = 0L
        runCatching {
            dir.listFiles()?.forEach { entry ->
                total += if (entry.isDirectory) dirSize(entry) else allocatedFileBytes(entry)
            }
        }
        return total
    }

    /**
     * Poda `telegram/files` (caché de TDLib). Lo normal es que cada archivo se
     * borre con `deleteFile` tras copiar la miniatura o cerrar el visor; esto
     * limpia restos de versiones anteriores o de procesos interrumpidos.
     */
    private fun pruneTdlibFiles() {
        val dir = File(context.filesDir, "telegram/files")
        if (!dir.exists()) return
        val files = ArrayList<File>()
        fun collect(current: File) {
            current.listFiles()?.forEach { entry ->
                if (entry.isDirectory) collect(entry) else if (entry.isFile) files.add(entry)
            }
        }
        runCatching { collect(dir) }
        if (files.isEmpty()) return
        val now = System.currentTimeMillis()
        var total = 0L
        val kept = ArrayList<File>(files.size)
        for (file in files) {
            val age = now - file.lastModified()
            if (age > TD_FILE_CACHE_MAX_AGE_MS) {
                runCatching { file.delete() }
            } else {
                total += allocatedFileBytes(file)
                kept.add(file)
            }
        }
        if (total > TD_FILE_CACHE_MAX_BYTES) {
            kept.sortBy { it.lastModified() }
            for (file in kept) {
                if (total <= TD_FILE_CACHE_TARGET_BYTES) break
                if (now - file.lastModified() < TD_FILE_ACTIVE_GRACE_MS) continue
                val len = allocatedFileBytes(file)
                if (runCatching { file.delete() }.getOrDefault(false)) total -= len
            }
        }
    }

    /**
     * Copias de PDF/documentos en `cache/open` (para abrirlos con otra app).
     * Se conservan mientras se usan, pero con un tope de disco y poda LRU.
     */
    private fun pruneOpenCache() {
        val dir = File(context.cacheDir, "open")
        if (!dir.exists()) return
        val files = ArrayList<File>()
        fun collect(current: File) {
            current.listFiles()?.forEach { entry ->
                if (entry.isDirectory) collect(entry) else if (entry.isFile) files.add(entry)
            }
        }
        runCatching { collect(dir) }
        if (files.isEmpty()) return
        val now = System.currentTimeMillis()
        var total = 0L
        val kept = ArrayList<File>(files.size)
        for (file in files) {
            if (now - file.lastModified() > TD_FILE_CACHE_MAX_AGE_MS) {
                runCatching { file.delete() }
            } else {
                total += allocatedFileBytes(file)
                kept.add(file)
            }
        }
        if (total > OPEN_CACHE_MAX_BYTES) {
            kept.sortBy { it.lastModified() }
            for (file in kept) {
                if (total <= OPEN_CACHE_TARGET_BYTES) break
                if (now - file.lastModified() < OPEN_CACHE_ACTIVE_GRACE_MS) continue
                val len = allocatedFileBytes(file)
                if (runCatching { file.delete() }.getOrDefault(false)) total -= len
            }
        }
    }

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

    /** true si TDLib confirma que el mensaje ya no existe en Saved Messages. */
    private fun isMissingMessageError(e: Throwable): Boolean {
        val message = (e.message ?: "").lowercase()
        return message.contains("message not found") ||
            message.contains("message can't be found") ||
            message.contains("message_id_invalid")
    }

    /**
     * Quita un nodo cuyo mensaje se borró manualmente en Telegram. Usa lápida
     * (deleteForever) para que el índice propague la desaparición al PC; no
     * intenta borrar en Telegram un mensaje que ya no está.
     */
    private suspend fun removeMissingNode(nodeId: String) {
        val removed = dbMutex.withLock {
            if (db.node(nodeId) == null) {
                emptyList<VfsNode>()
            } else {
                val list = db.deleteForever(setOf(nodeId))
                if (list.isNotEmpty()) saveLocalLocked()
                list
            }
        }
        if (removed.isNotEmpty()) {
            publish()
            schedulePush()
        }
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

    // ------------------------------------------------- respaldo del teléfono

    fun isAndroidBackupEnabled(): Boolean = backups.isEnabled()

    suspend fun configureAndroidBackup(uri: Uri): Result<String> = backups.configure(uri)

    suspend fun disableAndroidBackup() {
        backups.disable()
    }

    suspend fun pauseAndroidBackup() {
        backups.pause()
    }

    suspend fun resumeAndroidBackup() {
        backups.resume()
        BackgroundWork.schedulePeriodicBackup(context, true)
        BackgroundWork.schedule(context)
    }

    suspend fun runAndroidBackupNow() {
        backups.runNow()
    }

    suspend fun resetAndroidBackupSkipped() {
        backups.resetSkipped()
        BackgroundWork.schedule(context)
    }

    suspend fun runAndroidBackupIfEnabled() {
        backups.syncIfEnabled()
    }

    suspend fun maybeRunAndroidBackup() {
        backups.maybeAutoRun()
    }

    internal suspend fun <T> withBackupDb(block: (DriveDb) -> Pair<Boolean, T>): T {
        val (changed, result) = dbMutex.withLock {
            val out = block(db)
            if (out.first) saveLocalLocked()
            out
        }
        if (changed) {
            publish()
            schedulePush()
        }
        return result
    }

    internal suspend fun <T> readBackupDb(block: (DriveDb) -> T): T = dbMutex.withLock { block(db) }

    internal fun newBackupPendingDir(id: String): File =
        File(pendingDir, id).apply { mkdirs() }

    /** Sube un archivo temporal del respaldo con la misma cola persistente. */
    internal suspend fun uploadBackupFile(
        parentId: String?,
        tempFile: File,
        name: String,
        sha256: String,
        size: Long,
        transferId: String
    ): String? {
        val nodeId = UUID.randomUUID().toString()
        val item = UploadQueueItem(
            id = transferId,
            parentId = parentId,
            sourcePath = tempFile.absolutePath,
            name = sanitizeName(name),
            size = size,
            sha256 = sha256,
            nodeId = nodeId
        )
        enqueueItem(item)
        processUploadQueue()
        return if (dbMutex.withLock { db.node(nodeId) != null }) nodeId else null
    }

    /** Sube un archivo grande del respaldo desde su URI SAF, sin copiarlo entero. */
    internal suspend fun uploadBackupUri(
        parentId: String?,
        uri: Uri,
        name: String,
        sha256: String,
        size: Long,
        transferId: String
    ): String? {
        val nodeId = UUID.randomUUID().toString()
        val maxBytes = if (store.premium) 4L * 1024L * 1024L * 1024L else 2L * 1024L * 1024L * 1024L
        val item = UploadQueueItem(
            id = transferId,
            parentId = parentId,
            sourcePath = "",
            sourceUri = uri.toString(),
            name = sanitizeName(name),
            size = size,
            sha256 = sha256,
            nodeId = nodeId,
            split = size > splitThresholdBytes(maxBytes)
        )
        enqueueItem(item)
        processUploadQueue()
        return if (dbMutex.withLock { db.node(nodeId) != null }) nodeId else null
    }

    /** Elimina el nodo viejo de un archivo modificado sin marcarlo como omitido. */
    internal suspend fun deleteBackupOldNode(id: String) {
        val removed = dbMutex.withLock {
            val out = db.deleteForever(setOf(id))
            if (out.isNotEmpty()) saveLocalLocked()
            out
        }
        if (removed.isEmpty()) return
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
                    .onFailure { Log.w(TAG, "No se pudo borrar el archivo viejo del respaldo", it) }
            }
        }
    }

    // -------------------------------------------------------------- subidas

    /**
     * Cola persistente de subidas: el archivo se copia a `filesDir` para que
     * WorkManager pueda seguir subiéndolo aunque la app quede en segundo plano
     * o el proceso se reinicie. Las partes ya subidas se anotan para poder
     * limpiarlas/retomarlas si el proceso muere a mitad.
     */
    private data class UploadQueueItem(
        val id: String,
        val parentId: String?,
        val sourcePath: String,
        val name: String,
        val size: Long,
        val sha256: String,
        val nodeId: String,
        val uploadedIds: List<Long> = emptyList(),
        /** URI SAF original para archivos grandes que se leen por partes sin copiarlos enteros. */
        val sourceUri: String? = null,
        /** Decisión de dividir tomada al encolar; null en entradas antiguas (se calcula por tamaño). */
        val split: Boolean? = null,
        /** true mientras hay un envío en curso; si el proceso muere queda así para limpiar huérfanos. */
        val inFlight: Boolean = false,
        /** Nodo que se manda a la papelera cuando este envío se confirma (reemplazar desde el editor de PDF). */
        val replaceNodeId: String? = null
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("id", id)
            put("parentId", parentId ?: JSONObject.NULL)
            put("sourcePath", sourcePath)
            put("sourceUri", sourceUri ?: JSONObject.NULL)
            put("name", name)
            put("size", size)
            put("sha256", sha256)
            put("nodeId", nodeId)
            put("split", split ?: JSONObject.NULL)
            put("inFlight", inFlight)
            put("replaceNodeId", replaceNodeId ?: JSONObject.NULL)
            put("uploadedIds", JSONArray().apply { uploadedIds.forEach { put(it) } })
        }

        companion object {
            fun fromJson(obj: JSONObject): UploadQueueItem {
                val rawParent = obj.optString("parentId")
                val parent = if (obj.isNull("parentId") || rawParent.isBlank() || rawParent == "null") null else rawParent
                val rawUri = obj.optString("sourceUri")
                val sourceUri = if (obj.isNull("sourceUri") || rawUri.isBlank() || rawUri == "null") null else rawUri
                val rawReplace = obj.optString("replaceNodeId")
                val replaceNodeId = if (obj.isNull("replaceNodeId") || rawReplace.isBlank() || rawReplace == "null") null else rawReplace
                val split = if (obj.has("split") && !obj.isNull("split")) obj.optBoolean("split") else null
                val ids = ArrayList<Long>()
                obj.optJSONArray("uploadedIds")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val id = arr.optLong(i)
                        if (id > 0) ids.add(id)
                    }
                }
                return UploadQueueItem(
                    id = obj.optString("id"),
                    parentId = parent,
                    sourcePath = obj.optString("sourcePath"),
                    name = obj.optString("name"),
                    size = obj.optLong("size"),
                    sha256 = obj.optString("sha256"),
                    nodeId = obj.optString("nodeId"),
                    uploadedIds = ids,
                    sourceUri = sourceUri,
                    split = split,
                    inFlight = obj.optBoolean("inFlight", false),
                    replaceNodeId = replaceNodeId
                )
            }
        }
    }

    private val queueLock = Any()
    private val queueFile = File(context.filesDir, "upload_queue.json")
    private val pendingDir = File(context.filesDir, "pending_uploads")
    private val uploadProcessMutex = Mutex()

    private fun readQueueLocked(): MutableList<UploadQueueItem> {
        if (!queueFile.exists()) return ArrayList()
        return runCatching {
            val array = JSONArray(queueFile.readText(Charsets.UTF_8))
            val out = ArrayList<UploadQueueItem>()
            for (i in 0 until array.length()) {
                array.optJSONObject(i)?.let { out.add(UploadQueueItem.fromJson(it)) }
            }
            out
        }.getOrElse {
            Log.w(TAG, "La cola de subidas estaba corrupta", it)
            ArrayList()
        }
    }

    private fun writeQueueLocked(items: List<UploadQueueItem>) {
        runCatching {
            val tmp = File(queueFile.parentFile, "upload_queue.json.tmp")
            val array = JSONArray()
            items.forEach { array.put(it.toJson()) }
            tmp.writeText(array.toString(), Charsets.UTF_8)
            if (queueFile.exists()) queueFile.delete()
            if (!tmp.renameTo(queueFile)) {
                queueFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        }.onFailure { Log.w(TAG, "No se pudo guardar la cola de subidas", it) }
    }

    private fun enqueueItem(item: UploadQueueItem) {
        synchronized(queueLock) {
            val list = readQueueLocked()
            if (list.none { it.id == item.id }) list.add(item)
            writeQueueLocked(list)
        }
    }

    private fun removeQueueItem(id: String) {
        synchronized(queueLock) {
            val list = readQueueLocked()
            if (list.removeAll { it.id == id }) writeQueueLocked(list)
        }
    }

    private fun updateUploadedIds(id: String, ids: List<Long>) {
        synchronized(queueLock) {
            val list = readQueueLocked()
            val index = list.indexOfFirst { it.id == id }
            if (index >= 0) {
                list[index] = list[index].copy(uploadedIds = ids.toList())
                writeQueueLocked(list)
            }
        }
    }

    private fun setInFlight(id: String, value: Boolean) {
        synchronized(queueLock) {
            val list = readQueueLocked()
            val index = list.indexOfFirst { it.id == id }
            if (index >= 0 && list[index].inFlight != value) {
                list[index] = list[index].copy(inFlight = value)
                writeQueueLocked(list)
            }
        }
    }

    private fun peekQueueItem(): UploadQueueItem? = synchronized(queueLock) {
        readQueueLocked().firstOrNull()
    }

    fun hasPendingUploads(): Boolean = synchronized(queueLock) { readQueueLocked().isNotEmpty() }

    /** Reanuda la cola en cuanto la app vuelve a primer plano (sin esperar a WorkManager). */
    fun resumePendingUploads() {
        if (!hasPendingUploads()) return
        scope.launch { runCatching { processUploadQueue() } }
    }

    suspend fun uploadFile(parentId: String?, uri: Uri) {
        withContext(Dispatchers.IO) {
            val transferId = "up-${UUID.randomUUID()}"
            val rawName = displayNameOf(uri) ?: "archivo"
            try {
                queueUri(transferId, parentId, uri, rawName)
            } catch (e: Throwable) {
                Log.w(TAG, "Error preparando la subida", e)
                finishTransfer(transferId, "error", e.message ?: "Error de subida")
                reportError("No se pudo subir «$rawName»: ${e.message ?: "error"}")
                scheduleRemoveTransfer(transferId)
            }
        }
    }

    /** Añade el archivo elegido a la cola persistente. */
    private suspend fun queueUri(transferId: String, parentId: String?, uri: Uri, rawName: String) {
        val name = sanitizeName(rawName).ifBlank { "archivo" }
        setTransfer(TransferItem(transferId, name, "upload", 0f, "uploading", "Preparando…"))
        val maxBytes = if (store.premium) 4L * 1024L * 1024L * 1024L else 2L * 1024L * 1024L * 1024L
        val splitLimit = splitThresholdBytes(maxBytes)
        val knownSize = sizeOfUri(uri)
        val nodeId = UUID.randomUUID().toString()
        val item: UploadQueueItem
        if (knownSize > 0 && knownSize > splitLimit) {
            // Archivos grandes: no se copian enteros a filesDir (con poco espacio
            // libre fallaba con ENOSPC). Se guarda el URI con permiso persistente
            // y cada parte se extrae a un temporal del tamaño de la parte.
            persistReadPermission(uri)
            item = UploadQueueItem(
                id = transferId,
                parentId = parentId,
                sourcePath = "",
                sourceUri = uri.toString(),
                name = name,
                size = knownSize,
                sha256 = "",
                nodeId = nodeId,
                split = true
            )
        } else {
            val copied = copyUriToPersistent(transferId, uri, name, knownSize)
            item = UploadQueueItem(
                id = transferId,
                parentId = parentId,
                sourcePath = copied.file.absolutePath,
                name = copied.name,
                size = copied.size,
                sha256 = copied.sha256,
                nodeId = nodeId,
                split = copied.size > splitLimit
            )
        }
        enqueueItem(item)
        setTransfer(TransferItem(transferId, item.name, "upload", 0f, "uploading", "En cola…"))
        BackgroundWork.schedule(context)
        scope.launch { runCatching { processUploadQueue() } }
    }

    /**
     * Guarda una copia editada de un PDF (o una extracción de páginas) usando
     * la misma cola persistente de subidas. Si [replaceNodeId] no es null, el
     * nodo original se manda a la papelera cuando la subida termina bien; si
     * falla, el original queda intacto.
     */
    suspend fun savePdfUpload(
        sourceFile: File,
        name: String,
        parentId: String?,
        replaceNodeId: String? = null
    ): String = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || sourceFile.length() <= 0L) {
            throw IllegalStateException("El PDF editado está vacío")
        }
        val raw = sanitizeName(name).ifBlank { "documento.pdf" }
        val cleanName = if (raw.lowercase().endsWith(".pdf")) raw else "$raw.pdf"
        val transferId = "up-${UUID.randomUUID()}"
        val dir = File(pendingDir, transferId).apply { mkdirs() }
        val dest = File(dir, cleanName)
        val size = sourceFile.length()
        ensureFreeSpace(size)
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            sourceFile.inputStream().use { input ->
                dest.outputStream().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                    }
                }
            }
        } catch (e: Throwable) {
            runCatching { dir.deleteRecursively() }
            throw e
        }
        val maxBytes = if (store.premium) 4L * 1024L * 1024L * 1024L else 2L * 1024L * 1024L * 1024L
        val nodeId = UUID.randomUUID().toString()
        val item = UploadQueueItem(
            id = transferId,
            parentId = parentId,
            sourcePath = dest.absolutePath,
            name = cleanName,
            size = size,
            sha256 = digest.digest().joinToString("") { "%02x".format(it) },
            nodeId = nodeId,
            split = size > splitThresholdBytes(maxBytes),
            replaceNodeId = replaceNodeId
        )
        enqueueItem(item)
        setTransfer(TransferItem(transferId, cleanName, "upload", 0f, "uploading", "En cola…"))
        BackgroundWork.schedule(context)
        scope.launch {
            runCatching { processUploadQueue() }
            val done = dbMutex.withLock { db.node(nodeId) != null }
            if (done) {
                schedulePush()
                if (replaceNodeId != null) reportMessage("PDF reemplazado en TGPlusDrive")
                else reportMessage("Copia guardada en TGPlusDrive: $cleanName")
            }
        }
        transferId
    }

    suspend fun uploadTree(parentId: String?, items: List<UploadTreeItem>) {
        if (items.isEmpty()) return
        withContext(Dispatchers.IO) {
            val folderIds = HashMap<String, String>()
            var queued = 0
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
                        queueUri(transferId, targetParent, uri, name)
                        queued++
                    } catch (e: Throwable) {
                        Log.w(TAG, "Error preparando la subida de $path", e)
                        finishTransfer(transferId, "error", e.message ?: "Error de subida")
                        reportError("No se pudo subir «${path.substringAfterLast('/')}»: ${e.message ?: "error"}")
                        scheduleRemoveTransfer(transferId)
                    }
                }
            }
            if (queued > 0) BackgroundWork.schedule(context)
        }
    }

    private data class CopiedFile(val file: File, val name: String, val size: Long, val sha256: String)

    private fun sizeOfUri(uri: Uri): Long {
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (index >= 0 && !cursor.isNull(index)) {
                        val size = cursor.getLong(index)
                        if (size > 0) return size
                    }
                }
            }
        }
        runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                val length = afd.length
                if (length > 0) return length
            }
        }
        return -1L
    }

    private fun persistReadPermission(uri: Uri) {
        if (uri.scheme != "content") return
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.onFailure { Log.w(TAG, "No se pudo conservar el permiso del archivo", it) }
    }

    private fun releaseUriPermission(rawUri: String?) {
        val uri = rawUri?.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() } ?: return
        if (uri.scheme != "content") return
        runCatching {
            context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun ensureFreeSpace(needed: Long) {
        val available = runCatching { StatFs(context.filesDir.absolutePath).availableBytes }.getOrNull() ?: return
        val margin = 32L * 1024L * 1024L
        if (available < needed + margin) {
            throw IllegalStateException(
                "No hay suficiente espacio libre: se necesitan ${formatSize(needed)} y quedan ${formatSize(available)}"
            )
        }
    }

    private fun copyUriToPersistent(transferId: String, uri: Uri, name: String, expectedSize: Long = -1L): CopiedFile {
        val dir = File(pendingDir, transferId).apply { mkdirs() }
        val dest = File(dir, name)
        val digest = MessageDigest.getInstance("SHA-256")
        val resolver = context.contentResolver
        var size = 0L
        if (expectedSize > 0) ensureFreeSpace(expectedSize)
        try {
            val input = runCatching { resolver.openInputStream(uri) }.getOrNull()
                ?: throw IllegalStateException("No se pudo abrir el archivo original; puede que se haya movido o borrado")
            input.use { stream ->
                dest.outputStream().use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        val read = stream.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        size += read
                    }
                }
            }
        } catch (e: Throwable) {
            runCatching { dir.deleteRecursively() }
            throw e
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        return CopiedFile(dest, name, size, sha)
    }

    private fun copyStreamLimit(
        input: InputStream,
        length: Long,
        output: OutputStream,
        digest: MessageDigest?,
        isCanceled: () -> Boolean
    ) {
        val buffer = ByteArray(1024 * 1024)
        var left = length
        while (left > 0) {
            if (isCanceled()) throw OperationCanceled()
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
            if (read <= 0) throw IllegalStateException("El archivo original cambió durante la subida")
            output.write(buffer, 0, read)
            digest?.update(buffer, 0, read)
            left -= read
        }
    }

    private fun copyChunkFromFile(
        source: File,
        offset: Long,
        length: Long,
        dest: File,
        digest: MessageDigest?,
        isCanceled: () -> Boolean
    ) {
        FileInputStream(source).use { input ->
            input.channel.position(offset)
            dest.outputStream().use { output ->
                copyStreamLimit(input, length, output, digest, isCanceled)
            }
        }
    }

    private fun copyChunkFromUri(
        uri: Uri,
        offset: Long,
        length: Long,
        dest: File,
        digest: MessageDigest?,
        isCanceled: () -> Boolean
    ) {
        val resolver = context.contentResolver
        val afd = runCatching { resolver.openFileDescriptor(uri, "r") }.getOrNull()
        if (afd != null) {
            val stream = ParcelFileDescriptor.AutoCloseInputStream(afd)
            var canSeek = offset == 0L
            if (!canSeek) {
                canSeek = runCatching {
                    stream.channel.position(offset)
                    stream.channel.position() == offset
                }.getOrDefault(false)
            }
            if (canSeek) {
                stream.use { input ->
                    dest.outputStream().use { output ->
                        copyStreamLimit(input, length, output, digest, isCanceled)
                    }
                }
                return
            }
            stream.close()
        }
        // Proveedor sin búsqueda directa: se descarta leyendo hasta el offset.
        val input = runCatching { resolver.openInputStream(uri) }.getOrNull()
            ?: throw IllegalStateException("No se pudo abrir el archivo original; puede que se haya movido o borrado")
        input.use { stream ->
            var skip = offset
            val buffer = ByteArray(1024 * 1024)
            while (skip > 0) {
                if (isCanceled()) throw OperationCanceled()
                val skipped = stream.skip(skip)
                if (skipped > 0) {
                    skip -= skipped
                    continue
                }
                val read = stream.read(buffer, 0, minOf(buffer.size.toLong(), skip).toInt())
                if (read <= 0) throw IllegalStateException("El archivo original cambió durante la subida")
                skip -= read
            }
            dest.outputStream().use { output ->
                copyStreamLimit(stream, length, output, digest, isCanceled)
            }
        }
    }

    /** Procesa la cola persistente (lo llaman la app y el worker en segundo plano). */
    suspend fun processUploadQueue() {
        uploadProcessMutex.withLock {
            while (true) {
                val item = peekQueueItem() ?: break
                if (isCanceled(item.id)) {
                    removeQueueItem(item.id)
                    if (item.sourcePath.isNotBlank()) {
                        runCatching { File(item.sourcePath).parentFile?.deleteRecursively() }
                    }
                    runCatching { File(pendingDir, item.id).deleteRecursively() }
                    releaseUriPermission(item.sourceUri)
                    finishTransfer(item.id, "cancelled")
                    scheduleRemoveTransfer(item.id)
                    canceledTransfers.remove(item.id)
                    continue
                }
                processQueueItem(item)
            }
        }
    }

    private suspend fun processQueueItem(item: UploadQueueItem) {
        val sourceFile = item.sourcePath.takeIf { it.isNotBlank() }?.let { File(it) }
        val sourceUri = item.sourceUri?.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }
        // Si el proceso murió justo después de confirmar el nodo pero antes de
        // vaciar la cola, no se vuelve a subir: ya está en la VFS local.
        val existing = dbMutex.withLock { db.node(item.nodeId) }
        if (existing != null) {
            removeQueueItem(item.id)
            finishTransfer(item.id, "done")
            scheduleRemoveTransfer(item.id)
            runCatching { File(pendingDir, item.id).deleteRecursively() }
            releaseUriPermission(item.sourceUri)
            return
        }
        if (sourceUri == null && (sourceFile == null || !sourceFile.exists())) {
            removeQueueItem(item.id)
            releaseUriPermission(item.sourceUri)
            finishTransfer(item.id, "error", "El archivo temporal ya no existe")
            reportError("No se pudo subir «${item.name}»: el archivo ya no está disponible")
            scheduleRemoveTransfer(item.id)
            return
        }
        val uploadedIds = ArrayList<Long>()
        var committed = false
        var workingDir: File? = sourceFile?.parentFile
        try {
            if (item.uploadedIds.isNotEmpty()) {
                // Restos de un intento anterior interrumpido por cierre del proceso.
                runCatching { deleteMessages(item.uploadedIds) }
                updateUploadedIds(item.id, emptyList())
            }
            val staleTemp = sourceFile == null && File(pendingDir, item.id).exists()
            if (item.inFlight || item.uploadedIds.isNotEmpty() || staleTemp) {
                // TDLib puede reanudar un envío pendiente del proceso anterior y
                // dejar el mensaje ya enviado con el mismo caption; lo borramos
                // para no duplicar partes ni dejar huérfanos en Mensajes guardados.
                deleteOrphanUploadMessages(item.nodeId)
            }
            setInFlight(item.id, false)
            if (sourceFile == null) {
                // Restos de partes temporales de un intento anterior con el mismo id.
                runCatching { File(pendingDir, item.id).deleteRecursively() }
            }
            val mime = guessMime(item.name)
            setTransfer(TransferItem(item.id, item.name, "upload", 0f, "uploading", "Preparando…"))
            val maxBytes = if (store.premium) 4L * 1024L * 1024L * 1024L else 2L * 1024L * 1024L * 1024L
            val splitLimit = splitThresholdBytes(maxBytes)
            val partSize = partSafeBytes(maxBytes)
            val size = item.size
            val split = item.split ?: (size > splitLimit)
            var effectiveSha = item.sha256
            val storage: StorageRef
            if (!split) {
                val local = if (sourceFile != null && sourceFile.exists()) {
                    sourceFile
                } else {
                    val uri = sourceUri ?: throw IllegalStateException("El archivo ya no está disponible")
                    val copied = copyUriToPersistent(item.id, uri, item.name, size)
                    workingDir = copied.file.parentFile
                    if (effectiveSha.isBlank()) effectiveSha = copied.sha256
                    copied.file
                }
                val caption = "TGPLUSDRIVE|${item.nodeId}|${item.name}"
                setInFlight(item.id, true)
                val sent = sendDocumentToSaved(local, caption, { p ->
                    setTransfer(TransferItem(item.id, item.name, "upload", p, "uploading", sizeLabel(p, size)))
                }) { isCanceled(item.id) }
                uploadedIds.add(sent.messageId)
                updateUploadedIds(item.id, uploadedIds)
                setInFlight(item.id, false)
                if (isCanceled(item.id)) throw OperationCanceled()
                storage = StorageRef(
                    provider = "telegram",
                    messageId = sent.messageId,
                    fileId = sent.fileId,
                    sha256 = effectiveSha
                )
            } else {
                val totalParts = ((size + partSize - 1) / partSize).toInt()
                val parts = ArrayList<StoragePart>()
                val baseDir = workingDir ?: File(pendingDir, item.id).apply { mkdirs() }
                if (workingDir == null) workingDir = baseDir
                val chunkRoot = File(baseDir, "chunks-${UUID.randomUUID()}").apply { mkdirs() }
                val digest = if (effectiveSha.isBlank()) MessageDigest.getInstance("SHA-256") else null
                var doneBytes = 0L
                try {
                    for (index in 0 until totalParts) {
                        if (isCanceled(item.id)) throw OperationCanceled()
                        val offset = index.toLong() * partSize
                        val length = minOf(partSize, size - offset)
                        val chunkDir = File(chunkRoot, "p$index").apply { mkdirs() }
                        val chunk = File(chunkDir, partFileName(item.name, offset))
                        ensureFreeSpace(length)
                        setTransfer(
                            TransferItem(
                                item.id,
                                item.name,
                                "upload",
                                if (size > 0) (doneBytes.toFloat() / size.toFloat()).coerceIn(0f, 1f) else 0f,
                                "uploading",
                                "Preparando parte ${index + 1}/$totalParts…"
                            )
                        )
                        if (sourceUri != null && (sourceFile == null || !sourceFile.exists())) {
                            copyChunkFromUri(sourceUri, offset, length, chunk, digest) { isCanceled(item.id) }
                        } else {
                            val src = sourceFile ?: throw IllegalStateException("El archivo ya no está disponible")
                            copyChunkFromFile(src, offset, length, chunk, digest) { isCanceled(item.id) }
                        }
                        if (isCanceled(item.id)) throw OperationCanceled()
                        val caption = "TGPLUSDRIVE|${item.nodeId}|${item.name}|PART|$index|$totalParts|$offset|$length"
                        val completedBefore = doneBytes
                        setInFlight(item.id, true)
                        val sent = sendDocumentToSaved(chunk, caption, { p ->
                            val totalDone = completedBefore + (p * length).toLong()
                            val overall = if (size > 0) (totalDone.toFloat() / size.toFloat()).coerceIn(0f, 1f) else 0f
                            setTransfer(
                                TransferItem(
                                    item.id,
                                    item.name,
                                    "upload",
                                    overall,
                                    "uploading",
                                    "Parte ${index + 1}/$totalParts · ${sizeLabel(overall, size)}"
                                )
                            )
                        }) { isCanceled(item.id) }
                        chunk.delete()
                        chunkDir.delete()
                        uploadedIds.add(sent.messageId)
                        updateUploadedIds(item.id, uploadedIds)
                        setInFlight(item.id, false)
                        doneBytes += length
                        parts.add(StoragePart(sent.messageId, sent.fileId, length, offset))
                        setTransfer(
                            TransferItem(
                                item.id,
                                item.name,
                                "upload",
                                (doneBytes.toFloat() / size.toFloat()).coerceIn(0f, 1f),
                                "uploading",
                                "Parte ${index + 1}/$totalParts · ${sizeLabel(doneBytes.toFloat() / size.toFloat(), size)}"
                            )
                        )
                    }
                } finally {
                    runCatching { chunkRoot.deleteRecursively() }
                }
                if (isCanceled(item.id)) throw OperationCanceled()
                if (effectiveSha.isBlank()) {
                    effectiveSha = digest!!.digest().joinToString("") { "%02x".format(it) }
                }
                storage = StorageRef(
                    provider = "telegram",
                    messageId = parts.firstOrNull()?.messageId,
                    fileId = parts.firstOrNull()?.fileId,
                    parts = parts,
                    partsComplete = true,
                    sha256 = effectiveSha
                )
            }
            val now = System.currentTimeMillis()
            dbMutex.withLock {
                // En "reemplazar", el original va a la papelera justo antes de
                // añadir el nuevo para que `uniqueName` conserve el mismo nombre.
                item.replaceNodeId?.let { oldId ->
                    val old = db.node(oldId)
                    if (old != null && !old.trashed) db.trash(setOf(oldId), now)
                }
                val parent = item.parentId
                if (parent != null) {
                    val parentNode = db.node(parent)
                    if (parentNode == null || parentNode.kind != NodeKind.Folder) {
                        // La carpeta destino se borró mientras se subía: subir a la raíz.
                        db.addFile(
                            null,
                            VfsNode(
                                id = item.nodeId,
                                parentId = null,
                                kind = NodeKind.File,
                                name = item.name,
                                size = size,
                                mime = mime,
                                createdAt = now,
                                updatedAt = now,
                                storage = storage
                            ),
                            now
                        )
                        saveLocalLocked()
                        return@withLock
                    }
                }
                db.addFile(
                    item.parentId,
                    VfsNode(
                        id = item.nodeId,
                        parentId = item.parentId,
                        kind = NodeKind.File,
                        name = item.name,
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
            removeQueueItem(item.id)
            publish()
            finishTransfer(item.id, "done")
            scheduleRemoveTransfer(item.id)
            // TDLib guarda como ruta local del mensaje enviado el temporal de
            // pending_uploads; al borrarlo hay que soltar también ese estado
            // para que la próxima apertura lo descargue a su caché normal.
            val uploadedFileIds = buildList {
                storage.fileId?.toIntOrNull()?.let { add(it) }
                storage.parts.forEach { part -> part.fileId?.toIntOrNull()?.let { add(it) } }
            }.distinct()
            for (fileId in uploadedFileIds) {
                runCatching { deleteTdFile(fileId) }
            }
        } catch (e: Throwable) {
            val canceled = e is OperationCanceled
            if (!committed && uploadedIds.isNotEmpty()) {
                runCatching { deleteMessages(uploadedIds.toList()) }
                    .onFailure { Log.w(TAG, "No se pudieron limpiar las partes subidas", it) }
            }
            removeQueueItem(item.id)
            if (canceled) {
                Log.i(TAG, "Subida cancelada: ${item.name}")
                finishTransfer(item.id, "cancelled")
            } else {
                Log.w(TAG, "Error subiendo ${item.name}", e)
                finishTransfer(item.id, "error", e.message ?: "Error de subida")
                reportError("No se pudo subir «${item.name}»: ${e.message ?: "error"}")
            }
            scheduleRemoveTransfer(item.id)
        } finally {
            if (committed || !hasQueueItem(item.id)) {
                val dir = workingDir
                if (dir != null && dir.absolutePath.startsWith(pendingDir.absolutePath + File.separator)) {
                    runCatching { dir.deleteRecursively() }
                }
                releaseUriPermission(item.sourceUri)
            }
        }
    }

    private fun hasQueueItem(id: String): Boolean = synchronized(queueLock) {
        readQueueLocked().any { it.id == id }
    }

    /** Sube el índice ya mismo (el worker llama a esto antes de terminar). */
    suspend fun flushIndex() {
        runCatching { pushNow() }.onFailure { Log.w(TAG, "No se pudo subir el índice: ${it.message}") }
    }

    private fun sizeLabel(progress: Float, size: Long): String {
        val done = (progress * size).toLong()
        return "${formatSize(done)} / ${formatSize(size)}"
    }

    // ------------------------------------------------------------ streaming

    /**
     * Registra un archivo en el servidor HTTP local con Range para abrirlo en
     * libVLC sin descargarlo entero. Funciona con archivos de una o varias partes.
     */
    suspend fun openStream(nodeId: String): Result<StreamHandle> = runCatching {
        val node = dbMutex.withLock { db.node(nodeId) }
            ?: throw IllegalStateException("Elemento no encontrado")
        val handle = registerStreamHandle(node)
        activeStreams[handle.token] = node.id
        handle
    }

    /** Stream temporal para extraer un fotograma de miniatura; no marca el nodo como visor activo. */
    private suspend fun registerThumbnailStream(node: DriveNode): StreamHandle? {
        if (isNodeActive(node.id)) return null
        val vfs = dbMutex.withLock { db.node(node.id) } ?: return null
        // Tope de datos por miniatura: evita que un seek/algoritmo de VLC
        // arrastre decenas o cientos de MB del video solo por explorar la carpeta.
        return runCatching { registerStreamHandle(vfs, THUMB_STREAM_MAX_BYTES) }
            .onFailure { Log.w(TAG, "No se pudo abrir stream para miniatura: ${it.message}") }
            .getOrNull()
    }

    private fun registerStreamHandle(node: VfsNode, maxBytes: Long? = null): StreamHandle {
        val storage = node.storage
            ?: throw IllegalStateException("Este archivo no está en Telegram")
        if (storage.provider != "telegram") throw IllegalStateException("Proveedor no soportado")
        val parts = ArrayList<StreamPart>()
        if (storage.parts.isNotEmpty()) {
            for (part in storage.parts.sortedBy { it.offset }) {
                if (part.messageId <= 0 || part.size <= 0) {
                    throw IllegalStateException("Parte inválida para streaming")
                }
                parts.add(StreamPart(part.messageId, part.fileId, part.size, part.offset))
            }
        } else {
            val messageId = storage.messageId ?: storage.parts.firstOrNull()?.messageId
            if (messageId == null || messageId <= 0) {
                throw IllegalStateException("Archivo sin mensaje en Telegram")
            }
            val size = node.size
            if (size <= 0) throw IllegalStateException("Tamaño desconocido para streaming")
            parts.add(StreamPart(messageId, storage.fileId, size, 0))
        }
        return streams.register(
            nodeId = node.id,
            name = node.name,
            mime = node.mime.ifBlank { guessMime(node.name) },
            size = if (node.size > 0) node.size else parts.maxOf { it.offset + it.size },
            parts = parts,
            maxBytes = maxBytes
        ) ?: throw IllegalStateException("No se pudo iniciar el streaming")
    }

    fun releaseStream(token: String) {
        activeStreams.remove(token)
        streams.release(token)
    }

    /** Marca el nodo abierto en el visor para no borrar su caché mientras se usa. */
    fun setActiveViewer(nodeId: String?) {
        activeViewerNodeId = nodeId
    }

    private fun isNodeActive(nodeId: String): Boolean =
        activeViewerNodeId == nodeId || activeStreams.containsValue(nodeId)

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
                if (isMissingMessageError(e)) removeMissingNode(nodeId)
            }
            scheduleRemoveTransfer(transferId)
            Result.failure(e)
        }
    }

    private fun collectDownloadTargets(
        snapshot: List<VfsNode>,
        ids: Set<String>
    ): List<Triple<VfsNode, String, String>> {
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
        return targets
    }

    /** Lanza el guardado en segundo plano, desligado del ciclo de vida de la UI. */
    fun startSaveToFolder(ids: Set<String>, treeUri: Uri) {
        scope.launch { saveToFolder(ids, treeUri) }
    }

    suspend fun saveToDownloads(ids: Set<String>): Result<Int> = runCatching {
        withContext(Dispatchers.IO) {
            val snapshot = dbMutex.withLock { db.nodes.toList() }
            val targets = collectDownloadTargets(snapshot, ids)
            var saved = 0
            var canceledCount = 0
            for ((node, dir, rel) in targets) {
                val transferId = "save-${UUID.randomUUID()}"
                setTransfer(TransferItem(transferId, node.name, "download", 0f, "downloading", "Iniciando…"))
                try {
                    saveNodeToDownloads(node, dir, transferId, { isCanceled(transferId) })
                    saved++
                    finishTransfer(transferId, "done")
                    scheduleRemoveTransfer(transferId)
                    cleanupNodeCacheAfterSave(node)
                } catch (e: Throwable) {
                    if (e is OperationCanceled) {
                        canceledCount++
                        finishTransfer(transferId, "cancelled")
                    } else {
                        finishTransfer(transferId, "error", e.message ?: "Error")
                        Log.w(TAG, "No se pudo guardar $rel", e)
                        if (isMissingMessageError(e)) removeMissingNode(node.id)
                    }
                    scheduleRemoveTransfer(transferId)
                    cleanupNodeCacheAfterSave(node)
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

    /**
     * Guarda los nodos elegidos en la carpeta que el usuario selecciona con el
     * selector SAF de Android (árbol de documentos con permiso persistente).
     * Si se elige una carpeta de la VFS se recrea su estructura dentro del
     * destino; si es un archivo se escribe directamente en la carpeta elegida.
     *
     * El archivo se copia de Telegram al destino por ventanas parciales: nunca
     * se arma una copia completa en la caché de la app. Así un archivo grande
     * o dividido no necesita el doble de espacio libre y la caché queda vacía.
     */
    suspend fun saveToFolder(ids: Set<String>, treeUri: Uri): Result<Int> = runCatching {
        withContext(Dispatchers.IO) {
            val snapshot = dbMutex.withLock { db.nodes.toList() }
            val targets = collectDownloadTargets(snapshot, ids)
            if (targets.isEmpty()) throw IllegalStateException("No hay archivos para descargar")
            val resolver = context.contentResolver
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
                ?: throw IllegalStateException("Carpeta de destino inválida")
            val folderName = queryTreeDocumentName(resolver, rootDocUri) ?: "carpeta elegida"
            val dirCache = HashMap<String, Uri>()
            dirCache[""] = rootDocUri
            var saved = 0
            var canceledCount = 0
            for ((node, dir, rel) in targets) {
                val transferId = "save-${UUID.randomUUID()}"
                setTransfer(TransferItem(transferId, node.name, "download", 0f, "downloading", "Iniciando…"))
                try {
                    val parentUri = ensureTreeDirectory(resolver, treeUri, rootDocUri, dirCache, dir)
                    writeNodeToTree(
                        resolver,
                        treeUri,
                        parentUri,
                        node,
                        transferId,
                        { isCanceled(transferId) }
                    )
                    saved++
                    finishTransfer(transferId, "done")
                    scheduleRemoveTransfer(transferId)
                    cleanupNodeCacheAfterSave(node)
                } catch (e: Throwable) {
                    if (e is OperationCanceled) {
                        canceledCount++
                        finishTransfer(transferId, "cancelled")
                    } else {
                        finishTransfer(transferId, "error", e.message ?: "Error")
                        Log.w(TAG, "No se pudo guardar $rel", e)
                        if (isMissingMessageError(e)) removeMissingNode(node.id)
                    }
                    scheduleRemoveTransfer(transferId)
                    cleanupNodeCacheAfterSave(node)
                }
            }
            if (saved > 0) {
                reportMessage("Guardado en «$folderName» ($saved archivo${if (saved == 1) "" else "s"})")
            } else if (targets.isNotEmpty() && canceledCount == targets.size) {
                reportMessage("Descarga cancelada")
            } else {
                reportError("No se pudo guardar ningún archivo")
            }
            saved
        }
    }

    /** Borra restos de descargas anteriores (copias locales y archivos de TDLib). */
    private suspend fun cleanupNodeCacheAfterSave(node: VfsNode) {
        deleteLocalNodeDirs(node.id)
        if (!isNodeActive(node.id)) {
            runCatching { deleteTdFilesForNode(node) }
        }
    }

    private fun queryTreeDocumentName(resolver: ContentResolver, uri: Uri): String? = runCatching {
        resolver.query(
            uri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    private fun findTreeChild(
        resolver: ContentResolver,
        treeUri: Uri,
        parentDocId: String,
        displayName: String,
        directory: Boolean
    ): Uri? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        return runCatching {
            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                if (idCol < 0 || nameCol < 0 || mimeCol < 0) return@use null
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameCol) ?: continue
                    if (!name.equals(displayName, ignoreCase = true)) continue
                    val mime = cursor.getString(mimeCol).orEmpty()
                    val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                    if (isDir != directory) continue
                    val id = cursor.getString(idCol) ?: continue
                    return@use DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                }
                null
            }
        }.getOrNull()
    }

    private fun ensureTreeDirectory(
        resolver: ContentResolver,
        treeUri: Uri,
        rootUri: Uri,
        cache: MutableMap<String, Uri>,
        relDir: String
    ): Uri {
        if (relDir.isBlank()) return rootUri
        cache[relDir]?.let { return it }
        var current = rootUri
        var currentPath = ""
        for (segment in relDir.split('/').filter { it.isNotBlank() }) {
            currentPath = if (currentPath.isEmpty()) segment else "$currentPath/$segment"
            val cached = cache[currentPath]
            if (cached != null) {
                current = cached
                continue
            }
            val wanted = sanitizeName(segment)
            val parentDocId = DocumentsContract.getDocumentId(current)
            val dirUri = findTreeChild(resolver, treeUri, parentDocId, wanted, directory = true)
                ?: DocumentsContract.createDocument(
                    resolver,
                    current,
                    DocumentsContract.Document.MIME_TYPE_DIR,
                    wanted
                )
                ?: throw IllegalStateException("No se pudo crear la carpeta «$wanted»")
            cache[currentPath] = dirUri
            current = dirUri
        }
        return current
    }

    /**
     * Descarga el nodo directamente al documento SAF `parentUri/name`.
     *
     * Se escribe primero en un documento temporal y solo al terminar (y si el
     * tamaño coincide) se reemplaza el destino final. Así una descarga cortada
     * o sin espacio no deja un archivo a medias en la carpeta elegida y nunca
     * hace falta una copia completa en la caché de la app.
     */
    private suspend fun writeNodeToTree(
        resolver: ContentResolver,
        treeUri: Uri,
        parentUri: Uri,
        node: VfsNode,
        transferId: String,
        isCanceled: () -> Boolean
    ) {
        val name = sanitizeName(node.name)
        val mime = node.mime.ifBlank { guessMime(node.name) }
        val parentDocId = DocumentsContract.getDocumentId(parentUri)
        val existing = findTreeChild(resolver, treeUri, parentDocId, name, directory = false)
        val tempName = "$name.tgpd-tmp"
        findTreeChild(resolver, treeUri, parentDocId, tempName, directory = false)?.let {
            runCatching { DocumentsContract.deleteDocument(resolver, it) }
        }
        val tempUri = DocumentsContract.createDocument(resolver, parentUri, mime, tempName)
            ?: throw IllegalStateException("No se pudo crear «$name»")
        try {
            val output = runCatching { resolver.openOutputStream(tempUri, "wt") }.getOrNull()
                ?: runCatching { resolver.openOutputStream(tempUri, "w") }.getOrNull()
                ?: throw IllegalStateException("No se pudo escribir «$name»")
            val written: Long
            output.use { out ->
                written = streamNodeToOutput(node, transferId, out, isCanceled)
            }
            if (node.size > 0 && written != node.size) {
                throw IllegalStateException("La descarga quedó incompleta ($written de ${node.size} bytes)")
            }
            if (isCanceled()) throw OperationCanceled()
            if (existing != null) {
                val removed = runCatching { DocumentsContract.deleteDocument(resolver, existing) }.getOrDefault(false)
                if (!removed) throw IllegalStateException("No se pudo reemplazar «$name»")
            }
            val renamed = runCatching { DocumentsContract.renameDocument(resolver, tempUri, name) }.getOrNull()
            if (renamed == null) {
                // Algunos proveedores SAF no permiten renombrar: copia al
                // documento final (caso raro) y borra el temporal.
                val finalUri = DocumentsContract.createDocument(resolver, parentUri, mime, name)
                    ?: throw IllegalStateException("No se pudo crear «$name»")
                try {
                    val input = resolver.openInputStream(tempUri)
                        ?: throw IllegalStateException("No se pudo leer el archivo temporal")
                    val finalOutput = runCatching { resolver.openOutputStream(finalUri, "wt") }.getOrNull()
                        ?: resolver.openOutputStream(finalUri, "w")
                        ?: throw IllegalStateException("No se pudo escribir «$name»")
                    input.use { inp -> finalOutput.use { outp -> inp.copyTo(outp) } }
                } catch (e: Throwable) {
                    runCatching { DocumentsContract.deleteDocument(resolver, finalUri) }
                    throw e
                }
                runCatching { DocumentsContract.deleteDocument(resolver, tempUri) }
            }
        } catch (e: Throwable) {
            runCatching { DocumentsContract.deleteDocument(resolver, tempUri) }
            throw e
        }
    }

    private suspend fun saveNodeToDownloads(
        node: VfsNode,
        relDir: String,
        transferId: String,
        isCanceled: () -> Boolean
    ) {
        val name = sanitizeName(node.name)
        val mime = node.mime.ifBlank { guessMime(node.name) }
        val relative = buildString {
            append(Environment.DIRECTORY_DOWNLOADS)
            append("/TGPlusDrive")
            if (relDir.isNotBlank()) append("/").append(relDir)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = resolver.insert(collection, values)
                ?: throw IllegalStateException("No se pudo crear el archivo en Descargas")
            try {
                val output = resolver.openOutputStream(uri)
                    ?: throw IllegalStateException("No se pudo escribir en Descargas")
                output.use { out ->
                    streamNodeToOutput(node, transferId, out, isCanceled)
                }
                if (isCanceled()) throw OperationCanceled()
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
            val dest = File(dir, name)
            val tmp = File(dir, "$name.tgpd-tmp")
            try {
                val written = tmp.outputStream().use { out ->
                    streamNodeToOutput(node, transferId, out, isCanceled)
                }
                if (node.size > 0 && written != node.size) {
                    throw IllegalStateException("La descarga quedó incompleta")
                }
                if (isCanceled()) throw OperationCanceled()
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) {
                    tmp.inputStream().use { input -> dest.outputStream().use { output -> input.copyTo(output) } }
                    tmp.delete()
                }
            } catch (e: Throwable) {
                runCatching { tmp.delete() }
                throw e
            }
        }
    }

    /**
     * Copia el contenido completo de un nodo (una o varias partes) a `output`
     * usando ventanas parciales de TDLib (`downloadFile` con offset/limit).
     * Devuelve el total de bytes escritos. Cada parte se borra de la caché de
     * TDLib en cuanto se copia, incluso si la descarga se cancela o falla.
     */
    private suspend fun streamNodeToOutput(
        node: VfsNode,
        transferId: String,
        output: OutputStream,
        isCanceled: () -> Boolean
    ): Long {
        val storage = node.storage ?: throw IllegalStateException("Este archivo no está en Telegram")
        if (storage.provider != "telegram") throw IllegalStateException("Proveedor no soportado")
        data class PartInfo(val messageId: Long, val offset: Long, val size: Long)
        val ordered = storage.parts.sortedBy { it.offset }.map {
            PartInfo(it.messageId, it.offset, it.size)
        }
        val parts = if (ordered.isNotEmpty()) ordered else listOf(
            PartInfo(
                storage.messageId ?: throw IllegalStateException("Archivo sin mensaje en Telegram"),
                0L,
                node.size
            )
        )
        var processed = 0L
        var total = node.size.takeIf { it > 0 } ?: parts.sumOf { it.size }
        var lastFraction = -1f
        var lastReportAt = 0L
        for ((index, part) in parts.withIndex()) {
            if (isCanceled()) throw OperationCanceled()
            val message = getMessage(part.messageId)
            val fileId = fileIdFromMessage(message)
            if (fileId == 0) throw IllegalStateException("El mensaje no tiene un archivo descargable")
            val file = client.request("getFile", mapOf("file_id" to fileId), timeoutMs = 20_000)
                ?: throw IllegalStateException("Sin respuesta de Telegram")
            val partSize = file.optLong("size").takeIf { it > 0 } ?: part.size
            if (partSize <= 0) throw IllegalStateException("Tamaño desconocido para «${node.name}»")
            if (total <= 0) total = partSize
            val baseDone = processed
            try {
                streamMessageWindowed(
                    fileId = fileId,
                    partSize = partSize,
                    output = output,
                    isCanceled = isCanceled,
                    onProgress = { localPos ->
                        val done = baseDone + localPos
                        val fraction = if (total > 0) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                        val now = System.currentTimeMillis()
                        if (lastFraction < 0f || fraction - lastFraction >= 0.005f ||
                            now - lastReportAt >= 500L || fraction >= 1f
                        ) {
                            lastFraction = fraction
                            lastReportAt = now
                            val detail = if (parts.size > 1) {
                                "Parte ${index + 1}/${parts.size} · ${sizeLabel(fraction, total)}"
                            } else {
                                sizeLabel(fraction, total)
                            }
                            setTransfer(
                                TransferItem(
                                    transferId,
                                    node.name,
                                    "download",
                                    fraction,
                                    "downloading",
                                    detail
                                )
                            )
                        }
                    }
                )
            } finally {
                cancelAndDeleteTdFile(fileId)
            }
            processed = baseDone + partSize
        }
        return processed
    }

    /**
     * Pide a TDLib una ventana de [DIRECT_CHUNK_BYTES] desde la posición actual
     * y copia los bytes listos al `output` hasta completar la parte. TDLib
     * escribe la ventana en un archivo parcial del que se lee por offsets
     * absolutos (igual que `MediaStreamServer` para el reproductor).
     */
    private suspend fun streamMessageWindowed(
        fileId: Int,
        partSize: Long,
        output: OutputStream,
        isCanceled: () -> Boolean,
        onProgress: suspend (Long) -> Unit
    ) {
        var pos = 0L
        var windowOffset = -1L
        var windowLimit = 0L
        var windowIssuedAt = 0L
        var lastProgressAt = System.currentTimeMillis()
        while (pos < partSize) {
            if (isCanceled()) throw OperationCanceled()
            val now = System.currentTimeMillis()
            if (now - lastProgressAt > 180_000L) {
                throw IllegalStateException("La descarga no avanza")
            }
            val file = client.request("getFile", mapOf("file_id" to fileId), timeoutMs = 20_000)
                ?: throw IllegalStateException("Sin respuesta de Telegram")
            val local = file.optJSONObject("local")
            val path = local?.optString("path").orEmpty()
            val exists = path.isNotBlank() && File(path).exists()
            val completed = local?.optBoolean("is_downloading_completed") == true

            var wrote = 0
            if (exists && completed) {
                val want = minOf(DIRECT_READ_BYTES, partSize - pos).toInt()
                val bytes = readLocalFile(path, pos, want)
                if (bytes.isNotEmpty()) {
                    output.write(bytes)
                    pos += bytes.size
                    wrote = bytes.size
                }
            } else {
                val downloadOffset = local?.optLong("download_offset") ?: 0L
                val prefix = local?.optLong("downloaded_prefix_size") ?: 0L
                if (exists && downloadOffset <= pos && pos < downloadOffset + prefix) {
                    val availableEnd = minOf(partSize, downloadOffset + prefix)
                    val want = minOf(DIRECT_READ_BYTES, availableEnd - pos).toInt()
                    val bytes = readLocalFile(path, pos, want)
                    if (bytes.isNotEmpty()) {
                        output.write(bytes)
                        pos += bytes.size
                        wrote = bytes.size
                    }
                }
            }
            if (wrote > 0) {
                lastProgressAt = now
                onProgress(pos)
                if (windowOffset >= 0 && windowLimit > 0 &&
                    pos >= windowOffset + windowLimit && pos < partSize
                ) {
                    // Ventana copiada por completo: se borra el parcial de
                    // TDLib antes de pedir la siguiente, para que la caché
                    // nunca crezca hasta el tamaño de la parte completa.
                    cancelAndDeleteTdFile(fileId)
                    windowOffset = -1L
                    windowLimit = 0L
                    windowIssuedAt = 0L
                }
                continue
            }

            val downloadOffset = local?.optLong("download_offset") ?: 0L
            val prefix = local?.optLong("downloaded_prefix_size") ?: 0L
            if (!exists && (completed || prefix > 0)) {
                // Ruta local obsoleta (caché borrada o temporal de subida ya
                // eliminado): se descarta el estado de TDLib y se vuelve a
                // pedir la ventana actual.
                deleteTdFile(fileId)
                windowOffset = -1L
                windowLimit = 0L
                windowIssuedAt = now
                lastProgressAt = now
                val limit = minOf(DIRECT_CHUNK_BYTES, partSize - pos).coerceAtLeast(1L)
                runCatching {
                    client.request(
                        "downloadFile",
                        mapOf(
                            "file_id" to fileId,
                            "priority" to 32,
                            "offset" to pos,
                            "limit" to limit,
                            "synchronous" to false
                        ),
                        timeoutMs = 15_000
                    )
                }
                delay(DOWNLOAD_POLL_MS)
                continue
            }
            val active = local?.optBoolean("is_downloading_active") == true
            val insideWindow = windowOffset >= 0 &&
                pos >= windowOffset && pos < windowOffset + windowLimit
            val stalled = !active && now - windowIssuedAt >= 1_500L
            val expired = now - windowIssuedAt >= 60_000L
            if (!insideWindow || stalled || expired) {
                val limit = minOf(DIRECT_CHUNK_BYTES, partSize - pos).coerceAtLeast(1L)
                windowOffset = pos
                windowLimit = limit
                windowIssuedAt = now
                runCatching {
                    client.request(
                        "downloadFile",
                        mapOf(
                            "file_id" to fileId,
                            "priority" to 32,
                            "offset" to pos,
                            "limit" to limit,
                            "synchronous" to false
                        ),
                        timeoutMs = 15_000
                    )
                }
            }
            delay(DOWNLOAD_POLL_MS)
        }
    }

    private fun readLocalFile(path: String, offset: Long, length: Int): ByteArray {
        val file = File(path)
        if (!file.exists()) return ByteArray(0)
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                if (offset >= raf.length()) return@use ByteArray(0)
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
        }.getOrDefault(ByteArray(0))
    }

    private suspend fun cancelAndDeleteTdFile(fileId: Int) {
        runCatching {
            client.request(
                "cancelDownloadFile",
                mapOf("file_id" to fileId, "only_if_pending" to true),
                timeoutMs = 10_000
            )
        }
        deleteTdFile(fileId)
    }

    // ------------------------------------------------------- caché del visor

    /**
     * Borra la caché local de un archivo que se acaba de cerrar en el visor:
     * las copias propias (partes unidas / copias temporales) y el archivo que
     * TDLib descargó para reproducirlo, para que no llene el almacenamiento.
     */
    fun cleanupViewerCache(nodeId: String, keepOpen: Boolean = false) {
        scope.launch {
            try {
                deleteLocalNodeDirs(nodeId, keepOpen)
                val node = runCatching { dbMutex.withLock { db.node(nodeId) } }.getOrNull() ?: return@launch
                deleteTdFilesForNode(node)
                pruneOpenCache()
            } catch (e: Throwable) {
                Log.w(TAG, "No se pudo limpiar la caché del visor", e)
            }
        }
    }

    private suspend fun deleteNodeCacheAfterUse(node: VfsNode) {
        if (isNodeActive(node.id)) return
        deleteLocalNodeDirs(node.id)
        deleteTdFilesForNode(node)
    }

    private fun deleteLocalNodeDirs(nodeId: String, keepOpen: Boolean = false) {
        runCatching { File(context.cacheDir, "files/$nodeId").deleteRecursively() }
        if (!keepOpen) runCatching { File(context.cacheDir, "open/$nodeId").deleteRecursively() }
    }

    private suspend fun deleteTdFilesForNode(node: VfsNode) {
        val storage = node.storage ?: return
        val messageIds = if (storage.parts.isNotEmpty()) {
            storage.parts.map { it.messageId }
        } else {
            listOfNotNull(storage.messageId)
        }
        for (messageId in messageIds.distinct()) {
            val fileId = runCatching { fileIdForMessage(messageId) }.getOrNull() ?: 0
            if (fileId != 0) deleteTdFile(fileId)
        }
    }

    private suspend fun deleteTdFile(fileId: Int) {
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
            client.request(
                "deleteFile",
                mapOf("file_id" to fileId),
                timeoutMs = 10_000
            )
        }
        localPath?.let { runCatching { File(it).delete() } }
    }

    /** Copia local con el nombre real (para abrir PDF/documentos con otra app). */
    suspend fun materializeNamed(nodeId: String): Result<File> = runCatching {
        val node = dbMutex.withLock { db.node(nodeId) } ?: throw IllegalStateException("Elemento no encontrado")
        val dir = File(context.cacheDir, "open/${node.id}").apply { mkdirs() }
        val dest = File(dir, sanitizeName(node.name))
        if (dest.exists() && (node.size <= 0 || dest.length() == node.size)) return@runCatching dest
        val source = openFile(nodeId).getOrThrow()
        source.inputStream().use { input -> dest.outputStream().use { output -> input.copyTo(output) } }
        // La copia ya vive en cache/open: soltar el original de TDLib para no
        // duplicar el archivo (los PDF grandes llenaban `telegram/files`).
        deleteTdFilesForNode(node)
        pruneOpenCache()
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
        val initialLocal = initial.getOrNull()?.optJSONObject("local")
        val initialPath = initialLocal?.optString("path").orEmpty()
        if (initialLocal?.optBoolean("is_downloading_completed") == true &&
            initialPath.isNotBlank() && File(initialPath).exists()
        ) {
            return File(initialPath)
        }
        if (initialLocal?.optBoolean("is_downloading_completed") == true ||
            (initialPath.isNotBlank() && !File(initialPath).exists())
        ) {
            // Ruta local obsoleta (temporal de subida ya borrado): resetear.
            deleteTdFile(fileId)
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
                if (path.isNotBlank() && File(path).exists()) {
                    val size = current.optLong("size")
                    onProgress(size, size)
                    return File(path)
                }
                // TDLib cree que está completo pero el archivo no existe.
                deleteTdFile(fileId)
                idleAttempts = 0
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
                delay(DOWNLOAD_POLL_MS)
                continue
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

    // ------------------------------------------------------------ Telegram

    /** Resuelve el id de archivo de TDLib para el streaming (cacheado por sesión). */
    private suspend fun fileIdForMessage(messageId: Long): Int {
        val message = getMessage(messageId)
        return fileIdFromMessage(message)
    }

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

    /**
     * Borra mensajes huérfanos (pendientes, fallidos o ya enviados) de una
     * subida interrumpida con el mismo `nodeId`. TDLib reanuda envíos del
     * proceso anterior al arrancar; si no se limpian, quedan partes duplicadas
     * en Mensajes guardados al reintentar la cola.
     */
    private suspend fun deleteOrphanUploadMessages(nodeId: String) {
        val prefix = "TGPLUSDRIVE|$nodeId|"
        val chatId = reader.savedMessagesChatId()
        val ids = LinkedHashSet<Long>()
        fun collect(messages: JSONArray?) {
            if (messages == null) return
            for (i in 0 until messages.length()) {
                val message = messages.optJSONObject(i) ?: continue
                val content = message.optJSONObject("content") ?: continue
                val caption = captionTextOf(content) ?: continue
                if (caption.startsWith(prefix)) {
                    val id = message.optLong("id")
                    if (id != 0L) ids.add(id)
                }
            }
        }
        repeat(2) { pass ->
            val search = client.request(
                method = "searchChatMessages",
                params = mapOf(
                    "chat_id" to chatId,
                    "query" to prefix,
                    "from_message_id" to 0,
                    "offset" to 0,
                    "limit" to 100,
                    "filter" to mapOf("@type" to "searchMessagesFilterDocument")
                ),
                timeoutMs = 30_000
            )
            collect(search?.optJSONArray("messages"))
            val history = client.request(
                method = "getChatHistory",
                params = mapOf(
                    "chat_id" to chatId,
                    "from_message_id" to 0,
                    "offset" to 0,
                    "limit" to 100,
                    "only_local" to false
                ),
                timeoutMs = 30_000
            )
            collect(history?.optJSONArray("messages"))
            if (ids.isEmpty()) return
            runCatching { deleteTdMessages(ids.toList()) }
                .onFailure { Log.w(TAG, "No se pudieron borrar mensajes huérfanos de $nodeId", it) }
            ids.clear()
            if (pass == 0) delay(500)
        }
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
            var lastError: Throwable? = null
            for (attempt in 0 until 3) {
                try {
                    client.requestOrError(
                        "deleteMessages",
                        mapOf("chat_id" to chatId, "message_ids" to chunk, "revoke" to true),
                        timeoutMs = 30_000
                    )
                    lastError = null
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    lastError = e
                    if (attempt < 2) delay(600L * (attempt + 1))
                }
            }
            if (lastError != null) throw lastError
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
        /** Ventana de descarga directa a SAF (solo se guarda este trozo en caché). */
        private const val DIRECT_CHUNK_BYTES = 8L * 1024L * 1024L
        private const val DIRECT_READ_BYTES = 512L * 1024L
    }
}
