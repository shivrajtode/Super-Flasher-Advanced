package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.core.Mode
import com.shivrajtode.superflasher.core.Payload
import com.shivrajtode.superflasher.core.RemoteFirmware
import com.shivrajtode.superflasher.core.RootPatch
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Local HTTP range server + crafted OTA fixtures: no network, no device. */
class RemoteFirmwareTest {

    // ---------- tiny HTTP range server ----------
    class RangeServer(private val files: Map<String, ByteArray>) {
        val bytesServed = AtomicLong(0)
        val flakyHits = java.util.concurrent.atomic.AtomicInteger(0)
        private val socket = ServerSocket(0)
        @Volatile private var running = true
        val base = "http://127.0.0.1:${socket.localPort}"
        private val thread = Thread {
            while (running) {
                try {
                    val client = socket.accept()
                    Thread { handle(client) }.start()
                } catch (e: Exception) {
                    if (running) throw e
                }
            }
        }.apply { isDaemon = true; start() }

        private fun handle(client: java.net.Socket) {
            client.use { sock ->
                val reader = sock.getInputStream().bufferedReader()
                val requestLine = reader.readLine() ?: return
                var range: String? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) break
                    if (line.startsWith("Range:", true)) range = line.substringAfter(':').trim()
                }
                val path = requestLine.split(' ')[1]
                val out = sock.getOutputStream()
                if (path == "/flaky.zip" && flakyHits.incrementAndGet() <= 3) {
                    // Flaky CDN edge: ignore Range, answer 200 full body.
                    val body = files.values.first()
                    out.write(
                        ("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(),
                    )
                    out.write(body); out.flush(); return
                }
                if (path == "/norange.zip") {
                    val body = files.values.first()
                    out.write(
                        ("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(),
                    )
                    out.write(body)
                    out.flush()
                    return
                }
                val body = files[path]
                if (body == null || range == null) {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    out.flush()
                    return
                }
                val spec = range.removePrefix("bytes=")
                val start = spec.substringBefore('-').toLong()
                val end = spec.substringAfter('-').toLong().coerceAtMost(body.size - 1L)
                val len = (end - start + 1).toInt()
                bytesServed.addAndGet(len.toLong())
                out.write(
                    ("HTTP/1.1 206 Partial Content\r\n" +
                        "Content-Range: bytes $start-$end/${body.size}\r\n" +
                        "Content-Length: $len\r\nConnection: close\r\n\r\n").toByteArray(),
                )
                out.write(body, start.toInt(), len)
                out.flush()
            }
        }

        fun close() {
            running = false
            socket.close()
        }
    }

    // ---------- payload fixture ----------
    private fun varint(v: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var x = v
        while (true) {
            val b = (x and 0x7F).toInt()
            x = x ushr 7
            if (x == 0L) { out.write(b); break }
            out.write(b or 0x80)
        }
        return out.toByteArray()
    }

    private fun fieldVarint(num: Int, v: Long) = varint((num shl 3).toLong()) + varint(v)
    private fun fieldBytes(num: Int, b: ByteArray) =
        varint(((num shl 3) or 2).toLong()) + varint(b.size.toLong()) + b

    private fun extent(start: Long, blocks: Long) =
        fieldVarint(1, start) + fieldVarint(2, blocks)

    private fun operation(type: Int, offset: Long, length: Long, extents: List<ByteArray>): ByteArray {
        var out = fieldVarint(1, type.toLong()) + fieldVarint(2, offset) + fieldVarint(3, length)
        extents.forEach { out += fieldBytes(6, it) }
        return out
    }

    private fun partition(
        name: String,
        image: ByteArray,
        ops: List<ByteArray>,
    ): ByteArray {
        val hash = MessageDigest.getInstance("SHA-256").digest(image)
        val info = fieldVarint(1, image.size.toLong()) + fieldBytes(2, hash)
        var out = fieldBytes(1, name.toByteArray()) + fieldBytes(7, info)
        ops.forEach { out += fieldBytes(8, it) }
        return out
    }

    /** payload.bin: boot (REPLACE_XZ) + vbmeta (REPLACE) + big system (REPLACE). */
    private fun makePayload(): Triple<ByteArray, ByteArray, ByteArray> {
        val block = 4096
        val bootImage = ByteArray(block * 4) { (it % 251).toByte() }
        val vbmetaImage = ByteArray(block) { 0x5A }
        val systemImage = ByteArray(block * 800) { (it % 13).toByte() } // ~3.2 MB, never fetched
        val bootXz = ByteArrayOutputStream().also { out ->
            org.tukaani.xz.XZOutputStream(out, org.tukaani.xz.LZMA2Options()).use {
                it.write(bootImage)
            }
        }.toByteArray()
        val blobs = bootXz + vbmetaImage + systemImage
        val bootOp = operation(8, 0, bootXz.size.toLong(), listOf(extent(0, 4)))
        val vbmetaOp = operation(0, bootXz.size.toLong(), vbmetaImage.size.toLong(), listOf(extent(0, 1)))
        val systemOp = operation(
            0, (bootXz.size + vbmetaImage.size).toLong(),
            systemImage.size.toLong(), listOf(extent(0, 800)),
        )
        val manifest = fieldVarint(3, block.toLong()) + fieldVarint(12, 0) +
            fieldBytes(13, partition("boot", bootImage, listOf(bootOp))) +
            fieldBytes(13, partition("vbmeta", vbmetaImage, listOf(vbmetaOp))) +
            fieldBytes(13, partition("system", systemImage, listOf(systemOp)))
        val header = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN)
            .put("CrAU".toByteArray()).putLong(2).putLong(manifest.size.toLong()).putInt(0)
            .array()
        return Triple(header + manifest + blobs, bootImage, vbmetaImage)
    }

    private fun zipOf(entries: List<Triple<String, ByteArray, Int>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, data, method) in entries) {
                val entry = ZipEntry(name)
                entry.method = method
                if (method == ZipEntry.STORED) {
                    entry.size = data.size.toLong()
                    entry.compressedSize = data.size.toLong()
                    entry.crc = CRC32().apply { update(data) }.value
                }
                zip.putNextEntry(entry)
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test fun shizukuLabelSaysBeta() {
        assertEquals("Shizuku (Beta)", Mode.SHIZUKU.label)
    }

    @Test fun outputNamesAreSafe() {
        assertEquals("boot.img", RemoteFirmware.outputName("boot", true))
        assertEquals("boot.img", RemoteFirmware.outputName("images/boot.img", false))
        assertEquals("a_b.img", RemoteFirmware.outputName("../a b.img", false))
    }

    @Test fun otaZipExtractsOnlySelectedPartition() {
        val (payload, bootImage, _) = makePayload()
        val zip = zipOf(
            listOf(
                Triple("payload.bin", payload, ZipEntry.STORED),
                Triple("payload_properties.txt", "x".toByteArray(), ZipEntry.DEFLATED),
            ),
        )
        val server = RangeServer(mapOf("/rom.zip" to zip))
        val dir = java.nio.file.Files.createTempDirectory("sf-test").toFile()
        try {
            val listing = RemoteFirmware.inspect("${server.base}/rom.zip")
            assertTrue(listing is RemoteFirmware.PayloadListing)
            val payloadListing = listing as RemoteFirmware.PayloadListing
            assertEquals(
                listOf("boot", "vbmeta", "system"),
                payloadListing.manifest.partitions.map { it.name },
            )
            val boot = payloadListing.manifest.partitions.first { it.name == "boot" }
            val dest = File(dir, "boot.img")
            RemoteFirmware.extractPartition(payloadListing, boot, dest)
            assertArrayEquals(bootImage, dest.readBytes())
            // Proof: the ~3.2 MB system blob was never downloaded.
            assertTrue(
                "served ${server.bytesServed.get()} of ${zip.size}",
                server.bytesServed.get() < zip.size / 4,
            )
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test fun directPayloadUrlWorks() {
        val (payload, _, vbmetaImage) = makePayload()
        val server = RangeServer(mapOf("/payload.bin" to payload))
        val dir = java.nio.file.Files.createTempDirectory("sf-test").toFile()
        try {
            val listing = RemoteFirmware.inspect("${server.base}/payload.bin")
                as RemoteFirmware.PayloadListing
            val vbmeta = listing.manifest.partitions.first { it.name == "vbmeta" }
            val dest = File(dir, "vbmeta.img")
            RemoteFirmware.extractPartition(listing, vbmeta, dest)
            assertArrayEquals(vbmetaImage, dest.readBytes())
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test fun plainZipExtractsSingleImgWithParallelChunks() {
        val big = ByteArray(5 * 1024 * 1024).also { Random(42).nextBytes(it) }
        val boot = "BOOTIMG".toByteArray() + ByteArray(1000) { 7 }
        val zip = zipOf(
            listOf(
                Triple("images/system.img", big, ZipEntry.STORED),
                Triple("images/boot.img", boot, ZipEntry.DEFLATED),
                Triple("readme.txt", "hi".toByteArray(), ZipEntry.DEFLATED),
            ),
        )
        val server = RangeServer(mapOf("/fw.zip" to zip))
        val dir = java.nio.file.Files.createTempDirectory("sf-test").toFile()
        try {
            val listing = RemoteFirmware.inspect("${server.base}/fw.zip")
                as RemoteFirmware.ZipListing
            assertEquals("images/boot.img", listing.entries.first().name) // images first, then name
            val system = listing.entries.first { it.name == "images/system.img" }
            val dest = File(dir, "system.img")
            RemoteFirmware.extractZipEntry(listing, system, dest)
            assertArrayEquals(big, dest.readBytes())
            val bootEntry = listing.entries.first { it.name == "images/boot.img" }
            val bootDest = File(dir, "boot.img")
            RemoteFirmware.extractZipEntry(listing, bootEntry, bootDest)
            assertArrayEquals(boot, bootDest.readBytes())
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test fun noRangeServerIsReportedHonestly() {
        val zip = zipOf(listOf(Triple("boot.img", ByteArray(10), ZipEntry.STORED)))
        val server = RangeServer(mapOf("/fw.zip" to zip))
        try {
            RemoteFirmware.inspect("${server.base}/norange.zip")
            fail("expected NoRangeSupport")
        } catch (e: RemoteFirmware.NoRangeSupport) {
            assertTrue(e.message!!.contains("partial"))
        } finally {
            server.close()
        }
    }

    @Test fun flakyRangeServerRetriesUntil206() {
        val (payload, bootImage, _) = makePayload()
        val zip = zipOf(listOf(Triple("payload.bin", payload, ZipEntry.STORED)))
        val server = RangeServer(mapOf("/flaky.zip" to zip))
        val dir = java.nio.file.Files.createTempDirectory("sf-test").toFile()
        try {
            val listing = RemoteFirmware.inspect("${server.base}/flaky.zip")
                as RemoteFirmware.PayloadListing
            val boot = listing.manifest.partitions.first { it.name == "boot" }
            val dest = File(dir, "boot.img")
            RemoteFirmware.extractPartition(listing, boot, dest)
            assertArrayEquals(bootImage, dest.readBytes())
        } finally { server.close(); dir.deleteRecursively() }
    }

    @Test fun payloadHashIsParsedAndVerified() {
        val (payload, bootImage, _) = makePayload()
        val file = File.createTempFile("payload", ".bin")
        try {
            file.writeBytes(payload)
            val manifest = Payload.parse(file)
            val boot = manifest.partitions.first { it.name == "boot" }
            assertEquals(
                MessageDigest.getInstance("SHA-256").digest(bootImage)
                    .joinToString("") { "%02x".format(it) },
                boot.hashHex,
            )
        } finally {
            file.delete()
        }
    }

    /** Live check, only when SF_TEST_ROM_URL is set (real OTA zip link). */
    @Test fun realFirmwareUrlExtractsBoot() {
        val url = System.getenv("SF_TEST_ROM_URL")
        assumeTrue(!url.isNullOrBlank())
        val listing = RemoteFirmware.inspect(url!!)
        println("REAL listing=$listing total=${listing.totalSize}")
        val dir = java.nio.file.Files.createTempDirectory("sf-real").toFile()
        try {
            when (listing) {
                is RemoteFirmware.PayloadListing -> {
                    println("REAL partitions=" + listing.manifest.partitions.joinToString {
                        "${it.name}:${it.sizeBytes}/${it.downloadBytes}"
                    })
                    val part = listing.manifest.partitions
                        .first { it.name == "boot" && it.supported }
                    val dest = File(dir, "boot.img")
                    var downloaded = 0L
                    RemoteFirmware.extractPartition(listing, part, dest,
                        onDownloaded = { downloaded = it })
                    println("REAL boot.img=${dest.length()} downloaded=$downloaded sha=${Payload.sha256Hex(dest)}")
                    assertEquals(part.sizeBytes, dest.length())
                }
                is RemoteFirmware.ZipListing -> {
                    println("REAL entries=" + listing.entries.take(20).joinToString { it.name })
                    val boot = listing.entries.first { it.name == "boot.img" }
                    val dest = File(dir, "boot.img")
                    var downloaded = 0L
                    RemoteFirmware.extractZipEntry(listing, boot, dest,
                        onDownloaded = { downloaded = it })
                    println("REAL boot.img=${dest.length()} downloaded=$downloaded sha=${Payload.sha256Hex(dest)}")
                    assertEquals(boot.size, dest.length())
                    assertTrue(RootPatch.isBootImage(dest))
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
