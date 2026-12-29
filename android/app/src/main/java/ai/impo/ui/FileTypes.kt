package ai.impo.ui

import ai.impo.R
import ai.impo.appString
import ai.impo.interfaceLocale
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import java.math.RoundingMode
import java.text.NumberFormat

internal class FileType(
    val id: String,
    val color: Long,
    val icon: () -> ImageVector,
    val extensions: List<String> = emptyList(),
    val mediaTypes: List<String> = emptyList(),
)

internal object FileTypes {
    val types = listOf(
        FileType("pdf", 0xFFD93025, { ImpoIcons.FileText },
            extensions = listOf("pdf"),
            mediaTypes = listOf("application/pdf")),
        FileType("document", 0xFF1A73E8, { ImpoIcons.FileText },
            extensions = listOf("doc", "docx", "docm", "dot", "dotx", "odt", "rtf", "pages", "wpd"),
            mediaTypes = listOf(
                "application/msword", "application/vnd.openxmlformats-officedocument.wordprocessingml.*",
                "application/vnd.ms-word.*", "application/vnd.oasis.opendocument.text", "application/rtf", "text/rtf",
                "application/vnd.apple.pages",
            )),
        FileType("spreadsheet", 0xFF188038, { ImpoIcons.FileSpreadsheet },
            extensions = listOf("xls", "xlsx", "xlsm", "xlsb", "csv", "tsv", "ods", "numbers"),
            mediaTypes = listOf(
                "application/vnd.ms-excel", "application/vnd.ms-excel.*",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.*",
                "application/vnd.oasis.opendocument.spreadsheet", "text/csv", "text/tab-separated-values",
                "application/vnd.apple.numbers",
            )),
        FileType("presentation", 0xFFE37400, { ImpoIcons.Presentation },
            extensions = listOf("ppt", "pptx", "pptm", "pps", "ppsx", "odp", "key"),
            mediaTypes = listOf(
                "application/vnd.ms-powerpoint", "application/vnd.ms-powerpoint.*",
                "application/vnd.openxmlformats-officedocument.presentationml.*",
                "application/vnd.oasis.opendocument.presentation", "application/vnd.apple.keynote",
            )),
        FileType("image", 0xFF8E24AA, { ImpoIcons.FileImage },
            extensions = listOf("png", "jpg", "jpeg", "gif", "webp", "heic", "heif", "avif", "bmp", "tif", "tiff", "svg", "ico", "dng", "psd"),
            mediaTypes = listOf("image/*")),
        FileType("video", 0xFFD81B60, { ImpoIcons.FileVideo },
            extensions = listOf("mp4", "m4v", "mov", "webm", "mkv", "avi", "wmv", "flv", "3gp", "mpeg", "mpg"),
            mediaTypes = listOf("video/*")),
        FileType("audio", 0xFF00897B, { ImpoIcons.FileAudio },
            extensions = listOf("mp3", "m4a", "aac", "wav", "flac", "ogg", "oga", "opus", "aiff", "aif", "amr", "wma", "caf"),
            mediaTypes = listOf("audio/*")),
        FileType("archive", 0xFF795548, { ImpoIcons.FileArchive },
            extensions = listOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "zst", "iso", "dmg"),
            mediaTypes = listOf(
                "application/zip", "application/x-zip-compressed", "application/vnd.rar", "application/x-rar-compressed",
                "application/x-7z-compressed", "application/x-tar", "application/gzip", "application/x-gzip",
                "application/x-bzip2", "application/x-xz", "application/zstd",
            )),
        FileType("code", 0xFF3F51B5, { ImpoIcons.FileCode },
            extensions = listOf(
                "js", "mjs", "cjs", "jsx", "ts", "tsx", "py", "swift", "kt", "kts", "java", "c", "h", "cc", "cpp", "hpp",
                "m", "mm", "cs", "go", "rs", "rb", "php", "sh", "zsh", "bash", "html", "htm", "css", "scss", "json",
                "yaml", "yml", "toml", "xml", "sql", "ipynb", "lua", "dart", "r", "scala", "vue", "svelte",
            ),
            mediaTypes = listOf(
                "application/json", "application/javascript", "text/javascript", "application/xml", "text/xml",
                "text/html", "text/css", "application/x-sh", "application/sql", "application/yaml",
                "application/x-yaml", "application/x-python", "text/x-*",
            )),
        FileType("text", 0xFF5F6368, { ImpoIcons.FileText },
            extensions = listOf("txt", "md", "markdown", "log", "rst", "tex", "srt", "vtt"),
            mediaTypes = listOf("text/*")),
    )

    val fallback = FileType("other", 0xFF80868B, { ImpoIcons.File })

    fun resolve(name: String, mediaType: String): FileType {
        val leaf = name.substringAfterLast('/').substringAfterLast('\\')
        val dot = leaf.lastIndexOf('.')
        if (dot > 0) {
            val extension = leaf.substring(dot + 1).lowercase()
            types.firstOrNull { extension in it.extensions }?.let { return it }
        }

        val baseType = mediaType.substringBefore(';').trim().lowercase()
        return types.firstOrNull { type ->
            type.mediaTypes.any { pattern ->
                if (pattern.endsWith('*')) baseType.startsWith(pattern.dropLast(1)) else baseType == pattern
            }
        } ?: fallback
    }
}

@Composable internal fun FileTypeTile(name: String, mediaType: String) {
    val type = FileTypes.resolve(name, mediaType)
    Box(Modifier.size(42.dp).background(Color(type.color), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
        Icon(type.icon(), contentDescription = null, modifier = Modifier.size(21.dp), tint = Color.White)
    }
}

private val fileSizeUnits = intArrayOf(
    R.string.chat_parity_size_b,
    R.string.chat_parity_size_kb,
    R.string.chat_parity_size_mb,
    R.string.chat_parity_size_gb,
    R.string.chat_parity_size_tb,
    R.string.chat_parity_size_pb,
    R.string.chat_parity_size_eb,
)

internal data class FileSizeUnit(val value: Double, val index: Int) {
    val precision: Int get() = if (index > 0 && value < 10) 1 else 0
}

internal fun fileSizeUnit(bytes: Long): FileSizeUnit {
    var amount = bytes.coerceAtLeast(0L).toDouble()
    var unit = 0
    while (amount >= 1000 && unit < fileSizeUnits.lastIndex) {
        amount /= 1000
        unit++
    }
    return FileSizeUnit(amount, unit)
}

internal fun fileSizeLabel(bytes: Long): String {
    val size = fileSizeUnit(bytes)
    val value = NumberFormat.getNumberInstance(interfaceLocale()).apply {
        minimumFractionDigits = size.precision
        maximumFractionDigits = size.precision
        roundingMode = RoundingMode.HALF_UP
    }.format(size.value)
    return appString(fileSizeUnits[size.index], value)
}
