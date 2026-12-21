package com.shivrajtode.superflasher.engine

import android.content.Context
import java.io.File
import java.util.Base64
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher

/**
 * Real ADB wire protocol over USB bulk endpoints (no adb binary).
 * One reader dispatches packets to streams; callers wait on their own stream.
 * Header: 6 little-endian u32: command, arg0, arg1, dataLength,
 * dataCheck (sum of payload bytes), magic = command xor 0xffffffff.
 */
class AdbException(message: String) : IOException(message)
class AdbUnauthorizedException(message: String) : IOException(message)

class AdbKeyStore private constructor(
    val privateKey: RSAPrivateKey,
    val publicKey: RSAPublicKey,
) {
    constructor(context: Context) : this(loadOrCreate(context))

    private constructor(pair: Pair<RSAPrivateKey, RSAPublicKey>) : this(pair.first, pair.second)

    companion object {
        /** In-memory keypair (unit tests). */
        fun ephemeral(): AdbKeyStore {
            val gen = KeyPairGenerator.getInstance("RSA")
            gen.initialize(2048)
            val pair = gen.generateKeyPair()
            return AdbKeyStore(pair.private as RSAPrivateKey, pair.public as RSAPublicKey)
        }

        /**
         * Non-root RSA identity, generated once and persisted in app-private
         * storage (filesDir, owner-only). Same key every run, so the target
         * shows the "Allow USB debugging?" RSA prompt only the first time
         * and remembers this host afterwards. Root/Shizuku never use this:
         * the bundled adb binary manages its own key there.
         */
        private fun loadOrCreate(context: Context): Pair<RSAPrivateKey, RSAPublicKey> {
            val privFile = File(context.filesDir, "adbkey.pkcs8")
            val pubFile = File(context.filesDir, "adbkey.pub.x509")
            if (privFile.exists() && pubFile.exists()) {
                try {
                    val kf = KeyFactory.getInstance("RSA")
                    return (kf.generatePrivate(PKCS8EncodedKeySpec(privFile.readBytes())) as RSAPrivateKey) to
                        (kf.generatePublic(X509EncodedKeySpec(pubFile.readBytes())) as RSAPublicKey)
                } catch (e: Exception) {
                    // Corrupt/truncated key files: regenerate below instead
                    // of failing every Non-root connection forever.
                }
            }
            val gen = KeyPairGenerator.getInstance("RSA")
            gen.initialize(2048)
            val pair = gen.generateKeyPair()
            writePrivate(privFile, pair.private.encoded)
            writePrivate(pubFile, pair.public.encoded)
            return (pair.private as RSAPrivateKey) to (pair.public as RSAPublicKey)
        }

        private fun writePrivate(file: File, bytes: ByteArray) {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeBytes(bytes)
            tmp.setReadable(false, false); tmp.setWritable(false, false)
            tmp.setReadable(true, true); tmp.setWritable(true, true)
            if (!tmp.renameTo(file)) {
                file.writeBytes(bytes)
                tmp.delete()
            }
            file.setReadable(false, false); file.setWritable(false, false)
            file.setReadable(true, true); file.setWritable(true, true)
        }
    }

    /** PKCS#1 v1.5 signature of the 20-byte AUTH token (SHA-1 DigestInfo + token). */
    fun signToken(token: ByteArray): ByteArray {
        val prefix = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02,
            0x1a, 0x05, 0x00, 0x04, 0x14,
        )
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, privateKey)
        return cipher.doFinal(prefix + token)
    }

    /** MD5 fingerprint of the adb public-key struct, as shown on the
     *  target's "Allow USB debugging?" prompt (colon-separated hex). */
    fun fingerprint(): String {
        val digest = java.security.MessageDigest.getInstance("MD5")
            .digest(adbPublicKeyStruct())
        return digest.joinToString(":") { "%02X".format(it) }
    }

    /** mincrypt RSAPublicKey struct bytes (524) sent to adbd. */
    fun adbPublicKeyStruct(): ByteArray {
        val modulus = publicKey.modulus
        val exponent = publicKey.publicExponent.toInt()
        val words = 64
        val two32 = BigInteger.ONE.shiftLeft(32)
        val n0 = modulus.mod(two32)
        val n0inv = two32.subtract(n0.modInverse(two32)).mod(two32)
        val rr = BigInteger.ONE.shiftLeft(4096).mod(modulus)
        val buf = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(words)
        buf.putInt(n0inv.toInt())
        putWords(buf, modulus, words)
        putWords(buf, rr, words)
        buf.putInt(exponent)
        return buf.array()
    }

    /** adb public key line: base64(struct) + " user@host". */
    fun adbPublicKeyLine(): ByteArray {
        val b64 = Base64.getEncoder().encodeToString(adbPublicKeyStruct())
        return "$b64 superflasher@android".toByteArray(Charsets.UTF_8)
    }

    private fun putWords(buf: ByteBuffer, value: BigInteger, words: Int) {
        var v = value
        val mask = BigInteger.valueOf(0xFFFFFFFFL)
        repeat(words) {
            buf.putInt(v.and(mask).toInt())
            v = v.shiftRight(32)
        }
    }
}

class AdbConnection(
    private val link: AdbLink,
    private val keyStore: AdbKeyStore,
    private val log: (String) -> Unit = {},
) {
    var banner: String = ""
        private set
    var peerMaxData: Int = 4096
        private set
    @Volatile var closed = false
        private set
    @Volatile var cancelCheck: () -> Boolean = { false }
    @Volatile private var connected = false
    @Volatile private var readerThread: Thread? = null
    val isAlive: Boolean get() = !closed && connected && readerThread?.isAlive == true

    private val sessionLock = Any()
    private val streams = ConcurrentHashMap<Int, Stream>()
    // Shared by handshake and reader so a partial or coalesced packet is never lost.
    private var receiveBuffer = ByteArray(64 * 1024)
    private var receiveStart = 0
    private var receiveEnd = 0

    private data class Message(val command: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    private fun checkCancellation(cancelled: () -> Boolean = { false }) {
        if (Thread.currentThread().isInterrupted || cancelCheck() || cancelled()) {
            throw AdbException("Cancelled")
        }
    }

    private fun deadlineAfter(timeoutMs: Int) = System.nanoTime() + timeoutMs.toLong() * 1_000_000
    private fun remainingMs(deadline: Long) =
        ((deadline - System.nanoTime() + 999_999) / 1_000_000).coerceAtLeast(0)

    @Synchronized
    private fun send(command: Int, arg0: Int, arg1: Int, data: ByteArray = ByteArray(0)) {
        if (closed) throw AdbException("ADB session closed")
        val check = data.fold(0) { acc, b -> acc + (b.toInt() and 0xFF) }
        val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        header.putInt(command); header.putInt(arg0); header.putInt(arg1)
        header.putInt(data.size); header.putInt(check); header.putInt(command xor -1)
        try {
            // Header and payload MUST be separate USB bulk transfers:
            // the device-side FunctionFS gadget reads the 24-byte header
            // first, then the payload; one combined transfer loses the
            // payload bytes past the header read and minadbd/adbd then
            // closes or desyncs (vc23 Non-root sideload died instantly
            // with "ADB connection closed" after the USB popup). The
            // AOSP host adb writes header and payload separately too.
            if (!link.bulkWrite(header.array())) {
                throw AdbException(
                    "ADB write failed sending ${commandName(command)} header",
                )
            }
            if (data.isNotEmpty() && !link.bulkWrite(data)) {
                throw AdbException(
                    "ADB write failed sending ${commandName(command)} payload of ${data.size} bytes",
                )
            }
        } catch (e: Exception) {
            val failure = AdbException(e.message ?: "ADB write failed")
            failSession(failure)
            throw failure
        }
    }

    private fun commandName(command: Int): String = when (command) {
        CNXN -> "CNXN"; AUTH -> "AUTH"; OPEN -> "OPEN"
        OKAY -> "OKAY"; WRTE -> "WRTE"; CLSE -> "CLSE"
        else -> "0x" + command.toString(16)
    }

    private fun bufferedMessage(): Message? {
        if (receiveEnd - receiveStart < 24) return null
        val bb = ByteBuffer.wrap(receiveBuffer, receiveStart, 24).order(ByteOrder.LITTLE_ENDIAN)
        val command = bb.int; val arg0 = bb.int; val arg1 = bb.int
        val length = bb.int; val check = bb.int; val magic = bb.int
        if (magic != (command xor -1)) throw AdbException("Bad ADB magic")
        if (length < 0 || length > MAX_PACKET_DATA) throw AdbException("Bad ADB length $length")
        if (receiveEnd - receiveStart < 24 + length) return null
        val data = receiveBuffer.copyOfRange(receiveStart + 24, receiveStart + 24 + length)
        receiveStart += 24 + length
        if (receiveStart == receiveEnd) { receiveStart = 0; receiveEnd = 0 }
        if (check != 0) {
            val sum = data.fold(0) { acc, b -> acc + (b.toInt() and 0xFF) }
            if (sum != check) log("ADB checksum mismatch (${command.toString(16)}); accepting valid frame")
        }
        return Message(command, arg0, arg1, data)
    }

    /** One short read; incomplete frames remain buffered for the next slice. */
    private fun receive(timeoutMs: Int): Message? {
        bufferedMessage()?.let { return it }
        val bytes = link.readSome(timeoutMs) ?: throw AdbException("ADB connection closed")
        if (bytes.isEmpty()) return null
        val buffered = receiveEnd - receiveStart
        if (receiveBuffer.size - receiveEnd < bytes.size) {
            val target = if (buffered + bytes.size > receiveBuffer.size) {
                ByteArray(maxOf(receiveBuffer.size * 2, buffered + bytes.size))
            } else receiveBuffer
            System.arraycopy(receiveBuffer, receiveStart, target, 0, buffered)
            receiveBuffer = target
            receiveStart = 0
            receiveEnd = buffered
        }
        System.arraycopy(bytes, 0, receiveBuffer, receiveEnd, bytes.size)
        receiveEnd += bytes.size
        return bufferedMessage()
    }

    /** CNXN + AUTH handshake. Throws AdbUnauthorizedException if not approved. */
    @Synchronized
    fun connect() {
        checkCancellation()
        if (closed) throw AdbException("ADB session closed")
        if (isAlive) return
        try {
            // AOSP host banner ends "features=...;" + NUL; older
            // recovery daemons parse the banner strictly and can drop
            // a connection whose banner is not NUL-terminated.
            send(
                CNXN, VERSION, MAX_DATA,
                "host::features=shell_v2,cmd,stat_v2,ls_v2,fixed_push_mkdir,sendrecv_v2;\u0000"
                    .toByteArray(Charsets.UTF_8),
            )
            var sentSignature = false
            var sentPubKey = false
            val deadline = deadlineAfter(90_000)
            while (true) {
                checkCancellation()
                if (closed) throw AdbException("ADB session closed")
                val left = remainingMs(deadline)
                if (left <= 0) break
                val msg = receive(minOf(500L, left).toInt()) ?: continue
                checkCancellation()
                when (msg.command) {
                    CNXN -> {
                        peerMaxData = if (msg.arg1 in 1024..MAX_PACKET_DATA) msg.arg1 else 4096
                        banner = String(msg.data, Charsets.UTF_8).trimEnd('\u0000')
                        log("ADB connected: $banner")
                        synchronized(sessionLock) {
                            if (closed) throw AdbException("ADB session closed")
                            connected = true
                            readerThread = Thread({ readerLoop() }, "ADB-reader").apply {
                                isDaemon = true
                                start()
                            }
                        }
                        return
                    }
                    AUTH -> {
                        if (msg.arg0 != AUTH_TOKEN) throw AdbException("Unexpected AUTH type ${msg.arg0}")
                        when {
                            !sentSignature -> {
                                sentSignature = true
                                send(AUTH, AUTH_SIGNATURE, 0, keyStore.signToken(msg.data))
                            }
                            !sentPubKey -> {
                                sentPubKey = true
                                log("Target does not know this host yet. On the target tap Allow in " +
                                    "\"Allow USB debugging?\" (tick \"Always allow from this computer\"). " +
                                    "RSA key fingerprint: ${keyStore.fingerprint()}")
                                send(AUTH, AUTH_RSAPUBLICKEY, 0, keyStore.adbPublicKeyLine() + byteArrayOf(0))
                            }
                            else -> throw AdbUnauthorizedException(
                                "Target did not approve this computer. Accept the RSA prompt on the target and retry.",
                            )
                        }
                    }
                    CLSE, OKAY, WRTE -> log("Ignoring stale ADB packet during connect: ${msg.command.toString(16)}")
                    // STLS (0x534c5453): Android 11+ Wireless debugging
                    // wants TLS. Plain protocol cannot continue; the
                    // Wireless screen pairs/connects via bundled adb.
                    0x534c5453 -> throw AdbException(
                        "This is a Wireless debugging (TLS) port. Pair first " +
                            "in Tools > Wireless ADB (QR code or pairing code), then connect.")
                    else -> throw AdbException("Unexpected ADB command during connect: ${msg.command.toString(16)}")
                }
            }
            throw AdbUnauthorizedException("ADB authorization timed out. Accept the RSA prompt on the target and retry.")
        } catch (e: Exception) {
            failSession(AdbException(e.message ?: "ADB handshake failed"))
            throw e
        }
    }

    private fun readerLoop() {
        try {
            while (!closed) {
                val msg = receive(500)
                if (msg != null) {
                    if (msg.command == OKAY || msg.command == WRTE || msg.command == CLSE) {
                        val stream = streams[msg.arg1]
                        if (stream == null) {
                            log("Ignoring stale ADB packet ${msg.command.toString(16)} for stream ${msg.arg1}")
                        } else {
                            stream.handle(msg.command, msg.arg0, msg.data)
                        }
                    } else {
                        log("Ignoring ADB command ${msg.command.toString(16)} after connect")
                    }
                }
                for (stream in streams.values) {
                    if (stream.closeGraceExpired()) streams.remove(stream.localId, stream)
                }
            }
        } catch (e: Throwable) {
            if (!closed) {
                try { log("ADB reader stopped: ${e.message}") } catch (_: Throwable) {}
                failSession(AdbException(e.message ?: "ADB reader failed"))
            }
        }
    }

    inner class Stream(val localId: Int, remoteId: Int) {
        @Volatile var remoteId: Int = remoteId
            private set
        @Volatile var streamClosed = false
            private set
        internal var operationCancelCheck: () -> Boolean = { false }
        private val monitor = Object()
        private val writeLock = Any()
        private val chunks = ArrayDeque<ByteArray>()
        @Volatile private var failure: AdbException? = null
        private var opened = remoteId != 0
        private var acknowledged = false
        private var closeSent = false
        private var closeDeadline = Long.MAX_VALUE
        private var pending: ByteArray = ByteArray(0)
        private var pendingPos = 0

        private fun checkFailure() {
            checkCancellation(operationCancelCheck)
            failure?.let { throw it }
        }

        private fun waitSlice(left: Long) {
            try {
                monitor.wait(minOf(100L, left))
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw AdbException("Cancelled")
            }
        }

        private fun await(timeoutMs: Int, description: String, ready: () -> Boolean) {
            val deadline = deadlineAfter(timeoutMs)
            synchronized(monitor) {
                while (true) {
                    checkFailure()
                    if (ready()) return
                    if (streamClosed) throw AdbException(description)
                    val left = remainingMs(deadline)
                    if (left <= 0) throw AdbException("ADB stream timeout: $description")
                    waitSlice(left)
                }
            }
        }

        internal fun awaitOpen(destination: String, timeoutMs: Int = 30_000) {
            await(timeoutMs, "Device refused service: $destination") { opened }
        }

        /** True once peer answered (OKAY/CLSE/failure) or timeout passes. */
        internal fun awaitAnswered(timeoutMs: Int): Boolean {
            val deadline = deadlineAfter(timeoutMs)
            synchronized(monitor) {
                while (!opened && !streamClosed && failure == null) {
                    checkCancellation(operationCancelCheck)
                    val left = remainingMs(deadline)
                    if (left <= 0) return false
                    waitSlice(left)
                }
                return true
            }
        }

        internal fun handle(command: Int, peerId: Int, data: ByteArray) {
            synchronized(monitor) {
                if (remoteId != 0 && peerId != remoteId && !(command == CLSE && peerId == 0)) {
                    log("Ignoring stale ADB packet for stream $localId from peer $peerId")
                    return
                }
                if (remoteId == 0) remoteId = peerId
                when (command) {
                    OKAY -> { opened = true; acknowledged = true }
                    WRTE -> if (!streamClosed) { opened = true; chunks.addLast(data) }
                    CLSE -> streamClosed = true
                }
                monitor.notifyAll()
            }
            when (command) {
                WRTE -> send(OKAY, localId, peerId)
                CLSE -> {
                    close()
                    streams.remove(localId, this)
                }
            }
        }

        internal fun fail(reason: AdbException) {
            synchronized(monitor) {
                if (failure == null) failure = reason
                streamClosed = true
                chunks.clear()
                monitor.notifyAll()
            }
        }

        internal fun closeGraceExpired(): Boolean = synchronized(monitor) {
            closeSent && remainingMs(closeDeadline) <= 0
        }

        /** Write all data, honouring OKAY flow control per chunk. */
        fun write(data: ByteArray, off: Int = 0, len: Int = data.size - off) {
            require(off >= 0 && len >= 0 && off <= data.size - len)
            synchronized(writeLock) {
                checkFailure()
                var sent = 0
                while (sent < len) {
                    synchronized(monitor) {
                        checkFailure()
                        if (streamClosed) throw AdbException("Stream closed by device")
                        acknowledged = false
                    }
                    val chunk = minOf(peerMaxData, 64 * 1024, len - sent)
                    send(WRTE, localId, remoteId, data.copyOfRange(off + sent, off + sent + chunk))
                    // Recovery can pause acks for a long time while writing
                    // a partition; 60s declared live sideloads dead.
                    await(180_000, "Stream closed while waiting for write acknowledgement") { acknowledged }
                    sent += chunk
                }
            }
        }

        /** Next chunk of stream data, or null on CLSE. */
        fun readChunk(timeoutMs: Int = 60_000): ByteArray? {
            checkFailure()
            if (pendingPos < pending.size) {
                val out = pending.copyOfRange(pendingPos, pending.size)
                pending = ByteArray(0); pendingPos = 0
                return out
            }
            val deadline = deadlineAfter(timeoutMs)
            synchronized(monitor) {
                while (true) {
                    checkFailure()
                    if (chunks.isNotEmpty()) return chunks.removeFirst()
                    if (streamClosed) return null
                    val left = remainingMs(deadline)
                    if (left <= 0) throw AdbException("ADB stream read timeout")
                    waitSlice(left)
                }
            }
        }

        fun readExact(n: Int, timeoutMs: Int = 60_000): ByteArray {
            require(n >= 0)
            checkFailure()
            val out = ByteArray(n)
            var got = 0
            val deadline = deadlineAfter(timeoutMs)
            while (got < n) {
                checkFailure()
                if (pendingPos < pending.size) {
                    val take = minOf(n - got, pending.size - pendingPos)
                    System.arraycopy(pending, pendingPos, out, got, take)
                    pendingPos += take; got += take
                    if (pendingPos >= pending.size) { pending = ByteArray(0); pendingPos = 0 }
                    continue
                }
                val left = remainingMs(deadline)
                if (left <= 0) throw AdbException("ADB stream read timeout ($got/$n bytes)")
                val chunk = readChunk(minOf(left, Int.MAX_VALUE.toLong()).toInt())
                    ?: throw AdbException("Stream closed ($got/$n bytes)")
                val take = minOf(n - got, chunk.size)
                System.arraycopy(chunk, 0, out, got, take)
                got += take
                if (take < chunk.size) {
                    pending = chunk.copyOfRange(take, chunk.size); pendingPos = 0
                }
            }
            return out
        }

        fun readAll(timeoutMs: Int = 120_000): ByteArray {
            val chunks = mutableListOf<ByteArray>()
            while (true) {
                val c = readChunk(timeoutMs) ?: break
                chunks += c
            }
            val total = chunks.sumOf { it.size }
            val out = ByteArray(total)
            var pos = 0
            for (c in chunks) { System.arraycopy(c, 0, out, pos, c.size); pos += c.size }
            return out
        }

        fun close() {
            val sendClose = synchronized(monitor) {
                streamClosed = true
                monitor.notifyAll()
                if (closeSent) false else {
                    closeSent = true
                    closeDeadline = deadlineAfter(2_000)
                    true
                }
            }
            if (sendClose && !closed) {
                try { send(CLSE, localId, remoteId) } catch (e: Exception) { /* session already failed */ }
            }
        }
    }

    fun openStream(destination: String): Stream = startStream(destination)

    private fun startStream(
        destination: String,
        cancelled: () -> Boolean = { false },
        waitForOpen: Boolean = true,
    ): Stream {
        checkCancellation(cancelled)
        val stream = Stream(nextLocalId.getAndIncrement(), 0).apply { operationCancelCheck = cancelled }
        synchronized(sessionLock) {
            if (!isAlive) throw AdbException("ADB session is not connected")
            streams[stream.localId] = stream
        }
        try {
            send(OPEN, stream.localId, 0, destination.toByteArray(Charsets.UTF_8) + byteArrayOf(0))
            if (waitForOpen) stream.awaitOpen(destination)
            return stream
        } catch (e: Exception) {
            stream.close()
            throw e
        }
    }

    fun abortCurrentStreams() {
        val current = synchronized(sessionLock) { streams.values.toList() }
        for (stream in current) stream.fail(AdbException("Cancelled"))
        for (stream in current) stream.close()
    }

    private fun failSession(reason: AdbException) {
        synchronized(sessionLock) {
            if (closed) return
            closed = true
            connected = false
            for (stream in streams.values) stream.fail(reason)
            streams.clear()
        }
        try {
            link.close()
        } finally {
            val reader = readerThread
            if (reader !== Thread.currentThread()) reader?.interrupt()
        }
    }

    fun shell(command: String, timeoutMs: Int = 120_000): String {
        val stream = openStream("shell:$command")
        try {
            return String(stream.readAll(timeoutMs), Charsets.UTF_8)
        } finally {
            stream.close()
        }
    }

    fun reboot(mode: String) {
        // Send reboot service, then WAIT for the peer to answer/disconnect.
        // Closing the link immediately after OPEN raced adbd and the reboot
        // never happened. OKAY, CLSE, or a dropped link all mean it acted.
        val destination = if (mode.isEmpty()) "reboot:" else "reboot:$mode"
        try {
            val stream = startStream(destination, waitForOpen = false)
            val answered = try {
                stream.awaitAnswered(5_000)
            } catch (e: AdbException) {
                if (e.message == "Cancelled") throw e
                true // link dropped while waiting = device rebooting
            }
            log(if (answered) "$destination accepted by device" else "$destination sent (no reply in 5s)")
        } catch (e: AdbException) {
            if (e.message == "Cancelled") throw e
            // Write failure here usually means the device already dropped
            // the link to reboot; surface it in log, treat as sent.
            log("$destination: ${e.message}")
        } finally {
            closeSession()
        }
    }

    // ---- sync protocol (push/pull/list) ----

    data class SyncEntry(val name: String, val mode: Int, val size: Long, val mtime: Long) {
        val isDir: Boolean get() = (mode and 0xF000) == 0x4000
    }

    private fun syncHeader(id: String, value: Int): ByteArray {
        val bb = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        bb.put(id.toByteArray(Charsets.US_ASCII)); bb.putInt(value)
        return bb.array()
    }

    private fun syncRequest(stream: Stream, id: String, path: String) {
        val p = path.toByteArray(Charsets.UTF_8)
        stream.write(syncHeader(id, p.size) + p)
    }

    private fun readSyncId(stream: Stream): Pair<String, Int> {
        val h = stream.readExact(8)
        val id = String(h, 0, 4, Charsets.US_ASCII)
        val value = ByteBuffer.wrap(h, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        return id to value
    }

    fun syncList(path: String): List<SyncEntry> {
        val stream = openStream("sync:")
        try {
            syncRequest(stream, "LIST", path)
            val out = mutableListOf<SyncEntry>()
            while (true) {
                val (id, mode) = readSyncId(stream)
                when (id) {
                    "DENT" -> {
                        val rest = stream.readExact(12)
                        val bb = ByteBuffer.wrap(rest).order(ByteOrder.LITTLE_ENDIAN)
                        val size = bb.int.toLong() and 0xFFFFFFFFL
                        val mtime = bb.int.toLong() and 0xFFFFFFFFL
                        val nameLen = bb.int
                        val name = String(stream.readExact(nameLen), Charsets.UTF_8)
                        if (name != "." && name != "..") out += SyncEntry(name, mode, size, mtime)
                    }
                    "DONE" -> { stream.readExact(12); return out }
                    "FAIL" -> {
                        val msg = String(stream.readExact(mode), Charsets.UTF_8)
                        throw AdbException("LIST failed: $msg")
                    }
                    else -> throw AdbException("Unexpected sync reply $id")
                }
            }
        } finally {
            stream.close()
        }
    }

    fun syncPush(
        input: InputStream,
        size: Long,
        remotePath: String,
        mode: Int = 0x81A4, // regular file 0644
        progress: (Long, Long) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
    ) {
        val stream = startStream("sync:", cancelled)
        var sent = 0L
        try {
            syncRequest(stream, "SEND", "$remotePath,$mode")
            val buf = ByteArray(64 * 1024)
            while (true) {
                checkCancellation(cancelled)
                val r = input.read(buf)
                if (r < 0) break
                if (r == 0) continue
                try {
                    stream.write(syncHeader("DATA", r) + buf.copyOf(r))
                } catch (e: AdbException) {
                    throw AdbException("Push failed at $sent/$size bytes to $remotePath: ${e.message}")
                }
                sent += r
                progress(sent, size)
            }
            stream.write(syncHeader("DONE", (System.currentTimeMillis() / 1000).toInt()))
            val (id, value) = readSyncId(stream)
            when (id) {
                "OKAY" -> Unit
                "FAIL" -> throw AdbException("Push failed: " + String(stream.readExact(value), Charsets.UTF_8))
                else -> throw AdbException("Unexpected sync reply $id")
            }
        } finally {
            stream.close()
        }
    }

    fun syncPull(
        remotePath: String,
        output: OutputStream,
        progress: (Long) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): Long {
        val stream = startStream("sync:", cancelled)
        try {
            syncRequest(stream, "RECV", remotePath)
            var total = 0L
            while (true) {
                checkCancellation(cancelled)
                val (id, value) = readSyncId(stream)
                when (id) {
                    "DATA" -> {
                        val data = stream.readExact(value)
                        output.write(data)
                        total += data.size
                        progress(total)
                    }
                    "DONE" -> return total
                    "FAIL" -> throw AdbException("Pull failed: " + String(stream.readExact(value), Charsets.UTF_8))
                    else -> throw AdbException("Unexpected sync reply $id")
                }
            }
        } finally {
            stream.close()
        }
    }

    /**
     * Recovery sideload-host protocol: device requests blocks by 8-digit
     * decimal block number; host serves each block from the zip file.
     * Recovery ends with DONEDONE (success) or FAILFAIL (aborted) as an
     * 8-char message, or simply closes the stream. Old recoveries refuse
     * sideload-host with CLSE; those get legacy sequential `sideload:<size>`.
     * Returns true only on explicit DONEDONE.
     */
    fun sideload(
        file: File,
        progress: (Long, Long) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
    ): Boolean {
        val blockSize = 64 * 1024
        val size = file.length()
        log("Sideload started: ${PushProgress.fmtBytes(size)} to send")
        val stream = try {
            startStream("sideload-host:$size:$blockSize", cancelled)
        } catch (e: AdbException) {
            if (e.message?.startsWith("Device refused") == true) {
                log("Recovery refused sideload-host; trying legacy sideload service")
                return legacySideload(file, progress, cancelled)
            }
            throw e
        }
        try {
            RandomAccessFile(file, "r").use { raf ->
                // Unique blocks only: FUSE requests out of order and
                // re-requests, so highest-offset read ~100% instantly.
                val tracker = SideloadProgress(size, blockSize)
                var text = ""
                while (true) {
                    checkCancellation(cancelled)
                    val request = try {
                        stream.readChunk(300_000)
                    } catch (e: AdbException) {
                        if (tracker.allServed && e.message?.contains("timeout") == true) {
                            log("All sideload blocks served; device still installing")
                            return false
                        }
                        throw e
                    } ?: break
                    text += String(request, Charsets.US_ASCII)
                    while (text.length >= 8) {
                        checkCancellation(cancelled)
                        val blockText = text.substring(0, 8)
                        text = text.substring(8)
                        when (blockText) {
                            "DONEDONE" -> {
                                progress(size, size)
                                log("Recovery confirmed: sideload installed")
                                return true
                            }
                            "FAILFAIL" -> throw AdbException(
                                "Recovery aborted sideload (FAILFAIL). Check the target screen for the error.",
                            )
                        }
                        val block = blockText.toLongOrNull()
                            ?: throw AdbException("Bad sideload block request: $blockText")
                        val offset = block * blockSize
                        if (block < 0 || offset >= size) throw AdbException("Sideload block out of range: $block")
                        val len = minOf(blockSize.toLong(), size - offset).toInt()
                        val data = ByteArray(len)
                        raf.seek(offset)
                        raf.readFully(data)
                        stream.write(data)
                        if (tracker.markServed(block)) {
                            progress(tracker.servedBytes, size)
                        }
                    }
                }
                log("Sideload stream closed by device (sent ${PushProgress.fmtBytes(tracker.servedBytes)} of ${PushProgress.fmtBytes(size)})")
                if (tracker.servedBlocks == 0L) {
                    log("No blocks were requested; trying legacy sideload service")
                    return legacySideload(file, progress, cancelled)
                }
                return false
            }
        } finally {
            stream.close()
        }
    }

    /** Pre-5.0 recovery: sequential `sideload:<size>` stream, ack per chunk. */
    private fun legacySideload(
        file: File,
        progress: (Long, Long) -> Unit,
        cancelled: () -> Boolean,
    ): Boolean {
        val size = file.length()
        val stream = startStream("sideload:$size", cancelled)
        try {
            var sent = 0L
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    checkCancellation(cancelled)
                    val r = input.read(buf)
                    if (r < 0) break
                    if (r == 0) continue
                    stream.write(buf, 0, r)
                    sent += r
                    progress(sent, size)
                }
            }
            log("Legacy sideload sent ${PushProgress.fmtBytes(sent)}")
            return false
        } finally {
            stream.close()
        }
    }

    fun closeSession() = failSession(AdbException("ADB session closed"))

    fun close() = closeSession()

    companion object {
        // Avoid matching a delayed packet to a new connection's first stream.
        private val nextLocalId = AtomicInteger(1)
        private const val MAX_PACKET_DATA = 4 * 1024 * 1024
        private const val CNXN = 0x4e584e43
        private const val AUTH = 0x48545541
        private const val OPEN = 0x4e45504f
        private const val OKAY = 0x59414b4f
        private const val WRTE = 0x45545257
        private const val CLSE = 0x45534c43
        private const val AUTH_TOKEN = 1
        private const val AUTH_SIGNATURE = 2
        private const val AUTH_RSAPUBLICKEY = 3
        private const val VERSION = 0x01000000
        private const val MAX_DATA = 256 * 1024
    }
}
