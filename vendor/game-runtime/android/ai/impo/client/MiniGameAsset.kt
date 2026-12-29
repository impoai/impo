package ai.impo.client

internal fun validPackAsset(path: String, data: ByteArray): Boolean {
    fun n(offset: Int, count: Int, little: Boolean = false): Long {
        if (offset < 0 || count > data.size - offset) return -1
        val indices = if (little) (offset until offset + count).reversed() else offset until offset + count
        return indices.fold(0L) { total, i -> total * 256 + (data[i].toInt() and 255) }
    }
    fun text(offset: Int, size: Int): String = if (offset >= 0 && size <= data.size - offset) data.decodeToString(offset, offset + size) else ""
    fun dimensions(w: Long, h: Long): Boolean = w > 0 && h > 0 && w <= 8192 && h <= 8192 && w * h <= 16777216
    when (path.substringAfterLast('.')) {
        "png" -> {
            if (data.size < 45 || n(0, 4) != 0x89504e47L || n(4, 4) != 0x0d0a1a0aL || n(8, 4) != 13L || text(12, 4) != "IHDR" || !dimensions(n(16, 4), n(20, 4))) return false
            var offset = 8
            var image = false
            while (offset + 12 <= data.size) {
                val size = n(offset, 4)
                val kind = text(offset + 4, 4)
                if (size > data.size - offset - 12) return false
                image = image || kind == "IDAT"
                offset += size.toInt() + 12
                if (kind == "IEND") return image && size == 0L && offset == data.size
            }
            return false
        }
        "jpg", "jpeg" -> {
            if (data.size < 4 || n(0, 2) != 0xffd8L || n(data.size - 2, 2) != 0xffd9L) return false
            var offset = 2
            var sized = false
            while (offset + 4 < data.size) {
                if (n(offset++, 1) != 255L) return false
                while (n(offset, 1) == 255L) offset++
                val kind = n(offset++, 1).toInt()
                if (kind == 218 || kind == 217) break
                val size = n(offset, 2).toInt()
                if (size < 2 || size > data.size - offset) return false
                if (kind in listOf(192,193,194,195,197,198,199,201,202,203,205,206,207)) {
                    if (size < 8 || !dimensions(n(offset + 5, 2), n(offset + 3, 2))) return false
                    sized = true
                }
                offset += size
            }
            return sized
        }
        "webp" -> {
            if (data.size < 30 || text(0, 4) != "RIFF" || text(8, 4) != "WEBP" || n(4, 4, true) + 8 != data.size.toLong()) return false
            val size = n(16, 4, true)
            val kind = text(12, 4)
            if (size > data.size - 20) return false
            if (kind == "VP8X") return dimensions(1 + n(24, 3, true), 1 + n(27, 3, true))
            if (kind == "VP8L") {
                val bits = n(21, 4, true)
                return size >= 5 && n(20, 1) == 47L && dimensions((bits and 16383) + 1, ((bits shr 14) and 16383) + 1)
            }
            return kind == "VP8 " && size >= 10 && n(23, 3) == 0x9d012aL && dimensions(n(26, 2, true) and 16383, n(28, 2, true) and 16383)
        }
        "wav" -> {
            if (data.size < 44 || text(0, 4) != "RIFF" || text(8, 4) != "WAVE" || n(4, 4, true) + 8 != data.size.toLong()) return false
            var offset = 12
            var format = false
            var audio = false
            while (offset + 8 <= data.size) {
                val size = n(offset + 4, 4, true)
                val kind = text(offset, 4)
                if (size > data.size - offset - 8) return false
                if (kind == "fmt ") {
                    if (size < 16 || n(offset + 8, 2, true) !in listOf(1L, 3L) || n(offset + 10, 2, true) !in listOf(1L, 2L) || n(offset + 12, 4, true) !in 8000L..192000L) return false
                    format = true
                }
                audio = audio || (kind == "data" && size > 0)
                offset += 8 + size.toInt() + (size.toInt() and 1)
            }
            return format && audio && offset == data.size
        }
        "mp3" -> {
            var offset = 0
            if (text(0, 3) == "ID3") {
                if (data.size < 10 || (6..9).any { n(it, 1) >= 128 }) return false
                offset = 10 + (6..9).fold(0) { size, i -> size * 128 + n(i, 1).toInt() }
            }
            return offset + 4 <= data.size && n(offset, 1) == 255L && (n(offset + 1, 1) and 224) == 224L && (n(offset + 1, 1) and 6) != 0L &&
                (n(offset + 2, 1) and 240) != 240L && (n(offset + 2, 1) and 240) != 0L && (n(offset + 2, 1) and 12) != 12L
        }
        "bin" -> {
            if (text(0, 4) != "glTF") return true
            if (data.size < 20 || n(4, 4, true) != 2L || n(8, 4, true) != data.size.toLong()) return false
            var offset = 12
            var count = 0
            while (offset + 8 <= data.size) {
                val size = n(offset, 4, true)
                val kind = n(offset + 4, 4, true)
                if (size % 4 != 0L || size > data.size - offset - 8) return false
                if (count++ == 0 && (kind != 0x4e4f534aL || runCatching {
                    ProtocolJson.parseToJsonElement(data.decodeToString(offset + 8, offset + 8 + size.toInt(), throwOnInvalidSequence = true))
                }.isFailure)) return false
                offset += 8 + size.toInt()
            }
            return count > 0 && offset == data.size
        }
        else -> return false
    }
}
