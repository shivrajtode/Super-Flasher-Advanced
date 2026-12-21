package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.engine.AdbConnection
import com.shivrajtode.superflasher.engine.AdbException
import com.shivrajtode.superflasher.engine.AdbKeyStore
import com.shivrajtode.superflasher.engine.AdbLink
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Fake adbd over an in-memory link: scripted packet replies. */
private class FakeAdbd : AdbLink {
    private val inbound = LinkedBlockingQueue<ByteArray>()
    @Volatile var closedFlag = false
    var zeroChecksum = false
    var hangOpen = false
    var connectCount = 0
    /** Simulate adbd RSA auth: TOKEN -> reject signature -> accept pubkey. */
    var authRequired = false
    var authSignatureSeen = false
    var authPublicKeySeen: ByteArray? = null
    val authToken = ByteArray(20) { it.toByte() }
    /** Simulate transient USB read timeouts/hiccups mid-transfer. */
    var emptyReadsRemaining = 0

    private fun packet(command: Int, arg0: Int, arg1: Int, data: ByteArray = ByteArray(0)): ByteArray {
        val check = if (zeroChecksum) 0 else data.fold(0) { a, b -> a + (b.toInt() and 0xFF) }
        val bb = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(command); bb.putInt(arg0); bb.putInt(arg1)
        bb.putInt(data.size); bb.putInt(check); bb.putInt(command xor -1)
        bb.put(data)
        return bb.array()
    }

    val maxWriteSeen = java.util.concurrent.atomic.AtomicInteger(0)
    var syncBytesReceived = 0L
    var sideloadBytesReceived = 0L
    var legacyBytesReceived = 0L
    private val streamKind = mutableMapOf<Int, String>()
    // vc24: header/payload arrive as separate bulk writes; record sizes
    // and reassemble packets from the byte stream like a real gadget.
    val writeSizes = mutableListOf<Int>()
    var cnxnBanner: ByteArray? = null
    private var rxBuffer = ByteArray(0)
    // Fake minadbd sideload-host state.
    private var slFileSize = 0L
    private var slBlockSize = 0
    private var slPlan: List<Long> = emptyList()
    private var slPlanIndex = 0
    private val slCurrent = java.io.ByteArrayOutputStream()
    val slBlocks = mutableMapOf<Long, ByteArray>()

    override fun bulkWrite(data: ByteArray, timeoutMs: Int): Boolean {
        if (closedFlag) return false
        writeSizes += data.size
        maxWriteSeen.accumulateAndGet(data.size) { a, b -> maxOf(a, b) }
        rxBuffer += data
        while (rxBuffer.size >= 24) {
            val len = ByteBuffer.wrap(rxBuffer, 12, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (rxBuffer.size < 24 + len) break
            val packetBytes = rxBuffer.copyOfRange(0, 24 + len)
            rxBuffer = rxBuffer.copyOfRange(24 + len, rxBuffer.size)
            handlePacket(packetBytes)
        }
        return true
    }

    private fun handlePacket(data: ByteArray) {
        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val command = bb.int; val arg0 = bb.int; val arg1 = bb.int
        val len = bb.int
        val payload = data.copyOfRange(24, 24 + len)
        when (command) {
            AUTH -> {
                when (arg0) {
                    2 -> { // AUTH_SIGNATURE: unknown host, ask again
                        authSignatureSeen = true
                        inbound.put(packet(AUTH, 1, 0, authToken))
                    }
                    3 -> { // AUTH_RSAPUBLICKEY: user approved, connect
                        authPublicKeySeen = payload
                        inbound.put(packet(CNXN, 0x01000000, 256 * 1024, "device::ro.product.name=tulip".toByteArray()))
                    }
                }
            }
            CNXN -> {
                connectCount++
                cnxnBanner = payload
                if (authRequired) {
                    inbound.put(packet(AUTH, 1, 0, authToken))
                } else {
                // Stale packets from a previous session, then real CNXN.
                inbound.put(packet(CLSE, 55, 7))
                inbound.put(packet(OKAY, 56, 8))
                inbound.put(packet(WRTE, 57, 9, "stale".toByteArray()))
                inbound.put(packet(CNXN, 0x01000000, 256 * 1024, "device::ro.product.name=tulip".toByteArray()))
                }
            }
            OPEN -> {
                if (!hangOpen) {
                    val remote = 100 + arg0
                    val dest = String(payload, Charsets.UTF_8).trimEnd('\u0000')
                    streamKind[arg0] = dest
                    when {
                        dest.startsWith("sideload-host:") -> {
                            val parts = dest.removePrefix("sideload-host:").split(":")
                            slFileSize = parts[0].toLong(); slBlockSize = parts[1].toInt()
                            val blocks = (slFileSize + slBlockSize - 1) / slBlockSize
                            // FUSE reads block 0, then the zip footer (last
                            // block), then the rest in order.
                            slPlan = (listOf(0L, blocks - 1) + (1 until blocks - 1)).distinct()
                            slPlanIndex = 0; slCurrent.reset(); slBlocks.clear()
                            inbound.put(packet(OKAY, remote, arg0))
                            inbound.put(packet(WRTE, remote, arg0,
                                "%08d".format(slPlan[0]).toByteArray()))
                        }
                        dest.startsWith("sideload:") -> inbound.put(packet(OKAY, remote, arg0))
                        dest.startsWith("sync:") -> inbound.put(packet(OKAY, remote, arg0))
                        dest.startsWith("reboot:") -> inbound.put(packet(CLSE, remote, arg0))
                        else -> {
                            // WRTE before OKAY, then OKAY, then CLSE (shell output + exit).
                            inbound.put(packet(WRTE, remote, arg0, "hello\n".toByteArray()))
                            inbound.put(packet(OKAY, remote, arg0))
                            inbound.put(packet(CLSE, remote, arg0))
                        }
                    }
                }
            }
            WRTE -> {
                val remote = 100 + arg0
                // Flow-control ack for every WRTE.
                inbound.put(packet(OKAY, remote, arg0))
                if (streamKind[arg0]?.startsWith("sideload-host:") == true) {
                    sideloadBytesReceived += len
                    slCurrent.write(payload)
                    val block = slPlan[slPlanIndex]
                    val expected = minOf(slBlockSize.toLong(),
                        slFileSize - block * slBlockSize).toInt()
                    if (slCurrent.size() >= expected) {
                        slBlocks[block] = slCurrent.toByteArray()
                        slCurrent.reset()
                        slPlanIndex++
                        if (slPlanIndex >= slPlan.size) {
                            inbound.put(packet(WRTE, remote, arg0, "DONEDONE".toByteArray()))
                        } else {
                            inbound.put(packet(WRTE, remote, arg0,
                                "%08d".format(slPlan[slPlanIndex]).toByteArray()))
                        }
                    }
                }
                if (streamKind[arg0]?.startsWith("sideload:") == true &&
                    streamKind[arg0]?.startsWith("sideload-host:") != true) {
                    legacyBytesReceived += len
                }
                if (streamKind[arg0]?.startsWith("sync:") == true) {
                    // Walk sync frames inside the payload.
                    var pos = 0
                    while (pos + 8 <= payload.size) {
                        val id = String(payload, pos, 4, Charsets.US_ASCII)
                        val v = ByteBuffer.wrap(payload, pos + 4, 4)
                            .order(ByteOrder.LITTLE_ENDIAN).int
                        when (id) {
                            "LIST" -> {
                                // DENT dir + DENT file + DONE, one WRTE.
                                val out = java.io.ByteArrayOutputStream()
                                fun dent(name: String, mode: Int, size: Int) {
                                    val nb = name.toByteArray(Charsets.UTF_8)
                                    val bb = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                                    bb.put("DENT".toByteArray(Charsets.US_ASCII)); bb.putInt(mode)
                                    bb.putInt(size); bb.putInt(1700000000); bb.putInt(nb.size)
                                    out.write(bb.array()); out.write(nb)
                                }
                                dent("Download", 0x41ED, 4096)
                                dent("rom.zip", 0x81A4, 2157535905L.toInt())
                                val done = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                                done.put("DONE".toByteArray(Charsets.US_ASCII))
                                repeat(4) { done.putInt(0) }
                                out.write(done.array())
                                inbound.put(packet(WRTE, remote, arg0, out.toByteArray()))
                                pos += 8 + v
                            }
                            "SEND" -> pos += 8 + v
                            "DATA" -> { syncBytesReceived += v; pos += 8 + v }
                            "DONE" -> {
                                val ok = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                                ok.put("OKAY".toByteArray(Charsets.US_ASCII)); ok.putInt(0)
                                inbound.put(packet(WRTE, remote, arg0, ok.array()))
                                pos += 8
                            }
                            else -> break
                        }
                    }
                }
            }
            else -> Unit // OKAY/CLSE from host: no reply
        }
    }

    override fun bulkRead(buffer: ByteArray, timeoutMs: Int): Int {
        val chunk = readSome(timeoutMs) ?: return -1
        if (chunk.isEmpty()) return 0
        val take = minOf(buffer.size, chunk.size)
        System.arraycopy(chunk, 0, buffer, 0, take)
        if (take < chunk.size) inbound.put(chunk.copyOfRange(take, chunk.size))
        return take
    }

    private var leftover: ByteArray = ByteArray(0)

    override fun readSome(timeoutMs: Int): ByteArray? {
        if (closedFlag) return null
        if (emptyReadsRemaining > 0) {
            emptyReadsRemaining--
            Thread.sleep(10)
            return ByteArray(0)
        }
        if (leftover.isNotEmpty()) {
            val out = leftover; leftover = ByteArray(0); return out
        }
        val first = inbound.poll(timeoutMs.toLong(), TimeUnit.MILLISECONDS) ?: return ByteArray(0)
        // Coalesce everything queued: exercises framing across packet joins.
        var all = first
        while (true) {
            val next = inbound.poll() ?: break
            all += next
        }
        // Split at an awkward boundary: exercises partial-packet framing.
        if (all.size > 10) {
            leftover = all.copyOfRange(10, all.size)
            return all.copyOfRange(0, 10)
        }
        return all
    }

    override fun readExact(n: Int, timeoutMs: Int): ByteArray {
        val out = ByteArray(n); var got = 0
        val deadline = System.currentTimeMillis() + timeoutMs
        while (got < n) {
            val left = (deadline - System.currentTimeMillis()).toInt()
            if (left <= 0) throw IOException("timeout")
            val chunk = readSome(left) ?: throw IOException("closed")
            if (chunk.isEmpty()) continue
            val take = minOf(n - got, chunk.size)
            System.arraycopy(chunk, 0, out, got, take); got += take
            if (take < chunk.size) leftover = chunk.copyOfRange(take, chunk.size) + leftover
        }
        return out
    }

    override fun close() { closedFlag = true }

    companion object {
        const val CNXN = 0x4e584e43
        const val OPEN = 0x4e45504f
        const val OKAY = 0x59414b4f
        const val WRTE = 0x45545257
        const val CLSE = 0x45534c43
        const val AUTH = 0x48545541
    }
}

class AdbProtocolTest {
    private fun connected(fake: FakeAdbd): AdbConnection {
        val conn = AdbConnection(fake, AdbKeyStore.ephemeral())
        conn.connect()
        return conn
    }

    @Test
    fun stalePacketsDuringConnectAreIgnored() {
        val fake = FakeAdbd()
        val conn = connected(fake)
        assertTrue(conn.isAlive)
        assertTrue(conn.banner.contains("tulip"))
        conn.closeSession()
    }

    @Test
    fun sequentialShellsReuseOneConnection() {
        val fake = FakeAdbd()
        val conn = connected(fake)
        assertEquals("hello\n", conn.shell("pm list packages -s"))
        assertEquals("hello\n", conn.shell("ls -1 /dev/block/by-name"))
        assertEquals(1, fake.connectCount)
        conn.closeSession()
    }

    @Test
    fun zeroChecksumAccepted() {
        val fake = FakeAdbd().apply { zeroChecksum = true }
        val conn = connected(fake)
        assertEquals("hello\n", conn.shell("id"))
        conn.closeSession()
    }

    @Test
    fun syncPushLargeFileWithAckFlow() {
        val fake = FakeAdbd()
        val conn = connected(fake)
        val data = ByteArray(300_000) { (it % 251).toByte() }
        var lastProgress = 0L
        conn.syncPush(
            java.io.ByteArrayInputStream(data), data.size.toLong(),
            "/data/local/tmp/superflasher-install.apk",
            progress = { done, _ -> lastProgress = done },
        )
        assertEquals(data.size.toLong(), fake.syncBytesReceived)
        assertEquals(data.size.toLong(), lastProgress)
        // No single ADB packet may exceed 64 KiB payload + header.
        assertTrue(fake.maxWriteSeen.get() <= 64 * 1024 + 24 + 8)
        conn.closeSession()
    }

    @Test
    fun sideloadServesBlocksAndDonedoneIsSuccess() {
        // Fake minadbd: requests blocks 0, last, 1, 2 (FUSE-style),
        // verifies every served block, ends with DONEDONE.
        val fake = FakeAdbd()
        val conn = connected(fake)
        val content = ByteArray(200_000) { (it % 253).toByte() }
        val zip = java.io.File.createTempFile("rom", ".zip")
        zip.writeBytes(content)
        var lastProgress = 0L
        val done = conn.sideload(zip, progress = { d, _ -> lastProgress = d })
        assertTrue(done)
        assertEquals(content.size.toLong(), fake.sideloadBytesReceived)
        assertEquals(zip.length(), lastProgress)
        val rebuilt = java.io.ByteArrayOutputStream()
        for (block in fake.slBlocks.keys.sorted()) rebuilt.write(fake.slBlocks[block])
        assertTrue(content.contentEquals(rebuilt.toByteArray()))
        zip.delete()
        conn.closeSession()
    }

    @Test
    fun cnxnHeaderAndPayloadAreSeparateWritesWithTerminatedBanner() {
        // vc24: combined header+payload bulk transfer desynced minadbd;
        // banner must end ";"+NUL like the AOSP host banner.
        val fake = FakeAdbd()
        val conn = connected(fake)
        assertEquals(24, fake.writeSizes[0]) // CNXN header alone
        val banner = fake.cnxnBanner!!
        assertEquals(fake.writeSizes[1], banner.size) // payload alone
        assertEquals(0, banner.last().toInt())
        assertTrue(String(banner, Charsets.UTF_8).contains("features="))
        assertTrue(String(banner, Charsets.UTF_8).contains(";\u0000"))
        conn.closeSession()
    }

    @Test
    fun sideloadSurvivesTransientEmptyReads() {
        val fake = FakeAdbd()
        val conn = connected(fake)
        // USB hiccups during block serving: many empty reads in a row.
        fake.emptyReadsRemaining = 40
        val zip = java.io.File.createTempFile("rom", ".zip")
        zip.writeBytes(ByteArray(100_000) { (it % 253).toByte() })
        val done = conn.sideload(zip)
        assertTrue(done)
        assertEquals(zip.length(), fake.sideloadBytesReceived)
        zip.delete()
        conn.closeSession()
    }

    @Test
    fun retryTransientRecoversAndNeverResendsPartial() {
        var calls = 0
        val recovered = com.shivrajtode.superflasher.engine.retryTransient(sleep = {}) {
            calls++
            if (calls < 3) -1 else 512
        }
        assertEquals(512, recovered)
        assertEquals(3, calls)
        // Partial positive result returns at once (caller advances by it).
        calls = 0
        val partial = com.shivrajtode.superflasher.engine.retryTransient(sleep = {}) {
            calls++
            100
        }
        assertEquals(100, partial)
        assertEquals(1, calls)
        // Persistent failure gives up after the attempt budget.
        calls = 0
        val dead = com.shivrajtode.superflasher.engine.retryTransient(sleep = {}) {
            calls++
            -1
        }
        assertEquals(-1, dead)
        assertEquals(4, calls)
    }

    @Test
    fun rebootDisconnectIsSuccess() {
        val fake = FakeAdbd()
        val conn = connected(fake)
        conn.reboot("recovery") // fake replies CLSE; must not throw
        assertTrue(!conn.isAlive)
    }

    @Test
    fun cancelDuringBlockedOpenIsInstant() {
        val fake = FakeAdbd().apply { hangOpen = true }
        val conn = connected(fake)
        val start = System.currentTimeMillis()
        conn.cancelCheck = { System.currentTimeMillis() - start > 300 }
        try {
            conn.shell("reboot recovery")
            fail("expected cancellation")
        } catch (e: AdbException) {
            assertTrue(e.message!!.contains("Cancel"))
            assertTrue(System.currentTimeMillis() - start < 5_000)
        } finally {
            conn.closeSession()
        }
    }

    @Test fun rsaSignTokenVerifiesWithPublicKey() {
        val ks = AdbKeyStore.ephemeral()
        val token = ByteArray(20) { (it * 7).toByte() }
        val sig = ks.signToken(token)
        assertEquals(256, sig.size)
        val cipher = javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, ks.publicKey)
        val plain = cipher.doFinal(sig)
        // SHA-1 DigestInfo prefix + token, exactly what adbd verifies.
        assertEquals(15 + 20, plain.size)
        assertTrue(plain.copyOfRange(15, plain.size).contentEquals(token))
    }

    @Test fun adbPublicKeyFormatAndFingerprint() {
        val ks = AdbKeyStore.ephemeral()
        val struct = ks.adbPublicKeyStruct()
        assertEquals(524, struct.size)
        val bb = ByteBuffer.wrap(struct).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(64, bb.getInt(0)) // modulus words (2048-bit)
        assertEquals(65537, bb.getInt(520)) // exponent
        val line = String(ks.adbPublicKeyLine(), Charsets.UTF_8)
        assertTrue(line.endsWith(" superflasher@android"))
        val decoded = java.util.Base64.getDecoder().decode(line.substringBefore(' '))
        assertTrue(decoded.contentEquals(struct))
        assertTrue(ks.fingerprint().matches(Regex("([0-9A-F]{2}:){15}[0-9A-F]{2}")))
    }

    @Test fun unauthorizedFlowSendsSignatureThenPublicKey() {
        val fake = FakeAdbd().apply { authRequired = true }
        val conn = AdbConnection(fake, AdbKeyStore.ephemeral())
        conn.connect() // must survive TOKEN -> reject -> RSAPUBLICKEY -> CNXN
        assertTrue(fake.authSignatureSeen)
        val pub = fake.authPublicKeySeen!!
        assertEquals(0, pub.last().toInt()) // NUL-terminated key line
        assertTrue(String(pub, Charsets.UTF_8).contains("superflasher@android"))
    }

    @Test
    fun syncListParsesDentEntries() {
        val fake = FakeAdbd()
        val conn = connected(fake)
        val entries = conn.syncList("/sdcard")
        assertEquals(listOf("Download", "rom.zip"), entries.map { it.name })
        assertTrue(entries[0].isDir)
        assertEquals(2157535905L, entries[1].size)
    }
}
