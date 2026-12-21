package com.shivrajtode.superflasher.core

import java.io.File
import java.io.FileInputStream

/** Text/log preview: capped IO read, never silent-fails in UI. */
object TextPreview {
    const val MAX_BYTES = 256 * 1024

    private val textExts = setOf(
        "log", "txt", "text", "md", "json", "xml", "prop", "properties",
        "sh", "cfg", "conf", "ini", "yaml", "yml", "csv", "html", "htm",
        "kt", "java", "c", "h", "cpp", "py", "rc", "fstab", "mk", "bp",
    )

    fun isTextLike(name: String): Boolean {
        val lower = name.lowercase()
        val ext = lower.substringAfterLast('.', "")
        // No extension (dmesg, kmsg, last_kmsg...) counts as text.
        return ext.isEmpty() || ext == lower || ext in textExts
    }

    /** Returns preview text (with truncation note) or throws with a clear message. */
    fun read(file: File, maxBytes: Int = MAX_BYTES): String {
        if (!file.isFile) throw IllegalStateException("Not a file: ${file.name}")
        if (!file.canRead()) throw IllegalStateException("Cannot read ${file.name} (permission denied)")
        val total = file.length()
        val buf = ByteArray(minOf(maxBytes.toLong(), total).toInt().coerceAtLeast(0))
        var read = 0
        FileInputStream(file).use { input ->
            while (read < buf.size) {
                val r = input.read(buf, read, buf.size - read)
                if (r < 0) break
                read += r
            }
        }
        if (read == 0) return "(empty file)"
        val slice = buf.copyOf(read)
        val nulCount = slice.count { it == 0.toByte() }
        if (nulCount > read / 20) throw IllegalStateException("${file.name} looks like a binary file")
        // UTF-8 with replacement; log files with stray bytes still open.
        var text = String(slice, Charsets.UTF_8)
        if (total > read) {
            text += "\n\n— preview truncated (${read / 1024} KiB of ${total / 1024} KiB) —"
        }
        return text
    }
}
