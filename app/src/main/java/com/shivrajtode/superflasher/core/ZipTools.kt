package com.shivrajtode.superflasher.core

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Local storage + zip/tar tools (own phone files). Streaming, zip-slip safe. */
object ZipTools {

    data class ArchiveEntry(val name: String, val isDir: Boolean, val size: Long)

    fun isArchive(file: File): Boolean {
        val n = file.name.lowercase()
        return n.endsWith(".zip") || n.endsWith(".jar") || n.endsWith(".apk") ||
            n.endsWith(".tar") || n.endsWith(".tgz") || n.endsWith(".tar.gz")
    }

    private fun isTar(file: File): Boolean {
        val n = file.name.lowercase()
        return n.endsWith(".tar") || n.endsWith(".tgz") || n.endsWith(".tar.gz")
    }

    fun listArchive(file: File, prefix: String = ""): List<ArchiveEntry> {
        val all = if (isTar(file)) listTar(file) else listZip(file)
        val p = if (prefix.isEmpty() || prefix.endsWith("/")) prefix else "$prefix/"
        val seen = linkedMapOf<String, ArchiveEntry>()
        for (e in all) {
            if (!e.name.startsWith(p)) continue
            val rest = e.name.removePrefix(p)
            if (rest.isEmpty()) continue
            val slash = rest.indexOf('/')
            if (slash >= 0) {
                val dir = rest.substring(0, slash)
                seen.putIfAbsent(dir, ArchiveEntry(p + dir, true, 0))
            } else {
                seen[rest] = e
            }
        }
        return seen.values.sortedWith(compareByDescending<ArchiveEntry> { it.isDir }.thenBy { it.name.lowercase() })
    }

    private fun listZip(file: File): List<ArchiveEntry> {
        ZipFile(file).use { zip ->
            return zip.entries().toList().map {
                ArchiveEntry(it.name, it.isDirectory, if (it.size < 0) 0 else it.size)
            }
        }
    }

    private fun tarInput(file: File): BufferedInputStream {
        val raw = BufferedInputStream(FileInputStream(file))
        return if (file.name.lowercase().endsWith(".gz") || file.name.lowercase().endsWith(".tgz")) {
            BufferedInputStream(GZIPInputStream(raw))
        } else raw
    }

    /** Minimal ustar reader: 512-byte headers, octal size, prefix field. */
    private fun readTarHeaders(file: File, onEntry: (name: String, size: Long, isDir: Boolean, dataOffset: Long) -> Unit) {
        tarInput(file).use { input ->
            val header = ByteArray(512)
            var offset = 0L
            while (true) {
                var got = 0
                while (got < 512) {
                    val r = input.read(header, got, 512 - got)
                    if (r < 0) return
                    got += r
                }
                offset += 512
                if (header.all { it == 0.toByte() }) return
                val name = String(header, 0, 100, Charsets.UTF_8).trimEnd('\u0000', ' ')
                val prefix = String(header, 345, 155, Charsets.UTF_8).trimEnd('\u0000', ' ')
                val full = if (prefix.isNotEmpty()) "$prefix/$name" else name
                val sizeText = String(header, 124, 12, Charsets.US_ASCII).trim('\u0000', ' ')
                val size = sizeText.toLongOrNull(8) ?: 0L
                val type = header[156].toInt().toChar()
                val isDir = type == '5' || full.endsWith("/")
                onEntry(full, size, isDir, offset)
                val padded = (size + 511) / 512 * 512
                var left = padded
                val buf = ByteArray(8192)
                while (left > 0) {
                    val r = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                    if (r < 0) return
                    left -= r
                }
                offset += padded
            }
        }
    }

    private fun listTar(file: File): List<ArchiveEntry> {
        val out = mutableListOf<ArchiveEntry>()
        readTarHeaders(file) { name, size, isDir, _ -> out += ArchiveEntry(name, isDir, size) }
        return out
    }

    /** Read a text preview of one entry (max 256 KiB). */
    fun previewEntry(file: File, entryName: String): String {
        val bytes = readEntryBytes(file, entryName, 256 * 1024)
            ?: return "(could not read entry)"
        val text = String(bytes, Charsets.UTF_8)
        val printable = text.count { it == '\n' || it == '\t' || it.code in 32..126 || it.code > 160 }
        return if (text.isNotEmpty() && printable.toFloat() / text.length > 0.85f) {
            text
        } else {
            "(binary file, ${bytes.size} bytes preview)\n" +
                bytes.take(512).joinToString(" ") { "%02x".format(it) }
        }
    }

    fun readEntryBytes(file: File, entryName: String, limit: Int): ByteArray? {
        if (isTar(file)) {
            var result: ByteArray? = null
            // Re-open and stream to the entry.
            tarInput(file).use { input ->
                val header = ByteArray(512)
                while (true) {
                    var got = 0
                    while (got < 512) {
                        val r = input.read(header, got, 512 - got)
                        if (r < 0) return result
                        got += r
                    }
                    if (header.all { it == 0.toByte() }) return result
                    val name = String(header, 0, 100, Charsets.UTF_8).trimEnd('\u0000', ' ')
                    val prefix = String(header, 345, 155, Charsets.UTF_8).trimEnd('\u0000', ' ')
                    val full = if (prefix.isNotEmpty()) "$prefix/$name" else name
                    val size = String(header, 124, 12, Charsets.US_ASCII)
                        .trim('\u0000', ' ').toLongOrNull(8) ?: 0L
                    val padded = (size + 511) / 512 * 512
                    if (full == entryName) {
                        val take = minOf(size, limit.toLong()).toInt()
                        val buf = ByteArray(take)
                        var read = 0
                        while (read < take) {
                            val r = input.read(buf, read, take - read)
                            if (r < 0) break
                            read += r
                        }
                        result = buf.copyOf(read)
                        return result
                    }
                    var left = padded
                    val skipBuf = ByteArray(8192)
                    while (left > 0) {
                        val r = input.read(skipBuf, 0, minOf(left, skipBuf.size.toLong()).toInt())
                        if (r < 0) return result
                        left -= r
                    }
                }
            }
        }
        ZipFile(file).use { zip ->
            val entry = zip.getEntry(entryName) ?: return null
            zip.getInputStream(entry).use { input ->
                val buf = ByteArray(limit)
                var read = 0
                while (read < limit) {
                    val r = input.read(buf, read, limit - read)
                    if (r < 0) break
                    read += r
                }
                return buf.copyOf(read)
            }
        }
    }

    private fun safeDest(destDir: File, entryName: String): File? {
        val dest = File(destDir, entryName)
        val canonicalDest = destDir.canonicalPath
        return if (dest.canonicalPath.startsWith(canonicalDest + File.separator) ||
            dest.canonicalPath == canonicalDest
        ) dest else null
    }

    /** Extract all, or only entries under [onlyPrefix] when given. Returns count. */
    fun extract(
        file: File,
        destDir: File,
        onlyPrefix: String? = null,
        progress: (Int, Int) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
    ): Int {
        destDir.mkdirs()
        var count = 0
        if (isTar(file)) {
            val entries = listTar(file).filter {
                onlyPrefix == null || it.name == onlyPrefix || it.name.startsWith("$onlyPrefix/")
            }
            // Stream once, extracting matching entries in order.
            val wanted = entries.map { it.name }.toSet()
            tarInput(file).use { input ->
                val header = ByteArray(512)
                while (true) {
                    if (cancelled()) throw IllegalStateException("Cancelled")
                    var got = 0
                    while (got < 512) {
                        val r = input.read(header, got, 512 - got)
                        if (r < 0) return count
                        got += r
                    }
                    if (header.all { it == 0.toByte() }) return count
                    val name = String(header, 0, 100, Charsets.UTF_8).trimEnd('\u0000', ' ')
                    val prefix = String(header, 345, 155, Charsets.UTF_8).trimEnd('\u0000', ' ')
                    val full = if (prefix.isNotEmpty()) "$prefix/$name" else name
                    val size = String(header, 124, 12, Charsets.US_ASCII)
                        .trim('\u0000', ' ').toLongOrNull(8) ?: 0L
                    val padded = (size + 511) / 512 * 512
                    val dest = if (full in wanted) safeDest(destDir, full) else null
                    if (dest != null && !full.endsWith("/")) {
                        dest.parentFile?.mkdirs()
                        FileOutputStream(dest).use { out ->
                            var left = size
                            val buf = ByteArray(64 * 1024)
                            while (left > 0) {
                                val r = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                                if (r < 0) break
                                out.write(buf, 0, r)
                                left -= r
                            }
                        }
                        count++
                        progress(count, entries.size)
                        val padLeft = padded - size
                        if (padLeft > 0) input.skip(padLeft)
                    } else {
                        if (dest != null) dest.mkdirs()
                        var left = padded
                        val buf = ByteArray(8192)
                        while (left > 0) {
                            val r = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                            if (r < 0) return count
                            left -= r
                        }
                    }
                }
            }
        }
        ZipFile(file).use { zip ->
            val entries = zip.entries().toList().filter {
                onlyPrefix == null || it.name == onlyPrefix || it.name.startsWith("$onlyPrefix/")
            }
            for (entry in entries) {
                if (cancelled()) throw IllegalStateException("Cancelled")
                val dest = safeDest(destDir, entry.name) ?: continue
                if (entry.isDirectory) {
                    dest.mkdirs()
                } else {
                    dest.parentFile?.mkdirs()
                    zip.getInputStream(entry).use { input ->
                        FileOutputStream(dest).use { out -> input.copyTo(out, 64 * 1024) }
                    }
                    count++
                    progress(count, entries.size)
                }
            }
        }
        return count
    }

    /**
     * Create a zip from exactly the selected files/dirs (streaming).
     * A single selected file produces a zip with only that one entry —
     * siblings/parent folder are never included, and the destination zip
     * itself is excluded if it sits inside a selected folder.
     */
    fun compress(sources: List<File>, destZip: File, progress: (Int, Int) -> Unit = { _, _ -> }): Int {
        var count = 0
        val destCanon = try { destZip.canonicalPath } catch (e: Exception) { destZip.absolutePath }
        val all = mutableListOf<Pair<File, String>>()
        val seen = mutableSetOf<String>()
        fun collect(file: File, arc: String) {
            val canon = try { file.canonicalPath } catch (e: Exception) { file.absolutePath }
            if (canon == destCanon) return
            if (file.isDirectory) {
                file.listFiles()?.sortedBy { it.name }?.forEach { collect(it, "$arc/${it.name}") }
            } else if (seen.add(canon)) {
                all += file to arc
            }
        }
        sources.distinctBy {
            try { it.canonicalPath } catch (e: Exception) { it.absolutePath }
        }.forEach { collect(it, it.name) }
        ZipOutputStream(FileOutputStream(destZip)).use { zip ->
            for ((file, arc) in all) {
                zip.putNextEntry(ZipEntry(arc))
                FileInputStream(file).use { it.copyTo(zip, 64 * 1024) }
                zip.closeEntry()
                count++
                progress(count, all.size)
            }
        }
        return count
    }

    /**
     * Edit a zip in place by rewriting it: delete/rename/move entries and/or
     * add files. Untouched entries are copied (recompressed by ZipOutputStream;
     * correct, if slower than raw copy for huge ROM zips — noted in README).
     */
    fun editZip(
        zipFile: File,
        delete: Set<String> = emptySet(),
        rename: Map<String, String> = emptyMap(),
        add: List<Pair<File, String>> = emptyList(),
    ) {
        val tmp = File(zipFile.parentFile, zipFile.name + ".tmp-edit")
        try {
            ZipFile(zipFile).use { zip ->
                ZipOutputStream(FileOutputStream(tmp)).use { out ->
                    for (entry in zip.entries()) {
                        if (entry.name in delete) continue
                        val newName = rename[entry.name] ?: entry.name
                        out.putNextEntry(ZipEntry(newName))
                        if (!entry.isDirectory) {
                            zip.getInputStream(entry).use { it.copyTo(out, 64 * 1024) }
                        }
                        out.closeEntry()
                    }
                    for ((file, arc) in add) {
                        out.putNextEntry(ZipEntry(arc))
                        FileInputStream(file).use { it.copyTo(out, 64 * 1024) }
                        out.closeEntry()
                    }
                }
            }
            if (!tmp.renameTo(zipFile)) {
                tmp.copyTo(zipFile, overwrite = true)
                tmp.delete()
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }
}
