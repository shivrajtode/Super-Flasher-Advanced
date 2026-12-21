package com.shivrajtode.superflasher.engine

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Real fastboot protocol over USB bulk endpoints (no fastboot binary).
 * Host sends ASCII command (no NUL); device replies packets starting with
 * OKAY / FAIL / INFO / TEXT / DATA<8 hex digits>.
 */
class FastbootException(message: String) : IOException(message)

class FastbootConnection(
    private val link: AdbLink,
    private val log: (String) -> Unit = {},
) {
    @Volatile var closed = false
        private set

    private fun readResponse(timeoutMs: Int = 60_000): String {
        val buf = ByteArray(256)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val left = (deadline - System.currentTimeMillis()).toInt()
            if (left <= 0) throw FastbootException("Fastboot response timeout")
            val n = link.bulkRead(buf, left)
            if (n > 0) return String(buf, 0, n, Charsets.US_ASCII)
        }
    }

    /**
     * Send a command and consume INFO/TEXT until OKAY/FAIL/DATA.
     * Returns OKAY payload, or "DATA:<size>" marker for data phase.
     */
    fun command(cmd: String, timeoutMs: Int = 120_000): String {
        if (!link.bulkWrite(cmd.toByteArray(Charsets.US_ASCII))) {
            throw FastbootException("USB write failed for command: $cmd")
        }
        while (true) {
            val resp = readResponse(timeoutMs)
            when {
                resp.startsWith("INFO") -> log(resp.substring(4).trim())
                resp.startsWith("TEXT") -> log(resp.substring(4).trim())
                resp.startsWith("OKAY") -> return resp.substring(4)
                resp.startsWith("FAIL") ->
                    throw FastbootException(resp.substring(4).trim().ifBlank { "command failed: $cmd" })
                resp.startsWith("DATA") -> return resp
                else -> log("fastboot: $resp")
            }
        }
    }

    fun getvar(name: String): String? = try {
        command("getvar:$name", 15_000).trim().ifBlank { null }
    } catch (e: Exception) {
        null
    }

    fun getvarAll(): Map<String, String> {
        val out = linkedMapOf<String, String>()
        try {
            if (!link.bulkWrite("getvar:all".toByteArray(Charsets.US_ASCII))) return out
            while (true) {
                val resp = readResponse(15_000)
                when {
                    resp.startsWith("INFO") -> {
                        val line = resp.substring(4).trim()
                        val idx = line.indexOf(':')
                        if (idx > 0) out[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
                    }
                    resp.startsWith("OKAY") -> {
                        val rest = resp.substring(4).trim()
                        val idx = rest.indexOf(':')
                        if (idx > 0) out[rest.substring(0, idx).trim()] = rest.substring(idx + 1).trim()
                        return out
                    }
                    resp.startsWith("FAIL") -> return out
                    else -> Unit
                }
            }
        } catch (e: Exception) {
            log("getvar:all failed: ${e.message}")
        }
        return out
    }

    fun isUserspaceFastboot(): Boolean =
        getvar("is-userspace") == "yes" || getvar("version-fastboot") != null

    fun maxDownloadSize(): Long {
        val raw = getvar("max-download-size") ?: return DEFAULT_MAX_DOWNLOAD
        val cleaned = raw.trim().removePrefix("0x")
        return cleaned.toLongOrNull(16) ?: raw.toLongOrNull() ?: DEFAULT_MAX_DOWNLOAD
    }

    /** download:<size> then stream exactly size bytes. Real progress. */
    fun download(
        size: Long,
        input: InputStream,
        progress: (Long, Long) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
    ) {
        val resp = command("download:%08x".format(size), 30_000)
        if (!resp.startsWith("DATA")) throw FastbootException("Expected DATA, got: $resp")
        val buf = ByteArray(256 * 1024)
        var sent = 0L
        while (sent < size) {
            if (cancelled()) throw FastbootException("Cancelled")
            val want = minOf(buf.size.toLong(), size - sent).toInt()
            val r = input.read(buf, 0, want)
            if (r < 0) throw FastbootException("Image stream ended early ($sent/$size)")
            if (r == 0) continue
            if (!link.bulkWrite(buf.copyOf(r), 30_000)) throw FastbootException("USB write failed during download")
            sent += r
            progress(sent, size)
        }
        // Final OKAY/FAIL after data phase.
        while (true) {
            val r = readResponse(120_000)
            when {
                r.startsWith("INFO") || r.startsWith("TEXT") -> log(r.substring(4).trim())
                r.startsWith("OKAY") -> return
                r.startsWith("FAIL") -> throw FastbootException(r.substring(4).trim().ifBlank { "download failed" })
                else -> log("fastboot: $r")
            }
        }
    }

    fun flash(partition: String) { command("flash:$partition", 600_000) }

    /**
     * fastboot fetch:<partition> — supported on some devices (Pixel-style).
     * Returns bytes written, or throws if the device refuses (FAIL).
     */
    fun fetch(partition: String, output: java.io.OutputStream,
              progress: (Long, Long) -> Unit = { _, _ -> },
              cancelled: () -> Boolean = { false }): Long {
        val resp = command("fetch:$partition", 60_000)
        if (!resp.startsWith("DATA")) throw FastbootException("fetch not supported: $resp")
        val size = resp.substring(4).trim().toLongOrNull(16)
            ?: throw FastbootException("Bad fetch DATA size: $resp")
        var got = 0L
        while (got < size) {
            if (cancelled()) throw FastbootException("Cancelled")
            val want = minOf(256 * 1024L, size - got).toInt()
            val data = link.readExact(want, 60_000)
            output.write(data)
            got += data.size
            progress(got, size)
        }
        while (true) {
            val r = readResponse(60_000)
            when {
                r.startsWith("INFO") || r.startsWith("TEXT") -> log(r.substring(4).trim())
                r.startsWith("OKAY") -> return size
                r.startsWith("FAIL") -> throw FastbootException(r.substring(4).trim().ifBlank { "fetch failed" })
                else -> log("fastboot: $r")
            }
        }
    }
    fun erase(partition: String) { command("erase:$partition", 300_000) }
    fun reboot() { try { command("reboot", 15_000) } catch (e: Exception) { log("reboot sent") } }
    fun rebootBootloader() { try { command("reboot-bootloader", 15_000) } catch (e: Exception) { log("reboot-bootloader sent") } }
    fun rebootFastbootd() { try { command("reboot-fastboot", 30_000) } catch (e: Exception) { log("reboot-fastboot sent") } }
    fun rebootRecovery() { try { command("reboot-recovery", 15_000) } catch (e: Exception) { log("reboot-recovery sent") } }
    fun continueBoot() { command("continue", 30_000) }
    fun setActive(slot: String) { command("set_active:$slot", 60_000) }
    fun rawCommand(cmd: String): String = command(cmd, 120_000)

    /**
     * Flash an image file (raw or sparse) to a partition, streaming.
     * Images larger than max-download-size are split into sparse sub-images
     * with DONT_CARE prefix blocks so each download fits.
     */
    fun flashImage(
        partition: String,
        file: File,
        progress: (Long, Long, String) -> Unit = { _, _, _ -> },
        cancelled: () -> Boolean = { false },
    ) {
        val expanded = SparseImage.expandedSize(file)
        val maxDl = maxDownloadSize()
        log("Flashing ${file.name} (${expanded} bytes expanded) to $partition, max-download=$maxDl")
        if (expanded <= maxDl) {
            SparseImage.openExpandedStream(file).use { input ->
                download(expanded, input, { done, total -> progress(minOf(done, FlashProgress.writingDone(total)), total, "Downloading") }, cancelled)
            }
            // Writing is not done: 99% until the bootloader OKAYs the
            // flash (vc28 — was 100% before writing even started).
            progress(FlashProgress.writingDone(expanded), expanded, FlashProgress.writingLabel(partition))
            flash(partition)
            progress(expanded, expanded, "Flashed $partition")
            return
        }
        // Split into sparse sub-images.
        val blkSz = 4096L
        val overhead = 28L + 12 + 12 // file header + dont-care chunk + raw chunk headers
        var pieceData = (maxDl - overhead) / blkSz * blkSz
        if (pieceData <= 0) throw FastbootException("max-download-size too small: $maxDl")
        var offset = 0L
        SparseImage.openExpandedStream(file).use { expandedStream ->
            val piece = ByteArray(pieceData.toInt())
            while (offset < expanded) {
                if (cancelled()) throw FastbootException("Cancelled")
                val want = minOf(pieceData, expanded - offset).toInt()
                var got = 0
                while (got < want) {
                    val r = expandedStream.read(piece, got, want - got)
                    if (r < 0) throw FastbootException("Expanded stream ended early")
                    got += r
                }
                val sub = buildSparseSubImage(offset, piece, want, blkSz)
                download(
                    sub.size.toLong(), sub.inputStream(),
                    { done, _ -> progress(offset + minOf(done, want.toLong()), expanded, "Downloading") },
                    cancelled,
                )
                progress(
                    minOf(offset + want, FlashProgress.writingDone(expanded)),
                    expanded, FlashProgress.writingLabel(partition),
                )
                flash(partition)
                offset += want
            }
        }
        progress(expanded, expanded, "Flashed $partition")
    }

    /** Sparse image: DONT_CARE for [offset] bytes, then RAW [data]. */
    private fun buildSparseSubImage(offset: Long, data: ByteArray, dataLen: Int, blkSz: Long): ByteArray {
        val skipBlocks = offset / blkSz
        val rawBlocks = (dataLen + blkSz - 1) / blkSz
        val paddedRaw = (rawBlocks * blkSz).toInt()
        val totalBlks = skipBlocks + rawBlocks
        val chunks = if (skipBlocks > 0) 2 else 1
        val out = ByteBuffer.allocate(28 + chunks * 12 + paddedRaw).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(0xed26ff3a.toInt()); out.putShort(1); out.putShort(0)
        out.putShort(28); out.putShort(12)
        out.putInt(blkSz.toInt()); out.putInt(totalBlks.toInt()); out.putInt(chunks); out.putInt(0)
        if (skipBlocks > 0) {
            out.putShort(0xcac3.toShort()); out.putShort(0)
            out.putInt(skipBlocks.toInt()); out.putInt(12)
        }
        out.putShort(0xcac1.toShort()); out.putShort(0)
        out.putInt(rawBlocks.toInt()); out.putInt(12 + paddedRaw)
        out.put(data, 0, dataLen)
        repeat(paddedRaw - dataLen) { out.put(0) }
        return out.array()
    }

    fun close() {
        closed = true
        link.close()
    }

    companion object {
        private const val DEFAULT_MAX_DOWNLOAD = 256L * 1024 * 1024
    }
}
