package com.shivrajtode.superflasher.engine

/**
 * Pure push-progress logic (JVM-testable).
 *
 * `adb push` prints no percentage when its output is not a TTY (our case:
 * output is piped to the job log), so a single push of a big ROM zip showed
 * an indeterminate bar for minutes. Large files are therefore pushed in
 * chunks and progress is reported after every chunk — exact bytes sent,
 * no concurrent adb polling racing the transfer.
 */
object PushProgress {
    const val SINGLE_PUSH_MAX: Long = 16L * 1024 * 1024
    private const val MIN_CHUNK: Long = 8L * 1024 * 1024
    private const val MAX_CHUNK: Long = 64L * 1024 * 1024

    /** Chunk size aiming for ~100 progress steps, bounded 8–64 MiB. */
    fun chunkSize(total: Long): Long {
        if (total <= SINGLE_PUSH_MAX) return maxOf(total, 1L)
        return (total / 100).coerceIn(MIN_CHUNK, MAX_CHUNK)
    }

    /** Sizes of each chunk; sums exactly to [total]. Empty for empty file. */
    fun chunkSizes(total: Long): List<Long> {
        if (total <= 0) return emptyList()
        val chunk = chunkSize(total)
        val sizes = mutableListOf<Long>()
        var remaining = total
        while (remaining > 0) {
            val size = minOf(chunk, remaining)
            sizes += size
            remaining -= size
        }
        return sizes
    }

    fun percent(done: Long, total: Long): Int =
        if (total <= 0) 100 else ((done.coerceIn(0, total) * 100) / total).toInt()

    fun fmtBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024 * 1024 ->
            String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
        bytes >= 1024L * 1024 ->
            String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
        bytes >= 1024L ->
            String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    /** Job-dialog label; the dialog appends the % after it. */
    fun label(done: Long, total: Long): String =
        "Pushing · ${fmtBytes(done)} / ${fmtBytes(total)}"

    private val pushPercent = Regex("""\[\s*(\d{1,3})%\]|(\d{1,3})%""")

    /** Parse an `adb push` progress line like `[ 45%] /sdcard/file.zip`. */
    fun parsePushPercent(line: String): Int? {
        val match = pushPercent.find(line) ?: return null
        val value = (match.groupValues[1].ifEmpty { match.groupValues[2] }).toIntOrNull()
            ?: return null
        return value.coerceIn(0, 100)
    }

    /** Parse `stat -c %s` output (first bare number). */
    fun parseRemoteSize(output: String): Long? =
        output.lineSequence().map { it.trim() }
            .firstOrNull { it.isNotEmpty() && it.all(Char::isDigit) }
            ?.toLongOrNull()
}
