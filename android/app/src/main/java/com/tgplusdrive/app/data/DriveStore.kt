package com.tgplusdrive.app.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableSharedFlow

enum class NodeKind { Folder, File }

enum class Category { Folder, Image, Video, Audio, Pdf, Archive, Sheet, Doc, Code, Other }

enum class BackupState { Synced, Paused, Off }

data class DriveNode(
    val id: String,
    val name: String,
    val kind: NodeKind,
    val parentId: String? = null,
    val size: Long = 0L,
    val parts: Int = 0,
    val starred: Boolean = false,
    val trashed: Boolean = false,
    val backup: BackupState? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val caption: String? = null,
    val mime: String = "",
    val backupFlag: Boolean = false,
    val backupToken: String? = null,
    val storage: StorageRef? = null
) {
    fun toVfs(): VfsNode = VfsNode(
        id = id,
        parentId = parentId,
        kind = kind,
        name = name,
        size = size,
        mime = mime,
        createdAt = createdAt,
        updatedAt = updatedAt,
        starred = starred,
        trashed = trashed,
        backup = backupFlag,
        backupToken = backupToken,
        caption = caption,
        storage = storage
    )
}

private val VIDEO_EXT = setOf("mp4", "m4v", "mkv", "avi", "mov", "webm", "wmv", "flv", "mpg", "mpeg", "3gp", "m2ts")
private val AUDIO_EXT = setOf("mp3", "wav", "flac", "ogg", "m4a", "m4b", "aac", "opus", "wma", "ac3", "mka")
private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "apng", "gif", "webp", "bmp", "svg", "heic", "heif", "avif", "tiff", "raw", "dng")
private val SHEET_EXT = setOf("xls", "xlsx", "csv", "tsv", "ods")
private val DOC_EXT = setOf("doc", "docx", "odt", "rtf", "ppt", "pptx", "txt", "md", "epub")
private val CODE_EXT = setOf("js", "ts", "tsx", "json", "html", "css", "py", "rs", "go", "java", "kt", "c", "cpp", "h", "sh", "xml", "yml", "yaml", "sql")
private val ARCHIVE_EXT = setOf("zip", "rar", "7z", "tar", "gz", "xz", "iso", "exe", "msi", "apk", "bin")

fun extOf(name: String): String {
    val dot = name.lastIndexOf('.')
    return if (dot >= 0) name.substring(dot + 1).lowercase() else ""
}

fun categoryOf(node: DriveNode): Category {
    if (node.kind == NodeKind.Folder) return Category.Folder
    val ext = extOf(node.name)
    return when {
        ext in VIDEO_EXT -> Category.Video
        ext in AUDIO_EXT -> Category.Audio
        ext in IMAGE_EXT -> Category.Image
        ext == "pdf" -> Category.Pdf
        ext in ARCHIVE_EXT -> Category.Archive
        ext in SHEET_EXT -> Category.Sheet
        ext in DOC_EXT -> Category.Doc
        ext in CODE_EXT -> Category.Code
        else -> Category.Other
    }
}

/** Fila del panel de transferencias (subidas y descargas). */
data class TransferItem(
    val id: String,
    val name: String,
    val kind: String,
    val progress: Float = 0f,
    val status: String = "uploading",
    val detail: String? = null,
    val error: String? = null
)

/** Fecha legible al estilo del PC: hoy, ayer o dd/mm/aaaa. */
fun formatDate(millis: Long): String {
    val days = (System.currentTimeMillis() - millis) / 86_400_000L
    return when {
        days <= 0 -> "Hoy"
        days == 1L -> "Ayer"
        else -> {
            val d = java.util.Calendar.getInstance().apply { timeInMillis = millis }
            "%02d/%02d/%04d".format(
                d.get(java.util.Calendar.DAY_OF_MONTH),
                d.get(java.util.Calendar.MONTH) + 1,
                d.get(java.util.Calendar.YEAR)
            )
        }
    }
}

fun formatSize(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024 && unit < units.size - 1) {
        value /= 1024
        unit++
    }
    return if (unit == 0) "${bytes} B" else "%.1f %s".format(value, units[unit])
}

/**
 * Estado visible de la unidad. La fuente de verdad es `DriveDb` dentro de
 * `TdDrive`; aquí se publica una copia para que Compose se redibuje.
 */
class DriveStore {
    val nodes = mutableStateListOf<DriveNode>()
    val transfers = mutableStateListOf<TransferItem>()

    var loading by mutableStateOf(false)
    var syncing by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var accountName by mutableStateOf<String?>(null)
    var premium by mutableStateOf(false)
    var backupEnabled by mutableStateOf(false)
    var backupPaused by mutableStateOf(false)
    var backupFolderName by mutableStateOf<String?>(null)
    var backupSourceValid by mutableStateOf(false)
    var backupSourceDir by mutableStateOf<String?>(null)
    var backupUploading by mutableStateOf(false)
    var backupFiles by mutableStateOf(0)
    var backupSkipped by mutableStateOf(0)
    var backupLastScanAt by mutableStateOf(0L)
    var backupLastError by mutableStateOf<String?>(null)

    /** Avisos breves (toasts) emitidos por la capa de datos. */
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 16)

    fun emitMessage(message: String) {
        messages.tryEmit(message)
    }

    fun upsertTransfer(item: TransferItem) {
        val index = transfers.indexOfFirst { it.id == item.id }
        if (index >= 0) transfers[index] = item else transfers.add(item)
    }

    fun finishTransfer(id: String, status: String, error: String? = null) {
        val index = transfers.indexOfFirst { it.id == id }
        if (index < 0) return
        val current = transfers[index]
        transfers[index] = current.copy(
            progress = if (status == "done") 1f else current.progress,
            status = status,
            error = error
        )
    }

    fun removeTransfer(id: String) {
        transfers.removeAll { it.id == id }
    }

    fun publish(db: DriveDb) {
        val backupState = when {
            !db.backupEnabled -> BackupState.Off
            backupPaused -> BackupState.Paused
            else -> BackupState.Synced
        }
        val currentNodes = db.nodes.map { node ->
            DriveNode(
                id = node.id,
                name = node.name,
                kind = node.kind,
                parentId = node.parentId,
                size = node.size,
                parts = node.storage?.parts?.size?.takeIf { it > 0 } ?: if (node.storage?.messageId != null) 1 else 0,
                starred = node.starred,
                trashed = node.trashed,
                backup = if (node.backup) backupState else null,
                createdAt = node.createdAt,
                updatedAt = node.updatedAt,
                caption = node.caption,
                mime = node.mime,
                backupFlag = node.backup,
                backupToken = node.backupToken,
                storage = node.storage
            )
        }
        nodes.clear()
        nodes.addAll(currentNodes)
        backupEnabled = db.backupEnabled
        backupFolderName = db.backup?.optString("folderName")?.takeIf { it.isNotBlank() }
        backupSourceDir = db.backup?.optString("sourceDir")?.takeIf { it.isNotBlank() }
        backupSkipped = db.backup?.optJSONObject("skipped")?.length() ?: 0
        backupFiles = db.nodes.count {
            it.kind == NodeKind.File && !it.trashed && db.relPathOf(it) != null
        }
        backupSourceValid = db.backup?.optString("sourceDir")?.isNotBlank() == true
        backupLastError = null
    }

    fun replace(items: List<DriveNode>) {
        nodes.clear()
        nodes.addAll(items)
    }

    fun clear() {
        nodes.clear()
        transfers.clear()
        loading = false
        syncing = false
        error = null
        premium = false
        backupEnabled = false
        backupPaused = false
        backupFolderName = null
        backupSourceValid = false
        backupSourceDir = null
        backupUploading = false
        backupFiles = 0
        backupSkipped = 0
        backupLastScanAt = 0L
        backupLastError = null
    }

    fun childrenOf(folderId: String?): List<DriveNode> = nodes.filter {
        it.parentId == folderId && !it.trashed
    }
}
