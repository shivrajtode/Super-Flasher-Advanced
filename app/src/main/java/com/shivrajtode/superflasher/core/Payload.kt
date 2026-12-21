package com.shivrajtode.superflasher.core

import java.io.ByteArrayInputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/**
 * A/B OTA payload.bin inspector/extractor (own implementation of the public
 * payload format: CrAU header + protobuf manifest + data blobs).
 * Supported ops: REPLACE, ZERO, DISCARD, REPLACE_XZ, REPLACE_BZ,
 * REPLACE_BROTLI (type 14 on newer manifests). Incremental ops that need a
 * source partition (SOURCE_COPY, BSDIFF family, MOVE) are reported
 * honestly as unsupported for that partition.
 */
object Payload {

    data class Extent(val startBlock: Long, val numBlocks: Long)
    data class Operation(
        val type: Int,
        val dataOffset: Long,
        val dataLength: Long,
        val dstExtents: List<Extent>,
    ) {
        val typeName: String get() = TYPE_NAMES[type] ?: "TYPE_$type"
        val supported: Boolean get() = type in SUPPORTED
    }
    data class Partition(
        val name: String,
        val sizeBytes: Long,
        val operations: List<Operation>,
        /** SHA-256 of the finished image from PartitionInfo, if present. */
        val hashHex: String? = null,
    ) {
        /** Bytes that must be downloaded from the payload data area. */
        val downloadBytes: Long
            get() = operations.filter { it.type != 6 && it.type != 7 }
                .sumOf { it.dataLength }
        val supported: Boolean get() = operations.all { it.supported }
        val unsupportedOps: List<String>
            get() = operations.filter { !it.supported }.map { it.typeName }.distinct()
    }
    data class Manifest(
        val blockSize: Long,
        val minorVersion: Long,
        val partitions: List<Partition>,
        val dataBaseOffset: Long,
    )

    private val TYPE_NAMES = mapOf(
        0 to "REPLACE", 1 to "REPLACE_BZ", 2 to "MOVE", 3 to "BSDIFF",
        4 to "SOURCE_COPY", 5 to "SOURCE_BSDIFF", 6 to "ZERO", 7 to "DISCARD",
        8 to "REPLACE_XZ", 9 to "PUFFDIFF", 10 to "BROTLI_BSDIFF",
        11 to "ZUCCHINI", 12 to "LZ4DIFF_BSDIFF", 13 to "LZ4DIFF_PUFFDIFF",
        14 to "REPLACE_BROTLI",
    )
    private val SUPPORTED = setOf(0, 1, 6, 7, 8, 14)

    fun zipHasPayload(zip: File): Boolean = try {
        ZipFile(zip).use { it.getEntry("payload.bin") != null }
    } catch (e: Exception) { false }

    fun isPayloadFile(file: File): Boolean = try {
        RandomAccessFile(file, "r").use { raf ->
            val magic = ByteArray(4)
            raf.readFully(magic)
            String(magic, Charsets.US_ASCII) == "CrAU"
        }
    } catch (e: Exception) { false }

    /** Parse header + manifest. [file] must be the payload.bin itself. */
    fun parse(file: File): Manifest {
        RandomAccessFile(file, "r").use { raf ->
            val header = ByteArray(24)
            raf.readFully(header)
            val bb = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
            val magic = String(header.copyOfRange(0, 4), Charsets.US_ASCII)
            require(magic == "CrAU") { "Not a payload.bin (magic $magic)" }
            bb.position(4)
            val version = bb.long
            val manifestSize = bb.long
            require(version == 2L) { "Unsupported payload version $version" }
            require(manifestSize in 1..(64 * 1024 * 1024)) { "Bad manifest size $manifestSize" }
            val sigSize = bb.int.toLong() and 0xFFFFFFFFL
            val manifestBytes = ByteArray(manifestSize.toInt())
            raf.readFully(manifestBytes)
            val dataBase = 24 + manifestSize + sigSize
            return parseManifest(manifestBytes, dataBase)
        }
    }

    // ---- minimal protobuf wire reader ----
    private class ProtoReader(private val bytes: ByteArray) {
        var pos = 0
        fun hasNext() = pos < bytes.size
        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (pos < bytes.size) {
                val b = bytes[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
                require(shift < 64) { "Bad varint" }
            }
            throw IllegalArgumentException("Truncated varint")
        }
        fun tag(): Pair<Int, Int> {
            val v = varint()
            return (v ushr 3).toInt() to (v and 7).toInt()
        }
        fun bytes(): ByteArray {
            val len = varint().toInt()
            require(len >= 0 && pos + len <= bytes.size) { "Bad length-delimited field" }
            val out = bytes.copyOfRange(pos, pos + len)
            pos += len
            return out
        }
        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> pos += 8
                2 -> { val len = varint().toInt(); pos += len }
                5 -> pos += 4
                else -> throw IllegalArgumentException("Bad wire type $wire")
            }
        }
    }

    private fun parseExtent(bytes: ByteArray): Extent {
        val r = ProtoReader(bytes)
        var start = 0L
        var num = 0L
        while (r.hasNext()) {
            val (field, wire) = r.tag()
            when (field) {
                1 -> start = r.varint()
                2 -> num = r.varint()
                else -> r.skip(wire)
            }
        }
        return Extent(start, num)
    }

    private fun parseOperation(bytes: ByteArray): Operation {
        val r = ProtoReader(bytes)
        var type = 0
        var offset = 0L
        var length = 0L
        val dst = mutableListOf<Extent>()
        while (r.hasNext()) {
            val (field, wire) = r.tag()
            when (field) {
                1 -> type = r.varint().toInt()
                2 -> offset = r.varint()
                3 -> length = r.varint()
                6 -> dst += parseExtent(r.bytes())
                else -> r.skip(wire)
            }
        }
        return Operation(type, offset, length, dst)
    }

    private fun parsePartition(bytes: ByteArray, blockSize: Long): Partition {
        val r = ProtoReader(bytes)
        var name = ""
        var newSize = 0L
        var hashHex: String? = null
        val ops = mutableListOf<Operation>()
        while (r.hasNext()) {
            val (field, wire) = r.tag()
            when (field) {
                1 -> name = String(r.bytes(), Charsets.UTF_8)
                7 -> {
                    // PartitionInfo { size=1, hash=2 }
                    val info = ProtoReader(r.bytes())
                    while (info.hasNext()) {
                        val (f, w) = info.tag()
                        when (f) {
                            1 -> newSize = info.varint()
                            2 -> hashHex = info.bytes()
                                .joinToString("") { "%02x".format(it) }
                            else -> info.skip(w)
                        }
                    }
                }
                8 -> ops += parseOperation(r.bytes())
                else -> r.skip(wire)
            }
        }
        if (newSize == 0L && ops.isNotEmpty()) {
            val maxBlock = ops.flatMap { it.dstExtents }
                .maxOfOrNull { it.startBlock + it.numBlocks } ?: 0
            newSize = maxBlock * blockSize
        }
        return Partition(name, newSize, ops, hashHex)
    }

    fun parseManifest(manifestBytes: ByteArray, dataBaseOffset: Long): Manifest {
        // Two passes: block_size may appear after partitions in theory.
        var blockSize = 4096L
        var minor = 0L
        val partitionBlobs = mutableListOf<ByteArray>()
        val r = ProtoReader(manifestBytes)
        while (r.hasNext()) {
            val (field, wire) = r.tag()
            when (field) {
                3 -> blockSize = r.varint()
                12 -> minor = r.varint()
                13 -> partitionBlobs += r.bytes()
                else -> r.skip(wire)
            }
        }
        val partitions = partitionBlobs.map { parsePartition(it, blockSize) }
        return Manifest(blockSize, minor, partitions, dataBaseOffset)
    }

    /**
     * Extract one partition image. Writes sparse-aware: extents are placed
     * at their block offsets, gaps become zeros.
     */
    fun extractPartition(
        payloadFile: File,
        manifest: Manifest,
        partition: Partition,
        output: OutputStream,
        progress: (Long, Long) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
    ): Long {
        require(partition.supported) {
            "Partition ${partition.name} uses unsupported ops: ${partition.unsupportedOps.joinToString()}"
        }
        val blockSize = manifest.blockSize
        val totalBlocks = partition.operations.flatMap { it.dstExtents }
            .maxOfOrNull { it.startBlock + it.numBlocks } ?: 0
        val image = java.io.ByteArrayOutputStream()
        // Build in memory only for reasonable sizes; stream via temp otherwise.
        val tmp = if (totalBlocks * blockSize > 256L * 1024 * 1024) {
            File.createTempFile("payload-part", ".img")
        } else null
        val rafOut = tmp?.let { RandomAccessFile(it, "rw").apply { setLength(totalBlocks * blockSize) } }
        val mem = if (tmp == null) ByteArray((totalBlocks * blockSize).toInt()) else null

        fun writeAt(offset: Long, data: ByteArray, len: Int = data.size) {
            if (rafOut != null) {
                rafOut.seek(offset)
                rafOut.write(data, 0, len)
            } else {
                System.arraycopy(data, 0, mem!!, offset.toInt(), len)
            }
        }

        RandomAccessFile(payloadFile, "r").use { raf ->
            var doneOps = 0
            for (op in partition.operations) {
                if (cancelled()) throw IllegalStateException("Cancelled")
                val dstBytes = op.dstExtents.sumOf { it.numBlocks } * blockSize
                val data: ByteArray = when (op.type) {
                    6, 7 -> ByteArray(0) // ZERO / DISCARD: already zeros
                    else -> {
                        raf.seek(manifest.dataBaseOffset + op.dataOffset)
                        val raw = ByteArray(op.dataLength.toInt())
                        raf.readFully(raw)
                        when (op.type) {
                            0 -> raw
                            8 -> org.tukaani.xz.XZInputStream(ByteArrayInputStream(raw)).readBytes()
                            1 -> org.apache.commons.compress.compressors.bzip2
                                .BZip2CompressorInputStream(ByteArrayInputStream(raw)).readBytes()
                            14 -> org.brotli.dec.BrotliInputStream(ByteArrayInputStream(raw)).readBytes()
                            else -> throw IllegalStateException("Unsupported op ${op.typeName}")
                        }
                    }
                }
                if (op.type != 6 && op.type != 7) {
                    var posInData = 0
                    for (extent in op.dstExtents) {
                        val extentBytes = (extent.numBlocks * blockSize).toInt()
                        val take = minOf(extentBytes, data.size - posInData)
                        if (take > 0) {
                            writeAt(
                                extent.startBlock * blockSize,
                                data.copyOfRange(posInData, posInData + take),
                                take,
                            )
                            posInData += take
                        }
                    }
                    require(posInData.toLong() >= minOf(dstBytes, data.size.toLong())) {
                        "Short data for ${partition.name} op ${op.typeName}"
                    }
                }
                doneOps++
                progress(doneOps.toLong(), partition.operations.size.toLong())
            }
        }
        val size = if (partition.sizeBytes > 0) partition.sizeBytes else totalBlocks * blockSize
        if (rafOut != null && tmp != null) {
            rafOut.close()
            tmp.inputStream().use { input ->
                var remaining = size
                val buf = ByteArray(256 * 1024)
                while (remaining > 0) {
                    val r = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                    if (r < 0) break
                    output.write(buf, 0, r)
                    remaining -= r
                }
            }
            tmp.delete()
        } else {
            output.write(mem!!, 0, size.toInt())
        }
        image.close()
        return size
    }

    /** Header fields from the first 24 bytes (remote range fetch). */
    data class Header(val manifestSize: Long, val signatureSize: Long)

    fun parseHeader(header: ByteArray): Header {
        require(header.size >= 24) { "Short payload header" }
        val magic = String(header.copyOfRange(0, 4), Charsets.US_ASCII)
        require(magic == "CrAU") { "Not a payload.bin (magic $magic)" }
        val bb = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
        bb.position(4)
        val version = bb.long
        val manifestSize = bb.long
        require(version == 2L) { "Unsupported payload version $version" }
        require(manifestSize in 1..(64 * 1024 * 1024)) { "Bad manifest size $manifestSize" }
        val sigSize = bb.int.toLong() and 0xFFFFFFFFL
        return Header(manifestSize, sigSize)
    }

    fun sha256Hex(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val r = input.read(buf)
                if (r < 0) break
                digest.update(buf, 0, r)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Streaming extract to [dest]: blobs come from [openBlob] (local file
     * slice or remote HTTP range), decompression streams straight into the
     * destination extents, so multi-GB system images never sit in memory.
     * Verifies the manifest SHA-256 when present.
     */
    fun extractPartitionToFile(
        manifest: Manifest,
        partition: Partition,
        dest: File,
        openBlob: (Operation) -> java.io.InputStream,
        cancelled: () -> Boolean = { false },
    ): Long {
        require(partition.supported) {
            "Partition ${partition.name} uses unsupported ops: ${partition.unsupportedOps.joinToString()}"
        }
        val blockSize = manifest.blockSize
        val totalBlocks = partition.operations.flatMap { it.dstExtents }
            .maxOfOrNull { it.startBlock + it.numBlocks } ?: 0
        val size = if (partition.sizeBytes > 0) partition.sizeBytes else totalBlocks * blockSize
        dest.parentFile?.mkdirs()
        RandomAccessFile(dest, "rw").use { raf ->
            raf.setLength(0)
            raf.setLength(size) // sparse zeros for ZERO/DISCARD/gaps
            val channel = raf.channel
            for (op in partition.operations) {
                if (cancelled()) throw IllegalStateException("Cancelled")
                if (op.type == 6 || op.type == 7) continue
                val raw = openBlob(op)
                val decoded: java.io.InputStream = when (op.type) {
                    0 -> raw
                    8 -> org.tukaani.xz.XZInputStream(raw)
                    1 -> org.apache.commons.compress.compressors.bzip2
                        .BZip2CompressorInputStream(raw)
                    14 -> org.brotli.dec.BrotliInputStream(raw)
                    else -> throw IllegalStateException("Unsupported op ${op.typeName}")
                }
                decoded.use { input ->
                    var extentIndex = 0
                    var extentPos = 0L // bytes written inside current extent
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        if (cancelled()) throw IllegalStateException("Cancelled")
                        val r = input.read(buf)
                        if (r < 0) break
                        var off = 0
                        while (off < r) {
                            if (extentIndex >= op.dstExtents.size) {
                                off = r // extra padding beyond extents: drop
                                break
                            }
                            val extent = op.dstExtents[extentIndex]
                            val extentBytes = extent.numBlocks * blockSize
                            val take = minOf(extentBytes - extentPos, (r - off).toLong()).toInt()
                            if (take > 0) {
                                val bb = ByteBuffer.wrap(buf, off, take)
                                var pos = extent.startBlock * blockSize + extentPos
                                while (bb.hasRemaining()) pos += channel.write(bb, pos)
                                extentPos += take
                                off += take
                            }
                            if (extentPos >= extentBytes) {
                                extentIndex++
                                extentPos = 0
                            }
                        }
                    }
                }
            }
        }
        val expected = partition.hashHex
        if (!expected.isNullOrBlank() && expected.length == 64) {
            val actual = sha256Hex(dest)
            require(actual.equals(expected, ignoreCase = true)) {
                "SHA-256 mismatch for ${partition.name}: manifest $expected, extracted $actual"
            }
        }
        return size
    }
}
