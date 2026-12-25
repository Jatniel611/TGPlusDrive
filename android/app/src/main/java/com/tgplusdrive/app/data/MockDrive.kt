package com.tgplusdrive.app.data

import androidx.compose.runtime.mutableStateListOf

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
    val updatedAt: Long = 0L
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
 * Datos de ejemplo para la primera entrega visual. Todavía no hay Telegram:
 * cuando entre TDLib, esta lista se cambia por el índice real sin tocar la UI.
 */
class MockDrive {
    val nodes = mutableStateListOf<DriveNode>()

    init {
        reset()
    }

    fun reset() {
        nodes.clear()
        val now = System.currentTimeMillis()
        val day = 86_400_000L
        nodes.addAll(
            listOf(
                DriveNode("f-docs", "Documentos", NodeKind.Folder, updatedAt = now - day),
                DriveNode("f-photos", "Fotos", NodeKind.Folder, updatedAt = now - 2 * day, starred = true),
                DriveNode("f-music", "Música", NodeKind.Folder, updatedAt = now - 3 * day),
                DriveNode("f-videos", "Videos", NodeKind.Folder, updatedAt = now - 4 * day),
                DriveNode("f-projects", "Proyectos", NodeKind.Folder, updatedAt = now - 6 * day),
                DriveNode("f-backup", "Respaldo del teléfono", NodeKind.Folder, updatedAt = now - 60_000, backup = BackupState.Synced),

                DriveNode("d-1", "informe-anual.pdf", NodeKind.File, parentId = "f-docs", size = 2_412_345, updatedAt = now - day),
                DriveNode("d-2", "presupuesto.xlsx", NodeKind.File, parentId = "f-docs", size = 880_120, starred = true, updatedAt = now - day),
                DriveNode("d-3", "notas-reunion.md", NodeKind.File, parentId = "f-docs", size = 12_340, updatedAt = now - 2 * day),
                DriveNode("d-4", "contrato.docx", NodeKind.File, parentId = "f-docs", size = 341_002, updatedAt = now - 5 * day),

                DriveNode("p-1", "foto-playa.jpg", NodeKind.File, parentId = "f-photos", size = 4_120_990, updatedAt = now - 2 * day),
                DriveNode("p-2", "atardecer.png", NodeKind.File, parentId = "f-photos", size = 1_902_331, starred = true, updatedAt = now - 2 * day),
                DriveNode("p-3", "captura.webp", NodeKind.File, parentId = "f-photos", size = 402_112, updatedAt = now - 3 * day),

                DriveNode("m-1", "cancion.m4a", NodeKind.File, parentId = "f-music", size = 8_402_112, updatedAt = now - 3 * day),
                DriveNode("m-2", "album-completo.flac", NodeKind.File, parentId = "f-music", size = 402_112_004, updatedAt = now - 4 * day),

                DriveNode("v-1", "concierto.mkv", NodeKind.File, parentId = "f-videos", size = 1_288_490_188, parts = 2, updatedAt = now - 4 * day),
                DriveNode("v-2", "tutorial.mp4", NodeKind.File, parentId = "f-videos", size = 512_004_112, updatedAt = now - 7 * day),

                DriveNode("x-1", "app-release.apk", NodeKind.File, parentId = "f-projects", size = 24_001_220, updatedAt = now - 6 * day),
                DriveNode("x-2", "main.kt", NodeKind.File, parentId = "f-projects", size = 8_402, updatedAt = now - 6 * day),
                DriveNode("x-3", "resources.zip", NodeKind.File, parentId = "f-projects", size = 92_001_002, updatedAt = now - 8 * day),

                DriveNode("t-1", "borrador.txt", NodeKind.File, trashed = true, size = 2_040, updatedAt = now - 9 * day),
                DriveNode("t-2", "carpeta-vieja", NodeKind.Folder, trashed = true, updatedAt = now - 12 * day)
            )
        )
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

    /** Añade un archivo elegido con el selector del teléfono (vista previa). */
    fun addFile(name: String, size: Long, parentId: String?): DriveNode {
        val node = DriveNode(
            id = "local-${System.currentTimeMillis()}",
            name = name,
            kind = NodeKind.File,
            parentId = parentId,
            size = size,
            updatedAt = System.currentTimeMillis()
        )
        nodes.add(0, node)
        return node
    }
}
