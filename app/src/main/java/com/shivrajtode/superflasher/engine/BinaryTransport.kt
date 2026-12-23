package com.shivrajtode.superflasher.engine

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import com.shivrajtode.superflasher.core.JobCancelledException
import com.shivrajtode.superflasher.core.JobContext
import com.shivrajtode.superflasher.core.Mode
import com.shivrajtode.superflasher.core.Privilege
import com.shivrajtode.superflasher.core.ShizukuShellService
import rikka.shizuku.Shizuku
import java.io.File
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Text parsing stays independent of Android so device output can be tested on the JVM. */
object BinaryOutputParser {
    private val whitespace = Regex("\\s+")
    private val percent = Regex("([+-]?\\d+)\\s*%")
    private val failure = Regex("Failure\\s*\\[([^]]*)]", RegexOption.IGNORE_CASE)
    private val installFailure = Regex("INSTALL_FAILED[^\\s\\]]*", RegexOption.IGNORE_CASE)
    private val errorLine = Regex("\\b(error|failed|failure|exception|denied)\\b", RegexOption.IGNORE_CASE)

    fun parseAdbDevices(output: String): List<Pair<String, String>> = output.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("*") && !it.startsWith("List of devices attached") }
        .mapNotNull { line ->
            val tokens = line.split(whitespace, limit = 3)
            if (tokens.size >= 2) tokens[0] to tokens[1] else null
        }
        .toList()

    fun sideloadPercent(line: String): Int? {
        if (line.contains("Total xfer:", ignoreCase = true)) return null
        val value = percent.find(line)?.groupValues?.get(1) ?: return null
        return value.toLongOrNull()?.coerceIn(0L, 100L)?.toInt()
            ?: if (value.startsWith("-")) 0 else 100
    }

    data class InstallResult(val success: Boolean, val reason: String)

    fun installResult(output: String): InstallResult {
        failure.find(output)?.let { return InstallResult(false, it.groupValues[1]) }
        installFailure.find(output)?.let { return InstallResult(false, it.value) }
        val error = output.lineSequence().firstOrNull { errorLine.containsMatchIn(it) }
        if (error != null) return InstallResult(false, error.trim().take(500))
        if (output.lineSequence().any { it.trim() == "Success" }) return InstallResult(true, "")
        return InstallResult(false, output.lineSequence().lastOrNull { it.isNotBlank() }
            ?.trim()?.take(500) ?: "Install did not report Success")
    }

    fun fastbootOk(output: String): Boolean =
        !Regex("FAILED|FAILURE|error:", RegexOption.IGNORE_CASE).containsMatchIn(output) &&
            (output.contains("OKAY", ignoreCase = true) || output.contains("Finished. Total time", ignoreCase = true))

    fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
}

/** Thrown when a probe cannot run because an operation holds the transport. */
class TransportBusyException(message: String) : Exception(message)

/** Blocking transport; privileged processes own USB access, while callers stay on an IO thread. */
class BinaryTransport(context: Context) {
    private val context = context.applicationContext
    val adbPath = File(this.context.applicationInfo.nativeLibraryDir, "libadb.so")
    val fastbootPath = File(this.context.applicationInfo.nativeLibraryDir, "libfastboot.so")

    private val bindLock = Any()
    // Serialize ALL binary invocations (detector probe, shell, sideload):
    // concurrent su/adb clients racing one adb server + chmod of USB nodes
    // made the target appear to disconnect when entering Files (vc12).
    private val runLock = java.util.concurrent.locks.ReentrantLock()
    @Volatile private var serviceBinder: IBinder? = null
    @Volatile private var serviceConnection: ServiceConnection? = null
    private var serviceArgs: Shizuku.UserServiceArgs? = null

    data class Result(val exitCode: Int, val output: String)

    fun available(): Boolean = listOf(adbPath, fastbootPath).all {
        // Require executable extraction rather than reporting unusable bundled files as available.
        it.exists() && it.length() > 0 && it.canExecute()
    }

    fun run(
        ctx: JobContext?,
        mode: Mode,
        tool: String,
        args: List<String>,
        timeoutMs: Long = 120_000,
        onLine: ((String) -> Unit)? = null,
        progressPercent: ((Int) -> Unit)? = null,
        stdoutFile: File? = null,
    ): Result {
        runLock.lock()
        try {
        val binary = when (tool) {
            "adb" -> adbPath
            "fastboot" -> fastbootPath
            else -> throw IllegalArgumentException("Unknown binary tool: $tool; expected adb or fastboot")
        }
        ctx?.checkCancelled()
        val output = OutputCollector(ctx, onLine, progressPercent)
        return when (mode) {
            Mode.ROOT -> runRoot(ctx, binary, args, timeoutMs, output, stdoutFile)
            Mode.SHIZUKU -> runShizuku(ctx, binary, args, timeoutMs, output, stdoutFile)
            Mode.NON_ROOT -> throw IllegalStateException(
                "Binary transport needs Root or Shizuku; non-root uses the USB engine",
            )
        }
        } finally { runLock.unlock() }
    }

    /**
     * Quiet one-shot shell script through Root/Shizuku (detection probe).
     * No JobContext, no logging, no Android USB permission anywhere:
     * the privileged process owns USB access, FlashKit-style.
     */
    fun runScript(mode: Mode, script: String, timeoutMs: Long = 20_000, lockWaitMs: Long = 3_000): Result {
        // Probes must never queue up behind a long sideload/flash and then
        // burst-fire adb clients at the device when it ends. Short wait,
        // then report busy so callers keep their cached state.
        if (!runLock.tryLock(lockWaitMs, TimeUnit.MILLISECONDS)) {
            throw TransportBusyException("Binary transport busy with an operation")
        }
        try {
        val output = OutputCollector(null, null, null)
        return when (mode) {
            Mode.ROOT -> runRootScript(script, timeoutMs, output)
            Mode.SHIZUKU -> runShizuku(null, File("/system/bin/sh"), listOf("-c", script), timeoutMs, output, null)
            Mode.NON_ROOT -> throw IllegalStateException("Script transport needs Root or Shizuku")
        }
        } finally { runLock.unlock() }
    }

    private fun runRootScript(script: String, timeoutMs: Long, output: OutputCollector): Result {
        val home = File(context.filesDir, "adbhome-root").apply { mkdirs() }
        val full = "export HOME=" + BinaryOutputParser.shellQuote(home.absolutePath) +
            " TMPDIR=" + BinaryOutputParser.shellQuote(context.cacheDir.absolutePath) +
            " ANDROID_ADB_SERVER_PORT=" + ROOT_ADB_PORT + "; " + script
        val process = ProcessBuilder("su", "-c", full).redirectErrorStream(true).start()
        val started = System.nanoTime()
        val reader = Thread({
            try {
                InputStreamReader(process.inputStream, Charsets.UTF_8).use { stream ->
                    val segments = SegmentReader(output::line)
                    val buffer = CharArray(16384)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        segments.append(CharBuffer.wrap(buffer, 0, count))
                    }
                    segments.finish()
                }
            } catch (_: Throwable) { }
        }, "binary-root-probe").apply { isDaemon = true; start() }
        try {
            while (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
                if (timedOut(started, timeoutMs)) {
                    process.destroyForcibly()
                    throw IllegalStateException("Detection probe timed out after ${timeoutMs}ms")
                }
            }
            reader.join(2_000)
            return Result(process.exitValue(), output.text())
        } finally {
            try { if (process.isAlive) process.destroyForcibly() } catch (_: Exception) {}
        }
    }

    private fun runRoot(
        ctx: JobContext?,
        binary: File,
        args: List<String>,
        timeoutMs: Long,
        output: OutputCollector,
        stdoutFile: File?,
    ): Result {
        val home = File(context.filesDir, "adbhome-root").apply { mkdirs() }
        stdoutFile?.parentFile?.mkdirs()
        val script = buildString {
            append("chmod 666 /dev/bus/usb/*/* 2>/dev/null; export HOME=")
            append(BinaryOutputParser.shellQuote(home.absolutePath))
            append(" TMPDIR=")
            append(BinaryOutputParser.shellQuote(context.cacheDir.absolutePath))
            append(" ANDROID_ADB_SERVER_PORT="); append(ROOT_ADB_PORT); append("; ")
            // vc57: adb sideload progress ("serving: ... (~47%)") is
            // block-buffered when stdout is a pipe, so Root showed no
            // live % like Non-root (user's report) and the reader
            // thread woke in bursts. stdbuf -o0/-e0 makes it stream.
            // Only for sideload, only if stdbuf exists; proven command
            // itself unchanged.
            if ("sideload" in args) {
                append("if command -v stdbuf >/dev/null 2>&1; then exec stdbuf -o0 -e0 ")
            } else {
                append("exec ")
            }
            append(BinaryOutputParser.shellQuote(binary.absolutePath))
            args.forEach { append(' '); append(BinaryOutputParser.shellQuote(it)) }
            if ("sideload" in args) {
                append("; else exec ")
                append(BinaryOutputParser.shellQuote(binary.absolutePath))
                args.forEach { append(' '); append(BinaryOutputParser.shellQuote(it)) }
                append("; fi")
            }
            stdoutFile?.let { append(" > "); append(BinaryOutputParser.shellQuote(it.absolutePath)) }
        }
        val process = ProcessBuilder("su", "-c", script).redirectErrorStream(true).start()
        val started = System.nanoTime()
        val readerError = AtomicReference<Exception?>(null)
        val reader = Thread({
            try {
                InputStreamReader(process.inputStream, Charsets.UTF_8).use { stream ->
                    val segments = SegmentReader(output::line)
                    val buffer = CharArray(16384)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        segments.append(CharBuffer.wrap(buffer, 0, count))
                    }
                    segments.finish()
                }
            } catch (e: Throwable) {
                // Cancel destroys the process mid-read: that race is
                // reported via ctx cancellation, not as a reader error.
                if (ctx?.cancelled() != true && e is Exception) readerError.set(e)
            }
        }, "binary-root-output").apply { isDaemon = true }
        try {
            ctx?.onCancel { try { process.destroyForcibly() } catch (_: Exception) {} }
            reader.start()
            while (true) {
                if (ctx?.cancelled() == true) throw JobCancelledException()
                if (timedOut(started, timeoutMs)) throw timeout(binary, args, timeoutMs)
                if (process.waitFor(200, TimeUnit.MILLISECONDS)) break
            }
            reader.join(2_000)
            ctx?.checkCancelled()
            readerError.get()?.let { throw IllegalStateException("Could not read ${binary.name} output", it) }
            return Result(process.exitValue(), output.text())
        } finally {
            ctx?.onCancel {}
            try { if (process.isAlive) process.destroyForcibly() } catch (_: Exception) {}
            if (reader.isAlive) {
                try { process.inputStream.close() } catch (_: Exception) {}
                reader.join(500)
            }
        }
    }

    /**
     * Wireless ADB through the bundled official adb binary, running as
     * the app uid (network only, no USB, no root/Shizuku needed).
     *
     * Android 11+ Wireless debugging is TLS + SPAKE2 pairing; the
     * in-app plain protocol cannot speak it (target replies STLS,
     * vc41 failure). The official binary already implements pairing,
     * TLS connect and mDNS, and persists its RSA key + TLS cert under
     * HOME/.android, so pairing survives restarts. Its own server
     * port + HOME keep it apart from the Root (5039) and Shizuku
     * (5040) USB servers: never share a server across uids/HOMEs.
     * [stdin] carries the pairing code/password so secrets never
     * appear in process arguments or logs.
     */
    fun runWirelessAdb(
        ctx: JobContext?,
        args: List<String>,
        timeoutMs: Long = 60_000,
        stdin: String? = null,
        onLine: ((String) -> Unit)? = null,
        progressPercent: ((Int) -> Unit)? = null,
        stdoutFile: File? = null,
        cancelled: () -> Boolean = { false },
    ): Result {
        runLock.lock()
        try {
            ctx?.checkCancelled()
            if (cancelled()) throw JobCancelledException()
            val home = File(context.filesDir, "adbhome-wireless").apply { mkdirs() }
            stdoutFile?.parentFile?.mkdirs()
            val output = OutputCollector(ctx, onLine, progressPercent)
            val builder = ProcessBuilder(listOf(adbPath.absolutePath) + args)
            if (stdoutFile != null) {
                // Raw binary stdout (screenshot PNG) straight to file;
                // only stderr is collected as text.
                builder.redirectOutput(stdoutFile)
                builder.redirectError(ProcessBuilder.Redirect.PIPE)
            } else {
                builder.redirectErrorStream(true)
            }
            builder.environment()["HOME"] = home.absolutePath
            builder.environment()["TMPDIR"] = context.cacheDir.absolutePath
            builder.environment()["ANDROID_ADB_SERVER_PORT"] = WIRELESS_ADB_PORT
            // mDNS (pairing/connect discovery) needs the openscreen
            // backend on some builds; harmless where already default.
            builder.environment()["ADB_MDNS_OPENSCREEN"] = "1"
            val process = builder.start()
            val started = System.nanoTime()
            val reader = Thread({
                try {
                    val source = if (stdoutFile != null) process.errorStream else process.inputStream
                    InputStreamReader(source, Charsets.UTF_8).use { stream ->
                        val segments = SegmentReader(output::line)
                        val buffer = CharArray(16384)
                        while (true) {
                            val count = stream.read(buffer)
                            if (count < 0) break
                            segments.append(CharBuffer.wrap(buffer, 0, count))
                        }
                        segments.finish()
                    }
                } catch (_: Throwable) {
                    // Cancel/destroy race: reported via ctx, never a crash.
                }
            }, "wireless-adb-output").apply {
                isDaemon = true
                setUncaughtExceptionHandler { _, _ -> }
                start()
            }
            try {
                if (stdin != null) {
                    try {
                        process.outputStream.write((stdin + "\n").toByteArray(Charsets.UTF_8))
                        process.outputStream.flush()
                    } catch (_: Throwable) { }
                }
                try { process.outputStream.close() } catch (_: Throwable) { }
                ctx?.onCancel { try { process.destroyForcibly() } catch (_: Exception) {} }
                while (true) {
                    // vc43: screen-level cancel (QR pairing) must kill the
                    // adb process too, not just the coroutine waiting on it.
                    if (ctx?.cancelled() == true || cancelled()) {
                        try { process.destroyForcibly() } catch (_: Exception) {}
                        throw JobCancelledException()
                    }
                    if (timedOut(started, timeoutMs)) throw timeout(adbPath, args, timeoutMs)
                    if (process.waitFor(200, TimeUnit.MILLISECONDS)) break
                }
                reader.join(2_000)
                ctx?.checkCancelled()
                return Result(process.exitValue(), output.text())
            } finally {
                ctx?.onCancel {}
                try { if (process.isAlive) process.destroyForcibly() } catch (_: Exception) {}
                if (reader.isAlive) {
                    try { process.inputStream.close() } catch (_: Exception) {}
                    reader.join(500)
                }
            }
        } finally { runLock.unlock() }
    }

    /**
     * Start a long-running wireless adb stream (screenrecord H.264).
     * Deliberately does NOT hold runLock: tap/swipe/key commands must
     * run while the video streams. Caller owns + destroys process.
     */
    fun startWirelessStream(args: List<String>): Process {
        val home = File(context.filesDir, "adbhome-wireless").apply { mkdirs() }
        val builder = ProcessBuilder(listOf(adbPath.absolutePath) + args)
        builder.redirectError(ProcessBuilder.Redirect.to(File("/dev/null")))
        builder.environment()["HOME"] = home.absolutePath
        builder.environment()["TMPDIR"] = context.cacheDir.absolutePath
        builder.environment()["ANDROID_ADB_SERVER_PORT"] = WIRELESS_ADB_PORT
        builder.environment()["ADB_MDNS_OPENSCREEN"] = "1"
        return builder.start()
    }

    /** Callbacks never take bindLock: the IO caller holds it while awaiting the binder. */
    private fun shellBinder(): IBinder = synchronized(bindLock) {
        serviceBinder?.takeIf { it.isBinderAlive }?.let { return@synchronized it }
        serviceBinder = null
        val connected = CountDownLatch(1)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (serviceConnection === this) serviceBinder = binder
                connected.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                if (serviceConnection === this) serviceBinder = null
            }
        }
        val bindArgs = serviceArgs ?: Shizuku.UserServiceArgs(
            ComponentName(context, ShizukuShellService::class.java),
        // daemon(true): the shell service (and the adb server it spawned)
        // must survive app-process reaping during a long sideload; with
        // daemon(false) Shizuku kills it with the app and the transfer
        // dies mid-flash. version bump forces Shizuku to replace the
        // vc13 service code (port/stdin changes).
        ).daemon(true).processNameSuffix("shell").debuggable(false).version(2).also { serviceArgs = it }
        serviceConnection = connection
        try {
            Shizuku.bindUserService(bindArgs, connection)
            if (!connected.await(15, TimeUnit.SECONDS)) {
                throw IllegalStateException("Timed out binding Shizuku shell service after 15 seconds")
            }
            serviceBinder?.takeIf { it.isBinderAlive }
                ?: throw IllegalStateException("Shizuku shell service returned no live binder")
        } catch (e: Exception) {
            serviceConnection = null
            serviceBinder = null
            throw IllegalStateException("Could not bind Shizuku shell service: ${e.message}", e)
        }
    }

    private fun runShizuku(
        ctx: JobContext?,
        binary: File,
        args: List<String>,
        timeoutMs: Long,
        output: OutputCollector,
        stdoutFile: File?,
    ): Result {
        check(Privilege.isShizukuRunning()) { "Shizuku is not running. Start Shizuku first." }
        check(Privilege.hasShizukuPermission()) { "Grant Shizuku permission before using binary transport." }
        val binder = shellBinder()
        ctx?.checkCancelled()
        val home = File(context.getExternalFilesDir(null) ?: context.filesDir, "adbhome-shizuku").apply { mkdirs() }
        val external = context.getExternalFilesDir(null)
        // Shell access to this directory varies by device; verify it on real hardware.
        val logFile = if (external != null) File(external, "binout-${System.currentTimeMillis()}.log")
            else File("/sdcard/Download/SuperFlasher/.binout.log")
        val finished = CountDownLatch(1)
        val exitCode = AtomicInteger(-1)
        val workerError = AtomicReference<Exception?>(null)
        var worker: Thread? = null
        try {
            logFile.parentFile?.mkdirs()
            logFile.delete()
            logFile.outputStream().use { }
            stdoutFile?.parentFile?.mkdirs()
            val tail = LogTail(logFile, output::line)
            val started = System.nanoTime()
            worker = Thread({
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    data.writeInterfaceToken(ShizukuShellService.DESCRIPTOR)
                    data.writeStringArray(arrayOf(binary.absolutePath) + args)
                    data.writeString(logFile.absolutePath)
                    data.writeString(home.absolutePath)
                    data.writeString(context.cacheDir.absolutePath)
                    data.writeString(stdoutFile?.absolutePath ?: "")
                    data.writeString(SHIZUKU_ADB_PORT)
                    ctx?.checkCancelled()
                    check(binder.transact(ShizukuShellService.CODE_RUN, data, reply, 0)) {
                        "Shizuku shell service rejected the run transaction"
                    }
                    reply.readException()
                    exitCode.set(reply.readInt())
                } catch (e: Throwable) {
                    if (e is Exception) workerError.set(e)
                } finally {
                    reply.recycle()
                    data.recycle()
                    finished.countDown()
                }
            }, "binary-shizuku-run").apply { isDaemon = true; start() }
            ctx?.onCancel { killRemote(binder) }
            var lastHeartbeat = System.currentTimeMillis()
            while (true) {
                tail.read()
                if (ctx?.cancelled() == true) throw JobCancelledException()
                if (timedOut(started, timeoutMs)) throw timeout(binary, args, timeoutMs)
                // Heartbeat: a silent stall must be visible with stage/%.
                val now = System.currentTimeMillis()
                if (ctx != null && now - output.lastLineAtMs > 20_000 && now - lastHeartbeat > 20_000) {
                    lastHeartbeat = now
                    val pct = if (output.lastPercent >= 0) " at ${output.lastPercent}%" else ""
                    ctx.log("Still working$pct… (no device output for ${(now - output.lastLineAtMs) / 1000}s, keep cable connected)")
                }
                if (finished.await(150, TimeUnit.MILLISECONDS)) break
            }
            tail.read()
            tail.finish()
            ctx?.checkCancelled()
            if (exitCode.get() != 0 && (!logFile.exists() || logFile.length() == 0L)) {
                ctx?.log("Shizuku command failed with no output; check shell write access to ${logFile.absolutePath}")
            }
            workerError.get()?.let { throw IllegalStateException("Shizuku command failed: ${it.message}", it) }
            return Result(exitCode.get(), output.text())
        } finally {
            ctx?.onCancel {}
            try {
                if (worker?.isAlive == true) {
                    killRemote(binder)
                    worker.join(500)
                }
            } finally {
                try { logFile.delete() } catch (_: Exception) {}
            }
        }
    }

    /** A one-way kill also keeps JobContext's cancel hook from blocking the UI on remote IPC. */
    private fun killRemote(binder: IBinder) {
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken(ShizukuShellService.DESCRIPTOR)
            binder.transact(ShizukuShellService.CODE_KILL, data, null, IBinder.FLAG_ONEWAY)
        } catch (_: Exception) {
            // The remote process may already have exited or Shizuku may have stopped.
        } finally {
            data.recycle()
        }
    }

    private fun timedOut(started: Long, timeoutMs: Long): Boolean = timeoutMs > 0 &&
        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) >= timeoutMs

    private fun timeout(binary: File, args: List<String>, timeoutMs: Long) = IllegalStateException(
        "Timed out after ${timeoutMs}ms running ${if (binary == adbPath) "adb" else "fastboot"} " +
            args.joinToString(" "),
    )

    private class OutputCollector(
        private val ctx: JobContext?,
        private val onLine: ((String) -> Unit)?,
        private val progressPercent: ((Int) -> Unit)?,
    ) {
        private val output = StringBuilder()
        private var hasSegment = false
        private var lastLoggedPercent = -5
        @Volatile var lastPercent: Int = -1
            private set
        @Volatile var lastLineAtMs: Long = System.currentTimeMillis()
            private set
        private val percentOnly = Regex("\\s*\\(?~?[+-]?\\d+\\s*%\\)?\\s*")

        @Synchronized fun line(segment: String) {
            if (hasSegment) output.append('\n')
            hasSegment = true
            output.append(segment)
            if (output.length > OUTPUT_LIMIT) output.delete(0, output.length - OUTPUT_LIMIT)
            if (segment.isBlank()) return
            lastLineAtMs = System.currentTimeMillis()
            val percent = BinaryOutputParser.sideloadPercent(segment)
            if (percent != null) {
                lastPercent = percent
                progressPercent?.invoke(percent)
            }
            if (onLine != null) {
                onLine.invoke(segment)
            } else if (percent == null || !percentOnly.matches(segment)) {
                ctx?.log(segment)
            } else if (progressPercent == null &&
                (percent == 100 || kotlin.math.abs(percent - lastLoggedPercent) >= 5)) {
                // Raw "42%" log lines only when nobody turns them into
                // clean progress/summary lines (vc28: Root log looked
                // messy next to Non-root's clean Sending… lines).
                ctx?.log(segment)
                lastLoggedPercent = percent
            }
        }

        @Synchronized fun text(): String = output.toString()
    }

    /** CR progress updates and CRLF lines share one splitter; even an unterminated line is bounded. */
    private class SegmentReader(private val emit: (String) -> Unit) {
        private val pending = StringBuilder()
        private var afterCr = false

        fun append(chars: CharSequence) {
            for (char in chars) {
                if (char == '\n' && afterCr) {
                    afterCr = false
                    continue
                }
                if (char == '\r' || char == '\n') {
                    emit(pending.toString())
                    pending.setLength(0)
                } else {
                    pending.append(char)
                }
                afterCr = char == '\r'
            }
            if (pending.length > OUTPUT_LIMIT) pending.delete(0, pending.length - OUTPUT_LIMIT)
        }

        fun finish() {
            if (pending.isNotEmpty()) emit(pending.toString())
            pending.setLength(0)
        }
    }

    /** Preserve split UTF-8 characters between polls while seeking by bytes, not decoded characters. */
    private class LogTail(private val file: File, emit: (String) -> Unit) {
        private var offset = 0L
        private val segments = SegmentReader(emit)
        private val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        private val bytes = ByteBuffer.allocate(8192)
        private val chars = CharBuffer.allocate(8192)

        fun read() {
            if (!file.exists()) return
            RandomAccessFile(file, "r").use { input ->
                input.seek(offset)
                // A snapshot keeps a noisy process from starving cancellation checks indefinitely.
                val end = input.length()
                while (offset < end) {
                    val count = input.read(bytes.array(), bytes.position(),
                        minOf(bytes.remaining().toLong(), end - offset).toInt())
                    if (count <= 0) break
                    offset += count
                    bytes.position(bytes.position() + count)
                    decode(false)
                }
            }
        }

        private fun decode(end: Boolean) {
            bytes.flip()
            do {
                chars.clear()
                val result = decoder.decode(bytes, chars, end)
                chars.flip()
                segments.append(chars)
            } while (result.isOverflow)
            bytes.compact()
        }

        fun finish() {
            decode(true)
            do {
                chars.clear()
                val result = decoder.flush(chars)
                chars.flip()
                segments.append(chars)
            } while (result.isOverflow)
            segments.finish()
        }
    }

    companion object {
        const val OUTPUT_LIMIT = 200_000
        // Root probe AND root operations share this exact port + HOME
        // (adbhome-root): one root-owned server, vc12-proven. Changing
        // either in only one place strands detection on a dead server.
        const val ROOT_ADB_PORT = "5039"
        // Root uses 5039, Shizuku 5040: never share an adb server across
        // uids/HOMEs (root-started server reused by shell client dropped
        // the vc13 Shizuku sideload at 11%).
        const val SHIZUKU_ADB_PORT = "5040"
        // Wireless (app uid, TLS pairing keys in adbhome-wireless).
        const val WIRELESS_ADB_PORT = "5038"
    }
}
