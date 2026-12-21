package com.shivrajtode.superflasher.core

import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * Firmware Content Extractor: pull single partition images out of a remote
 * firmware ZIP / OTA payload.bin WITHOUT downloading the whole archive.
 *
 * Method (same idea as fcetool): HTTP Range requests only.
 *  - ZIP: fetch the tail (End Of Central Directory, incl. ZIP64), then the
 *    central directory, then only the selected entry's compressed bytes.
 *  - OTA zip with a stored payload.bin: fetch payload header + manifest
 *    from inside the zip, then only the selected partition's operation
 *    blobs (REPLACE / REPLACE_XZ / REPLACE_BZ / REPLACE_BROTLI / ZERO).
 *  - Direct payload.bin URL: same, base offset 0.
 * Large blobs download as parallel range chunks (4 connections) for speed.
 * Extracted files land in Download/SuperFlasher/ and are verified
 * (ZIP CRC32, payload manifest SHA-256 when present).
 */
object RemoteFirmware {

    class NoRangeSupport(message: String) : IOException(message)

    /** A byte-range readable remote file. */
    interface RangeSource {
        val totalSize: Long
        /** Small exact fetch (headers, directory, manifest). */
        fun fetch(start: Long, length: Long): ByteArray
        /** Streaming exact fetch; caller must close the stream. */
        fun openStream(
            start: Long,
            length: Long,
            onBytes: (Long) -> Unit = {},
            cancelled: () -> Boolean = { false },
        ): InputStream
        /** Parallel-chunk download into [raf] at [rafOffset]. onBytes = delta bytes. */
        fun downloadTo(
            start: Long,
            length: Long,
            raf: RandomAccessFile,
            rafOffset: Long,
            onBytes: (Long) -> Unit = {},
            cancelled: () -> Boolean = { false },
        )
    }

    class HttpRangeSource(rawUrl: String) : RangeSource {
        @Volatile private var effectiveUrl: String = rawUrl.trim()
        override val totalSize: Long

        init {
            require(effectiveUrl.startsWith("http://") || effectiveUrl.startsWith("https://")) {
                "Paste a direct http(s) download link to the firmware zip / payload.bin"
            }
            // Probe with a 1-byte range: proves range support + total size.
            // Some CDNs (Cloudflare BYPASS edges) flakily answer a Range GET
            // with 200 + full body on some connections and 206 on others for
            // the SAME url, so a single 200 must never declare "no range".
            val conn = openRange206(0, 1)
            try {
                when (conn.responseCode) {
                    206 -> {
                        val range = conn.getHeaderField("Content-Range")
                            ?: throw NoRangeSupport(
                                "Server answered without Content-Range. " +
                                    "This link does not support partial downloads.",
                            )
                        totalSize = range.substringAfterLast('/').trim().toLongOrNull()
                            ?: throw NoRangeSupport("Server did not report the file size.")
                        effectiveUrl = conn.url.toString()
                    }
                    200 -> throw NoRangeSupport(
                        "This server does not support partial (range) downloads, " +
                            "so a single partition cannot be pulled without the full zip. " +
                            "Try the direct firmware link from the vendor / OTA server.",
                    )
                    else -> throw IOException(
                        "Server answered HTTP ${conn.responseCode} for this link. " +
                            "Check the link is a direct download (not a web page).",
                    )
                }
            } finally {
                conn.disconnect()
            }
            require(totalSize > 0) { "Remote file is empty" }
        }

        private fun openRange(start: Long, length: Long): HttpURLConnection {
            var url = effectiveUrl
            var hops = 0
            while (true) {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 20_000
                conn.readTimeout = 60_000
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("Range", "bytes=$start-${start + length - 1}")
                conn.setRequestProperty("Accept-Encoding", "identity")
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36 SuperFlasherAdvanced")
                conn.setRequestProperty("Cache-Control", "no-cache")
                val code = conn.responseCode
                if (code in intArrayOf(301, 302, 303, 307, 308)) {
                    val loc = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (loc.isNullOrBlank() || ++hops > 8) {
                        throw IOException("Too many redirects from this link")
                    }
                    url = URL(URL(url), loc).toString()
                    continue
                }
                return conn
            }
        }

        /**
         * Open a range request and insist on 206. A 200 (range ignored) is
         * retried on a fresh connection: flaky CDN edges answer 200 on some
         * connections and 206 on others for the same URL (seen on
         * Cloudflare-fronted OTA servers). Only if every attempt returns
         * 200 do we honestly report no range support.
         */
        private fun openRange206(start: Long, length: Long): HttpURLConnection {
            var saw200 = false
            var lastError: Exception? = null
            repeat(12) { attempt ->
                try {
                    val conn = openRange(start, length)
                    when (conn.responseCode) {
                        206 -> return conn
                        200 -> { saw200 = true; conn.disconnect() }
                        else -> {
                            val code = conn.responseCode
                            conn.disconnect()
                            throw IOException(
                                "Server answered HTTP $code for this link. " +
                                    "Check the link is a direct download (not a web page).",
                            )
                        }
                    }
                } catch (e: IOException) {
                    if (e.message?.startsWith("Server answered HTTP") == true) throw e
                    lastError = e
                }
                if (attempt < 11) Thread.sleep(minOf(200L * (attempt + 1), 1500L))
            }
            if (saw200) throw NoRangeSupport(
                "This server does not support partial (range) downloads, " +
                    "so a single partition cannot be pulled without the full zip. " +
                    "Try the direct firmware link from the vendor / OTA server.",
            )
            throw IOException("Could not reach this link: ${lastError?.message}", lastError)
        }

        override fun fetch(start: Long, length: Long): ByteArray {
            require(length in 0..(256L * 1024 * 1024)) { "Range too large: $length" }
            if (length == 0L) return ByteArray(0)
            var lastError: Exception? = null
            repeat(3) {
                try {
                    val conn = openRange206(start, length)
                    try {
                        if (conn.responseCode != 206) {
                            throw IOException("Range request failed: HTTP ${conn.responseCode}")
                        }
                        effectiveUrl = conn.url.toString()
                        val out = ByteArray(length.toInt())
                        var read = 0
                        conn.inputStream.use { input ->
                            while (read < out.size) {
                                val r = input.read(out, read, out.size - read)
                                if (r < 0) break
                                read += r
                            }
                        }
                        if (read != out.size) {
                            throw IOException("Short read: $read of ${out.size} bytes")
                        }
                        return out
                    } finally {
                        conn.disconnect()
                    }
                } catch (e: Exception) {
                    lastError = e
                }
            }
            throw IOException("Download failed at offset $start: ${lastError?.message}", lastError)
        }

        override fun openStream(
            start: Long,
            length: Long,
            onBytes: (Long) -> Unit,
            cancelled: () -> Boolean,
        ): InputStream {
            val conn = openRange206(start, length)
            if (conn.responseCode != 206) {
                conn.disconnect()
                throw IOException("Range request failed: HTTP ${conn.responseCode}")
            }
            effectiveUrl = conn.url.toString()
            val raw = conn.inputStream
            return object : FilterInputStream(raw) {
                private var remaining = length
                override fun read(): Int {
                    if (remaining <= 0) return -1
                    if (cancelled()) throw IOException("Cancelled")
                    val r = super.read()
                    if (r >= 0) { remaining--; onBytes(1) }
                    return r
                }
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (remaining <= 0) return -1
                    if (cancelled()) throw IOException("Cancelled")
                    val r = super.read(b, off, minOf(len.toLong(), remaining).toInt())
                    if (r > 0) { remaining -= r; onBytes(r.toLong()) }
                    return r
                }
                override fun close() {
                    try { super.close() } finally { conn.disconnect() }
                }
            }
        }

        override fun downloadTo(
            start: Long,
            length: Long,
            raf: RandomAccessFile,
            rafOffset: Long,
            onBytes: (Long) -> Unit,
            cancelled: () -> Boolean,
        ) {
            if (length <= 0) return
            val chunkSize = 2L * 1024 * 1024
            val chunks = (length + chunkSize - 1) / chunkSize
            val threads = minOf(4L, chunks).toInt().coerceAtLeast(1)
            if (threads == 1) {
                openStream(start, length, onBytes, cancelled).use { input ->
                    val channel = raf.channel
                    val buf = ByteArray(256 * 1024)
                    var pos = rafOffset
                    while (true) {
                        val r = input.read(buf)
                        if (r < 0) break
                        val bb = ByteBuffer.wrap(buf, 0, r)
                        while (bb.hasRemaining()) pos += channel.write(bb, pos)
                    }
                }
                return
            }
            val pool = Executors.newFixedThreadPool(threads)
            try {
                val futures = (0 until chunks).map { i ->
                    pool.submit<Unit> {
                        val chunkStart = start + i * chunkSize
                        val chunkLen = minOf(chunkSize, length - i * chunkSize)
                        var attempt = 0
                        while (true) {
                            if (cancelled()) throw IOException("Cancelled")
                            try {
                                openStream(chunkStart, chunkLen, onBytes, cancelled).use { input ->
                                    val channel = raf.channel
                                    val buf = ByteArray(256 * 1024)
                                    var pos = rafOffset + i * chunkSize
                                    var got = 0L
                                    while (true) {
                                        val r = input.read(buf)
                                        if (r < 0) break
                                        val bb = ByteBuffer.wrap(buf, 0, r)
                                        while (bb.hasRemaining()) pos += channel.write(bb, pos)
                                        got += r
                                    }
                                    if (got != chunkLen) {
                                        throw IOException("Short chunk: $got of $chunkLen")
                                    }
                                }
                                break
                            } catch (e: Exception) {
                                if (cancelled() || ++attempt >= 3) throw e
                                // Roll the counter back is unnecessary: progress
                                // is capped by the caller at the total.
                            }
                        }
                    }
                }
                futures.forEach { it.get() }
            } catch (e: InterruptedException) {
                // Cancel interrupted the wait: stop chunk workers and
                // report cancellation, never crash/leak the pool.
                Thread.currentThread().interrupt()
                throw IOException("Cancelled", e)
            } catch (e: Exception) {
                val cause = (e as? java.util.concurrent.ExecutionException)?.cause ?: e
                throw IOException(cause.message ?: "Download failed", cause)
            } finally {
                pool.shutdownNow()
            }
        }
    }

    // ---------- ZIP central directory ----------

    data class ZipEntryInfo(
        val name: String,
        val method: Int,
        val compressedSize: Long,
        val size: Long,
        val crc: Long,
        val localHeaderOffset: Long,
    ) {
        val isImage: Boolean
            get() = name.lowercase().let {
                it.endsWith(".img") || it.endsWith(".bin") || it.endsWith(".mbn") ||
                    it.endsWith(".elf") || it.endsWith(".sin")
            }
    }

    private fun le16(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun le32(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or
            ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24)

    private fun le64(b: ByteArray, o: Int): Long =
        le32(b, o) or (le32(b, o + 4) shl 32)

    fun parseZipDirectory(source: RangeSource): List<ZipEntryInfo> {
        val tailLen = minOf(source.totalSize, 65_557L)
        val tail = source.fetch(source.totalSize - tailLen, tailLen)
        var eocd = -1
        for (i in tail.size - 22 downTo 0) {
            if (le32(tail, i) == 0x06054b50L &&
                i + 22 + le16(tail, i + 20) == tail.size
            ) { eocd = i; break }
        }
        require(eocd >= 0) { "Not a ZIP file (no end-of-central-directory found)" }
        var cdSize = le32(tail, eocd + 12)
        var cdOffset = le32(tail, eocd + 16)
        var count = le16(tail, eocd + 10).toLong()
        if (cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL || count == 0xFFFFL) {
            // ZIP64: locator sits right before the EOCD.
            val locPos = (source.totalSize - tailLen) + eocd - 20
            require(locPos >= 0) { "Broken ZIP64 locator" }
            val loc = source.fetch(locPos, 20)
            require(le32(loc, 0) == 0x07064b50L) { "Broken ZIP64 locator" }
            val record = source.fetch(le64(loc, 8), 56)
            require(le32(record, 0) == 0x06064b50L) { "Broken ZIP64 record" }
            count = le64(record, 32)
            cdSize = le64(record, 40)
            cdOffset = le64(record, 48)
        }
        require(cdSize in 0..(128L * 1024 * 1024)) { "ZIP directory too large: $cdSize" }
        require(count in 0..200_000) { "ZIP has too many entries: $count" }
        val cd = source.fetch(cdOffset, cdSize)
        val entries = mutableListOf<ZipEntryInfo>()
        var p = 0
        while (p + 46 <= cd.size && le32(cd, p) == 0x02014b50L) {
            val method = le16(cd, p + 10)
            val crc = le32(cd, p + 16)
            var compSize = le32(cd, p + 20)
            var size = le32(cd, p + 24)
            val nameLen = le16(cd, p + 28)
            val extraLen = le16(cd, p + 30)
            val commentLen = le16(cd, p + 32)
            var localOffset = le32(cd, p + 42)
            val name = String(cd, p + 46, nameLen, Charsets.UTF_8)
            // ZIP64 extra field (0x0001): values appear in fixed order for
            // whichever central fields are 0xFFFFFFFF.
            var e = p + 46 + nameLen
            val extraEnd = e + extraLen
            while (e + 4 <= extraEnd) {
                val tag = le16(cd, e)
                val len = le16(cd, e + 2)
                if (tag == 0x0001) {
                    var q = e + 4
                    if (size == 0xFFFFFFFFL) { size = le64(cd, q); q += 8 }
                    if (compSize == 0xFFFFFFFFL) { compSize = le64(cd, q); q += 8 }
                    if (localOffset == 0xFFFFFFFFL) { localOffset = le64(cd, q); q += 8 }
                }
                e += 4 + len
            }
            if (!name.endsWith("/")) {
                entries += ZipEntryInfo(name, method, compSize, size, crc, localOffset)
            }
            p += 46 + nameLen + extraLen + commentLen
        }
        require(entries.isNotEmpty()) { "ZIP contains no files" }
        return entries
    }

    /** Absolute offset where this entry's (compressed) data starts. */
    fun entryDataOffset(source: RangeSource, entry: ZipEntryInfo): Long {
        val header = source.fetch(entry.localHeaderOffset, 30)
        require(le32(header, 0) == 0x04034b50L) { "Broken ZIP local header for ${entry.name}" }
        return entry.localHeaderOffset + 30 + le16(header, 26) + le16(header, 28)
    }

    // ---------- Listing / inspection ----------

    sealed interface Listing {
        val source: RangeSource
        val totalSize: Long get() = source.totalSize
    }

    /** OTA payload partitions (direct payload.bin or stored inside a zip). */
    data class PayloadListing(
        override val source: RangeSource,
        val manifest: Payload.Manifest,
        val insideZip: Boolean,
    ) : Listing

    /** Plain firmware zip: extract whole entries (.img files etc). */
    data class ZipListing(
        override val source: RangeSource,
        val entries: List<ZipEntryInfo>,
        val note: String? = null,
    ) : Listing

    fun inspect(url: String): Listing {
        val source = HttpRangeSource(url)
        val magic = source.fetch(0, 4)
        if (String(magic, Charsets.US_ASCII) == "CrAU") {
            return PayloadListing(source, parsePayloadAt(source, 0), insideZip = false)
        }
        require(magic[0] == 'P'.code.toByte() && magic[1] == 'K'.code.toByte()) {
            "This link is neither a firmware ZIP nor a payload.bin. " +
                "Paste the direct download link of the ROM zip."
        }
        val entries = parseZipDirectory(source)
        val payloadEntry = entries.firstOrNull {
            it.name == "payload.bin" || it.name.endsWith("/payload.bin")
        }
        if (payloadEntry != null && payloadEntry.method == 0) {
            // Stored payload: range-read header/manifest/partitions in place.
            val base = entryDataOffset(source, payloadEntry)
            return PayloadListing(source, parsePayloadAt(source, base), insideZip = true)
        }
        val sorted = entries.sortedWith(
            compareByDescending<ZipEntryInfo> { it.isImage }.thenBy { it.name },
        )
        return ZipListing(
            source, sorted,
            note = if (payloadEntry != null) {
                "payload.bin in this zip is compressed, so partitions cannot be " +
                    "listed remotely; whole files below can still be extracted."
            } else null,
        )
    }

    /** Parse payload header+manifest at [baseOffset] in the remote file. */
    fun parsePayloadAt(source: RangeSource, baseOffset: Long): Payload.Manifest {
        val header = Payload.parseHeader(source.fetch(baseOffset, 24))
        val manifestBytes = source.fetch(baseOffset + 24, header.manifestSize)
        val dataBase = baseOffset + 24 + header.manifestSize + header.signatureSize
        return Payload.parseManifest(manifestBytes, dataBase)
    }

    // ---------- Extraction ----------

    /**
     * Extract one payload partition to [dest]. Progress reports downloaded
     * bytes (only the partition's blobs, never the whole firmware).
     */
    fun extractPartition(
        listing: PayloadListing,
        partition: Payload.Partition,
        dest: File,
        onDownloaded: (Long) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): Long {
        val downloaded = AtomicLong(0)
        val partFile = File(dest.parentFile, dest.name + ".part")
        try {
            val size = Payload.extractPartitionToFile(
                listing.manifest, partition, partFile,
                openBlob = { op ->
                    val start = listing.manifest.dataBaseOffset + op.dataOffset
                    if (op.dataLength > 16L * 1024 * 1024) {
                        // Big blob: parallel chunks to a temp file first.
                        val tmp = File.createTempFile("sf-blob", ".bin", dest.parentFile)
                        try {
                            RandomAccessFile(tmp, "rw").use { raf ->
                                raf.setLength(op.dataLength)
                                listing.source.downloadTo(start, op.dataLength, raf, 0,
                                    onBytes = { n -> onDownloaded(downloaded.addAndGet(n)) },
                                    cancelled = cancelled)
                            }
                        } catch (e: Exception) {
                            tmp.delete()
                            throw e
                        }
                        val stream = tmp.inputStream()
                        object : FilterInputStream(stream) {
                            override fun close() {
                                try { super.close() } finally { tmp.delete() }
                            }
                        }
                    } else {
                        listing.source.openStream(start, op.dataLength,
                            onBytes = { n -> onDownloaded(downloaded.addAndGet(n)) },
                            cancelled = cancelled)
                    }
                },
                cancelled = cancelled,
            )
            dest.delete()
            require(partFile.renameTo(dest)) { "Could not save ${dest.absolutePath}" }
            return size
        } catch (e: Exception) {
            partFile.delete()
            throw e
        }
    }

    /** Extract one whole ZIP entry to [dest], CRC-verified. */
    fun extractZipEntry(
        listing: ZipListing,
        entry: ZipEntryInfo,
        dest: File,
        onDownloaded: (Long) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): Long {
        require(entry.method in intArrayOf(0, 8, 12)) {
            "${entry.name} uses ZIP compression method ${entry.method}, not supported here"
        }
        val dataStart = entryDataOffset(listing.source, entry)
        dest.parentFile?.mkdirs()
        val compressedTmp = File.createTempFile("sf-entry", ".bin", dest.parentFile)
        val partFile = File(dest.parentFile, dest.name + ".part")
        try {
            RandomAccessFile(compressedTmp, "rw").use { raf ->
                raf.setLength(entry.compressedSize)
                listing.source.downloadTo(dataStart, entry.compressedSize, raf, 0,
                    onBytes = onDownloaded, cancelled = cancelled)
            }
            val crc = CRC32()
            var written = 0L
            compressedTmp.inputStream().use { raw ->
                val decoded: InputStream = when (entry.method) {
                    0 -> raw
                    8 -> InflaterInputStream(raw, Inflater(true))
                    12 -> org.apache.commons.compress.compressors.bzip2
                        .BZip2CompressorInputStream(raw)
                    else -> throw IOException("Unsupported method ${entry.method}")
                }
                partFile.outputStream().use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        if (cancelled()) throw IOException("Cancelled")
                        val r = decoded.read(buf)
                        if (r < 0) break
                        out.write(buf, 0, r)
                        crc.update(buf, 0, r)
                        written += r
                    }
                }
            }
            require(written == entry.size) {
                "${entry.name}: expected ${entry.size} bytes, extracted $written"
            }
            require(crc.value == entry.crc) { "${entry.name}: CRC32 mismatch, download corrupted" }
            dest.delete()
            require(partFile.renameTo(dest)) { "Could not save ${dest.absolutePath}" }
            return written
        } catch (e: Exception) {
            partFile.delete()
            throw e
        } finally {
            compressedTmp.delete()
        }
    }

    /** Safe file name for a partition / zip entry inside SuperFlasher folder. */
    fun outputName(raw: String, isPartition: Boolean): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "firmware" }
        return if (isPartition && !base.lowercase().endsWith(".img")) "$base.img" else base
    }
}
