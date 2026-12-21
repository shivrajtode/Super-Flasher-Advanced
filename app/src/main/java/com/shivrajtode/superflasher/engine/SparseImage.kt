package com.shivrajtode.superflasher.engine

import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Android sparse image (simg) support: detection, header info and a streaming
 * expanded view. Never loads the whole image into RAM.
 */
object SparseImage {
    private const val MAGIC = 0xed26ff3aL
    private const val CHUNK_RAW = 0xcac1
    private const val CHUNK_FILL = 0xcac2
    private const val CHUNK_DONT_CARE = 0xcac3
    private const val CHUNK_CRC32 = 0xcac4

    data class SparseInfo(
        val blkSz: Long,
        val totalBlks: Long,
        val totalChunks: Long,
        val expandedSize: Long,
    )

    private fun le16(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun le32u(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or
            ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24)

    private fun readFully(input: InputStream, n: Int): ByteArray? {
        val buf = ByteArray(n)
        var got = 0
        while (got < n) {
            val r = input.read(buf, got, n - got)
            if (r < 0) return null
            got += r
        }
        return buf
    }

    fun isSparse(file: File): Boolean = try {
        FileInputStream(file).use { input ->
            val b = readFully(input, 4) ?: return@use false
            le32u(b, 0) == MAGIC
        }
    } catch (e: Exception) {
        false
    }

    fun info(file: File): SparseInfo? = try {
        FileInputStream(file).use { input ->
            val h = readFully(input, 28) ?: return@use null
            if (le32u(h, 0) != MAGIC) return@use null
            val blkSz = le32u(h, 12)
            val totalBlks = le32u(h, 16)
            val totalChunks = le32u(h, 20)
            SparseInfo(blkSz, totalBlks, totalChunks, blkSz * totalBlks)
        }
    } catch (e: Exception) {
        null
    }

    fun expandedSize(file: File): Long = info(file)?.expandedSize ?: file.length()

    /** Streaming expanded view of a sparse image; raw files pass through. */
    fun openExpandedStream(file: File): InputStream =
        if (isSparse(file)) ExpandedStream(file) else FileInputStream(file)

    private class ExpandedStream(file: File) : InputStream() {
        private val input = FileInputStream(file)
        private var blkSz = 4096L
        private var chunkHdrSz = 12
        private var chunksLeft = 0L
        private var remainingInChunk = 0L
        private var mode = CHUNK_DONT_CARE
        private var fill = ByteArray(4)
        private var fillPos = 0
        private var closed = false

        init {
            val h = readFully(input, 28) ?: throw EOFException("sparse header truncated")
            if (le32u(h, 0) != MAGIC) throw IOException("not a sparse image")
            val fileHdrSz = le16(h, 8)
            chunkHdrSz = le16(h, 10)
            blkSz = le32u(h, 12)
            chunksLeft = le32u(h, 20)
            if (fileHdrSz > 28) skipFully(fileHdrSz - 28L)
        }

        private fun skipFully(n: Long) {
            var left = n
            val buf = ByteArray(8192)
            while (left > 0) {
                val r = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                if (r < 0) throw EOFException("unexpected EOF in sparse image")
                left -= r
            }
        }

        private fun nextChunk(): Boolean {
            while (true) {
                if (chunksLeft <= 0) return false
                val h = readFully(input, 12) ?: throw EOFException("sparse chunk header truncated")
                if (chunkHdrSz > 12) skipFully((chunkHdrSz - 12).toLong())
                chunksLeft--
                val type = le16(h, 0)
                val chunkSz = le32u(h, 4)
                val totalSz = le32u(h, 8)
                when (type) {
                    CHUNK_RAW, CHUNK_DONT_CARE -> {
                        mode = type
                        remainingInChunk = chunkSz * blkSz
                        if (remainingInChunk > 0) return true
                    }
                    CHUNK_FILL -> {
                        fill = readFully(input, 4) ?: throw EOFException("fill chunk truncated")
                        fillPos = 0
                        mode = type
                        remainingInChunk = chunkSz * blkSz
                        if (remainingInChunk > 0) return true
                    }
                    CHUNK_CRC32 -> {
                        val skip = totalSz - chunkHdrSz
                        if (skip > 0) skipFully(skip)
                    }
                    else -> throw IOException("unknown sparse chunk type 0x${type.toString(16)}")
                }
            }
        }

        override fun read(): Int {
            val one = ByteArray(1)
            val r = read(one, 0, 1)
            return if (r < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (closed) throw IOException("stream closed")
            if (len == 0) return 0
            if (remainingInChunk == 0L && !nextChunk()) return -1
            val want = minOf(len.toLong(), remainingInChunk).toInt()
            val got = when (mode) {
                CHUNK_RAW -> {
                    val r = input.read(b, off, want)
                    if (r < 0) throw EOFException("sparse raw chunk truncated")
                    r
                }
                CHUNK_FILL -> {
                    for (i in 0 until want) {
                        b[off + i] = fill[fillPos]
                        fillPos = (fillPos + 1) and 3
                    }
                    want
                }
                else -> {
                    b.fill(0, off, off + want)
                    want
                }
            }
            remainingInChunk -= got
            return got
        }

        override fun close() {
            closed = true
            input.close()
        }
    }
}
