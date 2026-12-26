package com.tgplusdrive.app.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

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
    val caption: String? = null
)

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
 * Los nodos que ve la interfaz.
 *
 * La lista viene del índice de Telegram (`TdIndexReader`); las marcas y la
 * papelera se aplican aquí mientras no exista la escritura del índice (fase
 * siguiente). `loading` y `error` son solo para la pantalla.
 */
class DriveStore {
    val nodes = mutableStateListOf<DriveNode>()

    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var accountName by mutableStateOf<String?>(null)

    fun replace(items: List<DriveNode>) {
        nodes.clear()
        nodes.addAll(items)
    }

    fun childrenOf(folderId: String?): List<DriveNode> = nodes.filter {
        it.parentId == folderId && !it.trashed
    }

    fun toggleStar(ids: Set<String>) {
        val anyUnstarred = nodes.any { it.id in ids && !it.starred }
        for (i in nodes.indices) {
            if (nodes[i].id in ids) nodes[i] = nodes[i].copy(starred = anyUnstarred)
        }
    }

    fun trash(ids: Set<String>) {
        for (i in nodes.indices) {
            if (nodes[i].id in ids) nodes[i] = nodes[i].copy(trashed = true)
        }
    }

    fun restore(ids: Set<String>) {
        for (i in nodes.indices) {
            if (nodes[i].id in ids) nodes[i] = nodes[i].copy(trashed = false)
        }
    }

    fun deleteForever(ids: Set<String>) {
        nodes.removeAll { it.id in ids }
    }

    fun rename(id: String, name: String) {
        for (i in nodes.indices) {
            if (nodes[i].id == id) nodes[i] = nodes[i].copy(name = name)
        }
    }
}
