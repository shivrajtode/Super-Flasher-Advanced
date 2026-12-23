package com.shivrajtode.superflasher.engine

import android.content.Context
import android.os.Environment
import com.shivrajtode.superflasher.core.ConsoleCommands
import com.shivrajtode.superflasher.core.JobCancelledException
import com.shivrajtode.superflasher.core.JobContext
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Pure sideload-flow decisions (unit-tested; vc22 regressions). */
object SideloadFlow {
    /** States sideload accepts immediately (SIDELOAD must be included:
     *  vc21 Non-root waited only for ADB, looped forever on a detected
     *  recovery-sideload device and never asked USB permission). */
    val acceptedKinds: Set<DeviceKind> = setOf(DeviceKind.SIDELOAD, DeviceKind.ADB)

    /** vc56: sideload NEVER reboots the target automatically (any mode).
     *  If it is not in sideload yet, show this and wait for the user. */
    const val MANUAL_SIDELOAD_INSTRUCTION =
        "Phone is not in sideload yet. On the other phone open Recovery > " +
        "Apply update > Apply from ADB (ADB sideload), keep the cable " +
        "connected. Waiting for you — sideload will start by itself " +
        "when the phone is ready. The app will not reboot your phone."

    fun matches(kind: DeviceKind, state: DetectedState): Boolean = when (kind) {
        DeviceKind.ADB -> state == DetectedState.ADB_DEVICE || state == DetectedState.RECOVERY
        DeviceKind.SIDELOAD -> state == DetectedState.SIDELOAD
        DeviceKind.FASTBOOT -> state == DetectedState.FASTBOOT || state == DetectedState.FASTBOOTD
        DeviceKind.BROM -> state == DetectedState.BROM
        DeviceKind.EDL -> state == DetectedState.EDL
        else -> state == DetectedState.UNKNOWN_USB
    }

    /** Root (hardware-proven, untouched): never kill-server when the
     *  device is already detected in sideload. */
    fun shouldKillServerBeforeSideload(state: DetectedState): Boolean =
        state != DetectedState.SIDELOAD

    /** Shizuku only (vc24): its adb server is often started before the
     *  USB nodes are chmodded, so it never sees the sideload device
     *  (detector finds 18d1:4ee7 via sysfs, adb says "no devices").
     *  Correct order: chmod FIRST, then kill/start-server, then wait
     *  until `adb devices` actually lists the sideload state. */
    val shizukuPrepareSteps: List<String> =
        listOf("chmod", "kill-server", "chmod", "start-server", "wait-sideload")

    fun shouldRestartShizukuServer(mode: com.shivrajtode.superflasher.core.Mode): Boolean =
        mode == com.shivrajtode.superflasher.core.Mode.SHIZUKU

    fun serialArgs(serial: String?): List<String> =
        if (serial.isNullOrBlank()) emptyList() else listOf("-s", serial)

    /**
     * vc27: shell-started Shizuku runs adb as uid 2000 in the SELinux
     * shell domain, which has NO usb_device chr_file allow (AOSP
     * shell.te grants uhid/input/devpts only; appdomain gets
     * usb_device rw+ioctl via the UsbManager fd). chmod on
     * root:usb 0660 nodes cannot fix SELinux, so its adb server
     * never enumerates USB. Root-started Shizuku (uid 0) can.
     * When the binary cannot list the sideload device, fall back to
     * the hardware-proven in-app engine (one USB popup). Root and
     * Non-root never take this branch.
     */
    fun shizukuNeedsInAppFallback(
        mode: com.shivrajtode.superflasher.core.Mode,
        adbListedSerial: String?,
    ): Boolean = mode == com.shivrajtode.superflasher.core.Mode.SHIZUKU && adbListedSerial.isNullOrBlank()

    /** Binary sideload died before any byte moved because adb could
     *  not see the device: safe to retry via in-app engine. Never
     *  after progress started (recovery may be mid-install). */
    fun shizukuBinaryMissedDevice(
        mode: com.shivrajtode.superflasher.core.Mode,
        exitCode: Int,
        output: String,
        lastPercent: Int,
    ): Boolean = mode == com.shivrajtode.superflasher.core.Mode.SHIZUKU &&
        exitCode != 0 && lastPercent < 0 &&
        ("no devices" in output || "not found" in output)
}

/**
 * Flashing engine. Root/Shizuku use the bundled official adb/fastboot
 * binaries (USB through root / Shizuku privileged process, FlashKit-style,
 * no Android USB popup). Non-root uses the in-app USB protocol engine with
 * the one-time Android USB permission popup.
 */
class FlashEngine(private val context: Context) {
    val usb = UsbHelper(context)
    private val keyStore by lazy { AdbKeyStore(context) }
    @Volatile private var cachedConn: AdbConnection? = null
    @Volatile private var cachedKey: String? = null

    /** Wireless ADB endpoint (host:port) when connected over Wi-Fi. */
    @Volatile var wirelessHost: String? = null
        private set
    @Volatile var wirelessPort: Int = 0
        private set
    val wirelessConnected: Boolean get() = wirelessHost != null
    fun setWireless(host: String?, port: Int = 0) {
        wirelessHost = host
        wirelessPort = port
    }

    fun deviceInfo(): UsbDeviceInfo? = usb.bestDevice()

    // ---- Detection (rebuilt FlashKit-style) ----
    // Root/Shizuku: ONLY bundled binaries via su/Shizuku probe script.
    // Never UsbManager permission, never a USB popup, never opening a
    // UsbDeviceConnection for detection. Non-root: UsbManager list only
    // (presence), permission asked once at operation start, never polling.
    private val debouncer = DetectionDebouncer(required = 2)
    @Volatile private var detected: DetectedDevice = DetectedDevice.NONE
    fun currentDetected(): DetectedDevice = detected

    /** vc57: USB detach broadcast -> disconnected NOW, no poll wait. */
    @Synchronized
    fun onUsbDetached(): DetectedDevice {
        detected = debouncer.forceNone()
        return detected
    }

    /** One raw probe (no debounce). Blocking; call on IO. */
    fun probeOnce(polling: Boolean = false): DetectedDevice {
        // While a flash/sideload/install job owns the USB link, polling
        // threads must not probe: concurrent adb/fastboot clients and USB
        // checks race the transfer and drop it mid-flash. The job thread
        // itself may still probe (waitFor). Cached state is returned.
        if (com.shivrajtode.superflasher.core.OpGate.shouldPauseProbe(polling)) return detected
        val mode = currentMode()
        if (mode != com.shivrajtode.superflasher.core.Mode.NON_ROOT && !binary.available()) {
            // vc57: Root/Shizuku NEVER fall through to the Non-root
            // UsbManager path (user: non-root popup ghus raha tha).
            return DetectedDevice.NONE.copy(
                hint = "Bundled adb/fastboot missing; reinstall the app.")
        }
        if (mode != com.shivrajtode.superflasher.core.Mode.NON_ROOT && binary.available()) {
            return try {
                // Polling probes give up quickly behind a job; a job's own
                // probe (Fix connection / waitFor) waits for the transport
                // instead of being served stale cached state.
                val r = binary.runScript(mode, probeScript(binary.adbPath.absolutePath, binary.fastbootPath.absolutePath), 20_000,
                    lockWaitMs = if (polling) 3_000 else 20_000)
                DeviceProbeParser.parseProbeOutput(r.output)
            } catch (e: TransportBusyException) {
                detected // an operation holds the transport; keep last state
            } catch (e: Exception) {
                DetectedDevice.NONE.copy(hint = "Detection failed: ${e.message}")
            }
        }
        val info = usb.bestDevice() ?: return DetectedDevice.NONE
        val state = when (info.kind) {
            DeviceKind.ADB -> DetectedState.ADB_DEVICE
            DeviceKind.SIDELOAD -> DetectedState.SIDELOAD
            DeviceKind.FASTBOOT -> DetectedState.FASTBOOT
            DeviceKind.BROM -> DetectedState.BROM
            DeviceKind.EDL -> DetectedState.EDL
            else -> DetectedState.UNKNOWN_USB
        }
        return DetectedDevice(
            state = state, serial = info.serial, model = info.displayName,
            usbId = "%04x:%04x".format(info.vendorId, info.productId),
            headline = info.kind.label,
            hint = when (state) {
                DetectedState.SIDELOAD -> "Recovery sideload ready. Use Sideload ROM to send the zip."
                DetectedState.ADB_DEVICE -> "ADB device ready. First time in Non-root, tap Allow on the target's USB debugging prompt."
                DetectedState.FASTBOOT -> "Fastboot device ready."
                else -> "USB device seen. Check the target screen and cable."
            },
        )
    }

    /** Debounced detection for UI polling (2 polls, no flip-flop). */
    @Synchronized
    fun detectOnce(): DetectedDevice {
        detected = debouncer.offer(probeOnce(polling = true))
        return detected
    }

    /** Fresh kind for an operation, from the detector (binary in Root/Shizuku). */
    fun currentKind(): DeviceKind? {
        val raw = probeOnce()
        val d = debouncer.offer(raw); detected = d
        return when (d.state) {
            DetectedState.ADB_DEVICE, DetectedState.RECOVERY -> DeviceKind.ADB
            DetectedState.SIDELOAD -> DeviceKind.SIDELOAD
            DetectedState.FASTBOOT, DetectedState.FASTBOOTD -> DeviceKind.FASTBOOT
            DetectedState.BROM -> DeviceKind.BROM
            DetectedState.EDL -> DeviceKind.EDL
            DetectedState.NONE -> null
            else -> DeviceKind.UNKNOWN_USB
        }
    }

    /**
     * Force probe (Refresh / Fix connection / mode change / Files load).
     * A good state is accepted immediately, but an empty/unknown probe is
     * offered only once: offering it twice defeated the debounce and one
     * transient empty probe blanked the card to "No device detected"
     * while the device was still connected in recovery.
     */
    @Synchronized
    fun detectNow(): DetectedDevice {
        val raw = probeOnce()
        detected = debouncer.offer(raw)
        if (raw.state != DetectedState.NONE && raw.state != DetectedState.UNKNOWN_USB) {
            detected = debouncer.offer(raw)
        }
        return detected
    }

    // ---- Bundled binary transport (Root/Shizuku) ----
    val binary by lazy { BinaryTransport(context) }
    fun currentMode(): com.shivrajtode.superflasher.core.Mode =
        com.shivrajtode.superflasher.core.ModeStore(context).current()
    fun useBinary(): Boolean =
        currentMode() != com.shivrajtode.superflasher.core.Mode.NON_ROOT && binary.available()

    /**
     * ADB operations over Wi-Fi always use the bundled official adb
     * (TLS pairing/connect, vc42) in every mode; USB sideload/flash
     * keep their proven per-mode routes via [useBinary].
     */
    fun useBinaryAdb(): Boolean =
        useBinary() || (wirelessConnected && binary.available())

    fun binRun(
        ctx: JobContext, tool: String, args: List<String>, timeoutMs: Long = 300_000,
        onLine: ((String) -> Unit)? = null, progressPercent: ((Int) -> Unit)? = null,
        stdoutFile: File? = null, quiet: Boolean = false,
    ): BinaryTransport.Result {
        val mode = currentMode()
        if (!quiet) ctx.log("${mode.label} mode: $tool ${args.joinToString(" ") { if (it.contains(' ')) "'$it'" else it }}")
        // Wireless ADB goes through the app-uid TLS adb server, except
        // USB sideload (proven path, never rerouted) and calls already
        // pinned to a USB serial.
        val pinnedSerial = args.zipWithNext().firstOrNull { it.first == "-s" }?.second
        if (tool == "adb" && wirelessConnected && "sideload" !in args &&
            (pinnedSerial == null || pinnedSerial == "$wirelessHost:$wirelessPort")) {
            return binary.runWirelessAdb(ctx, args, timeoutMs,
                onLine = onLine, progressPercent = progressPercent, stdoutFile = stdoutFile)
        }
        return binary.run(ctx, mode, tool, args, timeoutMs, onLine, progressPercent, stdoutFile)
    }

    fun binAdb(ctx: JobContext, args: List<String>, timeoutMs: Long = 300_000,
               progressPercent: ((Int) -> Unit)? = null,
               quiet: Boolean = false): BinaryTransport.Result {
        val full = if (wirelessConnected && "-s" !in args && "sideload" !in args)
            listOf("-s", "$wirelessHost:$wirelessPort") + args else args
        return binRun(ctx, "adb", full, timeoutMs, progressPercent = progressPercent, quiet = quiet)
    }

    fun binShell(ctx: JobContext, command: String, timeoutMs: Long = 120_000): String {
        val r = binAdb(ctx, listOf("shell", command), timeoutMs)
        if (r.exitCode != 0) ctx.log("adb shell exit=${r.exitCode}: ${r.output.trim().take(400)}")
        return r.output
    }

    fun binFastboot(ctx: JobContext, args: List<String>, timeoutMs: Long = 600_000,
                    progressPercent: ((Int) -> Unit)? = null,
                    onLine: ((String) -> Unit)? = null): BinaryTransport.Result =
        binRun(ctx, "fastboot", args, timeoutMs, onLine = onLine, progressPercent = progressPercent)

    /**
     * One binary `fastboot flash` with truthful progress (vc28):
     * sending bytes/% scaled to 99, "Writing <partition>…" while the
     * bootloader writes, 100% only after OKAY. Caller checks result.
     */
    private fun binaryFlash(
        ctx: JobContext, partition: String, image: File, timeoutMs: Long = 1_800_000,
    ): BinaryTransport.Result {
        val tracker = BinaryFlashTracker(partition, image.length())
        // vc30: MB counter counts live between fastboot's integer %
        // reports, like Non-root. Bar stays capped at 99% while
        // sending/writing; 100% only after OKAY (tracker.finish).
        val counter = CountingProgressTicker(image.length()) { counting, total, _ ->
            if (tracker.phase == FlashProgress.Phase.SENDING) {
                val barDone = minOf(counting * 99 / 100,
                    FlashProgress.writingDone(total))
                ctx.progress(barDone, total.coerceAtLeast(1),
                    FlashProgress.sendingLabel(partition, counting, total))
            }
        }
        counter.start()
        val r = try {
            binFastboot(ctx, listOf("flash", partition, image.absolutePath), timeoutMs,
                progressPercent = { pct ->
                    if (tracker.onPercent(pct) != null) counter.onPercent(pct)
                },
                onLine = { line ->
                    tracker.onLine(line)?.let { (d, t, l) ->
                        counter.stop()
                        ctx.progress(d, t, l)
                    }
                    if (line.isNotBlank()) ctx.log(line)
                })
        } finally {
            counter.stop()
        }
        if (r.exitCode == 0 && BinaryOutputParser.fastbootOk(r.output)) {
            val (d, t, l) = tracker.finish()
            ctx.progress(d, t, l)
        }
        return r
    }

    fun binGetvar(ctx: JobContext, name: String): String? {
        val r = binFastboot(ctx, listOf("getvar", name), 60_000)
        // fastboot prints "(bootloader) name: value" or "name: value" on stderr.
        val line = r.output.lineSequence().map { it.removePrefix("(bootloader)").trim() }
            .firstOrNull { it.startsWith("$name:") } ?: return null
        return line.removePrefix("$name:").trim().ifBlank { null }
    }

    private fun kindMatches(kind: DeviceKind, d: DetectedDevice): Boolean =
        SideloadFlow.matches(kind, d.state)

    fun waitForAny(kinds: Set<DeviceKind>, timeoutSec: Int, ctx: JobContext): DetectedDevice {
        val deadline = System.currentTimeMillis() + timeoutSec * 1000L
        var lastLog = 0L
        while (System.currentTimeMillis() < deadline) {
            ctx.checkCancelled()
            val d = probeOnce()
            if (kinds.any { kindMatches(it, d) }) { detected = d; return d }
            val now = System.currentTimeMillis()
            if (now - lastLog > 10_000) {
                lastLog = now
                ctx.log("Waiting for ${kinds.joinToString { it.label }}… seen: ${d.headline}")
            }
            Thread.sleep(2000)
        }
        throw IllegalStateException("Target did not appear (${kinds.joinToString { it.label }}) within ${timeoutSec}s. Check cable/mode on the target.")
    }

    private fun adbKey(info: UsbDeviceInfo): String =
        "${info.device.deviceId}:${info.vendorId}:${info.productId}"

    fun ensurePermission(info: UsbDeviceInfo, ctx: JobContext, allowInApp: Boolean = false): Boolean {
        // Non-root, plus Shizuku sideload fallback only (vc27, explicit
        // allowInApp). vc57 HARD guard: Root can NEVER reach the USB
        // permission popup, even if a caller passes allowInApp.
        if (currentMode() == com.shivrajtode.superflasher.core.Mode.ROOT ||
            (!allowInApp && currentMode() != com.shivrajtode.superflasher.core.Mode.NON_ROOT)) {
            ctx.log("Internal: USB permission path skipped in ${currentMode().label} mode (binary transport).")
            return false
        }
        if (cachedConn?.isAlive == true && cachedKey == adbKey(info)) return true
        if (usb.hasPermission(info.device)) {
            ctx.log("USB permission already granted for ${info.displayName}; no popup needed.")
            return true
        }
        ctx.log("Requesting USB permission for ${info.displayName}…")
        val latch = CountDownLatch(1)
        var granted = false
        usb.requestPermission(info.device) { ok ->
            granted = ok
            latch.countDown()
        }
        latch.await(60, TimeUnit.SECONDS)
        // Grant may have landed even if the broadcast was lost.
        if (!granted && usb.hasPermission(info.device)) granted = true
        if (!granted) ctx.log("USB permission denied. Allow the popup and retry.")
        return granted
    }

    /** Open a USB link. Non-root only (one-time popup); Root/Shizuku use binaries. */
    fun openUsbLink(info: UsbDeviceInfo, ctx: JobContext, allowInApp: Boolean = false): UsbLink? {
        if (currentMode() == com.shivrajtode.superflasher.core.Mode.ROOT ||
            (!allowInApp && currentMode() != com.shivrajtode.superflasher.core.Mode.NON_ROOT)) {
            ctx.log("Internal: direct USB link skipped in ${currentMode().label} mode (binary transport).")
            return null
        }
        if (!ensurePermission(info, ctx, allowInApp)) return null
        return usb.openLink(info.device)
    }

    /** Wait until a device of [kind] appears (handles USB identity changes). */
    fun waitFor(kind: DeviceKind, timeoutSec: Int, ctx: JobContext): DetectedDevice =
        waitForAny(setOf(kind), timeoutSec, ctx)

    @Synchronized
    fun connectAdb(ctx: JobContext, waitSec: Int = 30, forceNew: Boolean = false, kinds: Set<DeviceKind> = setOf(DeviceKind.ADB), allowInApp: Boolean = false): AdbConnection {
        try {
            ctx.checkCancelled()
            val wh = wirelessHost
            val port = wirelessPort
            val info = if (wh == null) {
                waitForAny(kinds, waitSec, ctx)
                usb.listDevices().filter { it.kind in kinds }
                    .sortedBy { if (it.kind == DeviceKind.SIDELOAD) 0 else 1 }
                    .firstOrNull()
                    ?: throw IllegalStateException("USB device disappeared. Replug the cable and retry.")
            } else null
            val key = if (wh != null) "$wh:$port" else adbKey(info!!)
            val cached = cachedConn
            if (!forceNew && cached?.isAlive == true && cachedKey == key) {
                cached.cancelCheck = { ctx.cancelled() }
                ctx.onCancel { cached.abortCurrentStreams() }
                ctx.log("Reusing ADB session")
                return cached
            }
            invalidateAdb()
            val link = if (wh != null) {
                ctx.log("Connecting wireless ADB $wh:$port…")
                TcpLink(wh, port)
            } else {
                val device = info!!
                openUsbLink(device, ctx, allowInApp)
                    ?: throw IllegalStateException(
                        if (usb.hasPermission(device.device))
                            "USB permission granted, but ${usb.lastOpenError ?: "could not claim ADB interface"}"
                        else "USB permission denied. Allow the popup once, then retry.")
            }
            val conn = AdbConnection(link, keyStore) { ctx.log(it) }
            cachedConn = conn
            cachedKey = key
            conn.cancelCheck = { ctx.cancelled() }
            ctx.onCancel { conn.abortCurrentStreams() }
            conn.connect()
            return conn
        } catch (e: Exception) {
            invalidateAdb()
            throw e
        }
    }

    @Synchronized
    fun releaseAdb(conn: AdbConnection) {
        conn.cancelCheck = { false }
        if (!conn.isAlive) invalidateAdb(conn)
    }

    @Synchronized
    fun invalidateAdb(conn: AdbConnection? = cachedConn) {
        try {
            conn?.closeSession()
        } finally {
            if (cachedConn === conn) {
                cachedConn = null
                cachedKey = null
            }
        }
    }

    fun connectFastboot(ctx: JobContext, waitSec: Int = 30): FastbootConnection {
        waitFor(DeviceKind.FASTBOOT, waitSec, ctx)
        val info = usb.listDevices().firstOrNull { it.kind == DeviceKind.FASTBOOT }
            ?: throw IllegalStateException("Fastboot device disappeared. Replug the cable and retry.")
        val link = openUsbLink(info, ctx)
            ?: throw IllegalStateException(
                if (usb.hasPermission(info.device))
                    "USB permission granted, but ${usb.lastOpenError ?: "could not claim fastboot interface"}"
                else "USB permission denied. Allow the popup once, then retry.")
        return FastbootConnection(link) { ctx.log(it) }
    }

    // ---- Operations (each returns a result message) ----

    /**
     * Shizuku runs adb as shell uid: verify it can actually read [file]
     * before a long transfer starts. If not, stage a copy into the app's
     * external files dir (shell-readable) with progress. Returns the file
     * to use; caller deletes it afterwards if it differs from [file].
     * Root/non-root return [file] unchanged.
     */
    private fun stageForShizuku(ctx: JobContext, file: File): File {
        if (currentMode() != com.shivrajtode.superflasher.core.Mode.SHIZUKU) return file
        val readable = try {
            val r = binary.runScript(
                com.shivrajtode.superflasher.core.Mode.SHIZUKU,
                "test -r " + BinaryOutputParser.shellQuote(file.absolutePath) + " && echo READABLE",
                30_000,
            )
            "READABLE" in r.output
        } catch (e: Exception) {
            ctx.log("Shizuku readability check failed (${e.message}); staging a copy to be safe…")
            false
        }
        if (readable) return file
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "staged").apply { mkdirs() }
        val dest = File(dir, file.name.replace(Regex("[^A-Za-z0-9._-]"), "_"))
        ctx.log("Shell cannot read ${file.absolutePath}; copying to ${dest.absolutePath}…")
        file.inputStream().use { input ->
            dest.outputStream().use { out ->
                val buf = ByteArray(256 * 1024)
                var done = 0L
                while (true) {
                    ctx.checkCancelled()
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    ctx.progress(done, file.length(), "Staging ${file.name}")
                }
            }
        }
        check(dest.length() == file.length()) { "Staged copy incomplete (${dest.length()}/${file.length()} bytes)" }
        return dest
    }

    // ---- Shizuku sideload route cache (vc28: verify was too slow) ----
    private fun shizukuRoutePrefs() =
        context.getSharedPreferences("shizuku-route", Context.MODE_PRIVATE)

    private fun cachedShizukuRoute(uid: Int): ShizukuRoute.Route =
        ShizukuRoute.decide(
            uid,
            shizukuRoutePrefs().getInt("uid", Int.MIN_VALUE),
            shizukuRoutePrefs().getString("route", null),
        )

    private fun cacheShizukuRoute(uid: Int, route: ShizukuRoute.Route) {
        if (uid < 0 || route == ShizukuRoute.Route.VERIFY) return
        shizukuRoutePrefs().edit().putInt("uid", uid).putString("route", route.name).apply()
    }

    /**
     * Shizuku sideload preparation, fast path (vc28). The vc27 diag
     * (id/context/node dumps + kill-server + 8x wait loop) ran on
     * EVERY sideload and took ~10s. Now: one `adb devices` check —
     * if it already lists sideload, done. Only when it does not:
     * chmod -> kill/start-server -> short wait (max ~4s). Full diag
     * lines only when [fullDiag] (first verify, uid unknown).
     * Returns the serial adb sees, or null.
     */
    private fun prepareShizukuSideload(ctx: JobContext, fullDiag: Boolean = false): String? {
        val adb = BinaryOutputParser.shellQuote(binary.adbPath.absolutePath)
        val diag = if (fullDiag) """
            echo "diag id: ${'$'}(id 2>&1)"
            echo "diag context: ${'$'}(id -Z 2>&1)"
            ls -l /dev/bus/usb/*/* 2>&1 | head -10
        """ else ""
        val script = """
            $diag
            chmod 666 /dev/bus/usb/*/* 2>/dev/null
            OUT=${'$'}($adb devices 2>&1)
            echo "${'$'}OUT"
            if ! printf '%s\n' "${'$'}OUT" | grep -qE '[[:space:]]sideload([[:space:]]|${'$'})'; then
              $adb kill-server 2>/dev/null; sleep 1
              chmod 666 /dev/bus/usb/*/* 2>/dev/null
              $adb start-server 2>&1
              i=0
              while [ ${'$'}i -lt 4 ]; do
                OUT=${'$'}($adb devices 2>&1)
                echo "${'$'}OUT"
                if printf '%s\n' "${'$'}OUT" | grep -qE '[[:space:]]sideload([[:space:]]|${'$'})'; then break; fi
                i=${'$'}((i+1)); sleep 1
              done
            fi
        """.trimIndent()
        val r = try {
            binary.runScript(com.shivrajtode.superflasher.core.Mode.SHIZUKU, script, 60_000, lockWaitMs = 20_000)
        } catch (e: Exception) {
            ctx.log("Shizuku adb check failed: ${e.message}")
            return null
        }
        if (fullDiag) {
            r.output.lineSequence().filter { it.isNotBlank() }.take(30)
                .forEach { ctx.log(it.trim().take(300)) }
        }
        val serial = BinaryOutputParser.parseAdbDevices(r.output)
            .lastOrNull { it.second == "sideload" }?.first
        if (serial != null) ctx.log("Shizuku adb lists sideload device: $serial")
        return serial
    }

    fun sideload(ctx: JobContext, zip: File): String {
        if (useBinary()) {
            // vc28: Shizuku route decided instantly from its uid (cached
            // per uid). Shell uid can never see USB, so go straight to
            // the proven in-app engine — no diag/restart/wait verify.
            val shizukuUid = if (currentMode() == com.shivrajtode.superflasher.core.Mode.SHIZUKU) {
                com.shivrajtode.superflasher.core.Privilege.shizukuUid()
            } else -1
            val shizukuRoute = if (shizukuUid != -1 || currentMode() == com.shivrajtode.superflasher.core.Mode.SHIZUKU) {
                cachedShizukuRoute(shizukuUid)
            } else ShizukuRoute.Route.BINARY
            if (shizukuRoute == ShizukuRoute.Route.IN_APP) {
                ctx.log("Shizuku (shell uid) cannot see USB; using in-app engine directly.")
                return sideloadInApp(ctx, zip, allowInApp = true)
            }
            ctx.log("Waiting for recovery sideload… (target: Recovery > Apply update > ADB sideload)")
            // Shizuku: trust the detector's fresh cached state instead
            // of a fresh binary probe (probe self-heal restarts the
            // server and sleeps). Root keeps its proven wait.
            val cached = detected
            var info = if (currentMode() == com.shivrajtode.superflasher.core.Mode.SHIZUKU &&
                SideloadFlow.acceptedKinds.any { SideloadFlow.matches(it, cached.state) }) {
                cached
            } else {
                waitForAny(SideloadFlow.acceptedKinds, 90, ctx)
            }
            ctx.log("Target: ${info.headline} ${info.serial ?: ""} ${info.usbId ?: ""}")
            if (info.state == DetectedState.ADB_DEVICE || info.state == DetectedState.RECOVERY) {
                if (currentMode() == com.shivrajtode.superflasher.core.Mode.SHIZUKU &&
                    shizukuRoute != ShizukuRoute.Route.BINARY) {
                    // Shell-uid adb cannot see USB at all (vc27); the
                    // in-app engine waits for manual sideload + sends.
                    // Root-started Shizuku (BINARY) waits below too.
                    ctx.log("Shizuku adb cannot see USB devices (shell SELinux limit); using in-app engine for sideload.")
                    return sideloadInApp(ctx, zip, allowInApp = true)
                }
                // vc56: never reboot the target automatically.
                ctx.log(SideloadFlow.MANUAL_SIDELOAD_INSTRUCTION)
                info = waitForAny(setOf(DeviceKind.SIDELOAD), 300, ctx)
                Thread.sleep(2000)
            }
            if (SideloadFlow.shouldRestartShizukuServer(currentMode())) {
                // Fast check only (vc28): one adb devices; restart +
                // short wait only if it does not list sideload. Full
                // diag only on first verify (uid unknown, nothing cached).
                val listed = prepareShizukuSideload(ctx, fullDiag = shizukuRoute == ShizukuRoute.Route.VERIFY)
                if (SideloadFlow.shizukuNeedsInAppFallback(currentMode(), listed)) {
                    cacheShizukuRoute(shizukuUid, ShizukuRoute.Route.IN_APP)
                    ctx.log("Shizuku adb cannot see the USB sideload device; " +
                        "using in-app engine — allow the one USB popup if it appears.")
                    return sideloadInApp(ctx, zip, allowInApp = true)
                }
                cacheShizukuRoute(shizukuUid, ShizukuRoute.Route.BINARY)
                listed?.let { info = info.copy(serial = it) }
            } else if (!SideloadFlow.shouldKillServerBeforeSideload(info.state)) {
                // Root: hardware-proven perfect, zero changes.
                ctx.log("${currentMode().label} mode: device already in recovery sideload; keeping the working adb server (no kill-server).")
            }
            val sendFile = stageForShizuku(ctx, zip)
            var counterRef: CountingProgressTicker? = null
            try {
                ctx.log("Sending ${zip.name} (${PushProgress.fmtBytes(zip.length())}) with adb sideload…")
                var lastPct = -1
                val summaryThrottle = SummaryLogThrottle()
                // vc30: counting MB like Non-root. adb only reports
                // integer %, so the counter interpolates at the
                // measured rate every 150 ms between reports, capped
                // below the next % boundary, monotonic, clean logs.
                val counter = CountingProgressTicker(zip.length()) { done, total, eta ->
                    ctx.progress(done, total, SideloadProgress.label(done, total, eta))
                    val pct = PushProgress.percent(done, total)
                    if (summaryThrottle.shouldLog(pct, System.currentTimeMillis())) {
                        ctx.log(SideloadProgress.summary(done, total, eta))
                    }
                }
                counterRef = counter
                counter.start()
                fun onSendPercent(pctIn: Int) {
                    val pct = pctIn.coerceIn(0, 100)
                    if (pct < lastPct) return
                    lastPct = pct
                    counter.onPercent(pct)
                }
                var r = binRun(ctx, "adb",
                    SideloadFlow.serialArgs(info.serial) + listOf("sideload", sendFile.absolutePath),
                    1_800_000,
                    progressPercent = { pct -> onSendPercent(pct) })
                counter.stop()
                if (SideloadFlow.shizukuBinaryMissedDevice(currentMode(), r.exitCode, r.output, lastPct)) {
                    ctx.log("Shizuku adb missed the device before sending; using in-app engine — allow the one USB popup if it appears.")
                    return sideloadInApp(ctx, zip, allowInApp = true)
                }
                if (r.exitCode != 0 && "no devices" in r.output) {
                    // One recovery attempt: chmod USB nodes via this mode's
                    // shell (may fail as shell uid — logged truthfully),
                    // wait for sideload to reappear, retry once.
                    ctx.log("adb lost the sideload device; trying USB chmod + re-detect, then one retry…")
                    if (SideloadFlow.shouldRestartShizukuServer(currentMode())) {
                        prepareShizukuSideload(ctx)?.let { info = info.copy(serial = it) }
                    } else {
                        try {
                            val c = binary.runScript(currentMode(),
                                "chmod 666 /dev/bus/usb/*/* 2>&1; echo chmod-exit:\$?", 30_000)
                            ctx.log("chmod USB nodes: ${c.output.trim().take(300)}")
                        } catch (e: Exception) { ctx.log("chmod USB nodes failed: ${e.message}") }
                        info = waitForAny(setOf(DeviceKind.SIDELOAD), 60, ctx)
                    }
                    lastPct = -1
                    counter.reset()
                    counter.start()
                    r = binRun(ctx, "adb",
                        SideloadFlow.serialArgs(info.serial) + listOf("sideload", sendFile.absolutePath),
                        1_800_000,
                        progressPercent = { pct -> onSendPercent(pct) })
                    counter.stop()
                }
                ctx.log(r.output.trim().takeLast(1000))
                if (r.exitCode != 0 || "Total xfer" !in r.output) {
                    val stage = if (lastPct >= 0) " at $lastPct%" else ""
                    throw IllegalStateException(
                        "Sideload disconnected$stage (exit=${r.exitCode}): " +
                            "${r.output.trim().lines().lastOrNull { it.isNotBlank() } ?: "no output"}. " +
                            "Nothing was installed. On the target open Recovery > Apply update > " +
                            "ADB sideload again, keep the cable still, then retry.",
                    )
                }
                counter.finish()
                return "Sideload finished. Check the target screen for the install result."
            } finally {
                counterRef?.stop()
                if (sendFile != zip) try { sendFile.delete() } catch (e: Exception) { /* staged copy cleanup */ }
            }
        }
        return sideloadInApp(ctx, zip, allowInApp = false)
    }

    /**
     * In-app protocol sideload: Non-root always; Shizuku only as the
     * vc27 fallback when its shell-uid adb cannot see USB. Root never.
     */
    private fun sideloadInApp(ctx: JobContext, zip: File, allowInApp: Boolean): String {
        ctx.log("Waiting for recovery sideload… (target: Recovery > Apply update > ADB sideload)")
        // vc22: accept SIDELOAD immediately (vc21 waited only for ADB and
        // looped forever, never asking the USB OK popup).
        // vc56: if the target is in normal ADB/recovery first, NEVER
        // reboot it automatically — instruct the user and wait until
        // they open Apply update > ADB sideload themselves.
        val seen = waitForAny(SideloadFlow.acceptedKinds, 90, ctx)
        if (seen.state == DetectedState.ADB_DEVICE || seen.state == DetectedState.RECOVERY) {
            ctx.log(SideloadFlow.MANUAL_SIDELOAD_INSTRUCTION)
            waitForAny(setOf(DeviceKind.SIDELOAD), 300, ctx)
            ctx.log("Sideload detected; connecting (USB permission popup if not granted yet)…")
        } else {
            ctx.log("Recovery sideload detected; connecting (USB permission popup if not granted yet)…")
        }
        val conn = connectAdb(ctx, 90, forceNew = true, kinds = setOf(DeviceKind.SIDELOAD), allowInApp = allowInApp)
        var servedPct = -1
        val summaryThrottle = SummaryLogThrottle()
        val sendStartedAt = System.currentTimeMillis()
        val doneDone = try {
            ctx.log("Sending ${zip.name} (${PushProgress.fmtBytes(zip.length())})")
            conn.sideload(
                zip,
                progress = { done, total ->
                    if (total > 0) servedPct = PushProgress.percent(done, total)
                    ctx.progress(done, total, SideloadProgress.label(done, total))
                    if (summaryThrottle.shouldLog(servedPct, System.currentTimeMillis())) {
                        ctx.log(SideloadProgress.summary(done, total,
                            SideloadProgress.etaSeconds(done, total,
                                System.currentTimeMillis() - sendStartedAt)))
                    }
                },
                cancelled = { ctx.cancelled() },
            )
        } catch (e: Exception) {
            if (ctx.cancelled()) throw e
            val stage = if (servedPct >= 0) " at $servedPct%" else ""
            throw IllegalStateException(
                "Sideload disconnected$stage: ${e.message}. Nothing was installed. " +
                    "On the target open Recovery > Apply update > ADB sideload again, " +
                    "keep the cable still and the screen on, then retry.",
            )
        } finally {
            invalidateAdb(conn)
        }
        // No shell probe afterwards: in sideload mode minadbd only serves
        // sideload; shell opens make recovery drop/re-enumerate USB.
        return if (doneDone) {
            "Sideload installed (recovery reported DONEDONE)."
        } else {
            "Zip sent. Check the target screen for the install result."
        }
    }

    fun flashImage(ctx: JobContext, partition: String, image: File): String {
        if (useBinary()) {
            waitFor(DeviceKind.FASTBOOT, 60, ctx)
            val sendImage = stageForShizuku(ctx, image)
            ctx.writingPartition(true)
            try {
                val r = binaryFlash(ctx, partition, sendImage)
                ctx.log(r.output.trim().takeLast(1000))
                if (r.exitCode != 0 || !BinaryOutputParser.fastbootOk(r.output)) {
                    throw IllegalStateException("Flash $partition failed (exit=${r.exitCode}): ${r.output.trim().lines().lastOrNull { it.isNotBlank() } ?: "no output"}")
                }
                return "Flashed ${image.name} to $partition."
            } finally {
                ctx.writingPartition(false)
                if (sendImage != image) try { sendImage.delete() } catch (e: Exception) { /* staged cleanup */ }
            }
        }
        val fb = connectFastboot(ctx, 60)
        try {
            ctx.writingPartition(true)
            fb.flashImage(
                partition, image,
                progress = { done, total, label ->
                    ctx.progress(done, total,
                        if (label == "Downloading") FlashProgress.sendingLabel(partition, done, total)
                        else label)
                },
                cancelled = { ctx.cancelled() },
            )
            return "Flashed ${image.name} to $partition."
        } finally {
            ctx.writingPartition(false)
            fb.close()
        }
    }

    fun erasePartition(ctx: JobContext, partition: String): String {
        if (useBinary()) {
            waitFor(DeviceKind.FASTBOOT, 60, ctx)
            ctx.writingPartition(true)
            try {
                val r = binFastboot(ctx, listOf("erase", partition), 600_000)
                ctx.log(r.output.trim().takeLast(1000))
                if (r.exitCode != 0 || !BinaryOutputParser.fastbootOk(r.output)) {
                    throw IllegalStateException("Erase $partition failed (exit=${r.exitCode})")
                }
                return "Erased $partition."
            } finally { ctx.writingPartition(false) }
        }
        val fb = connectFastboot(ctx, 60)
        try {
            ctx.writingPartition(true)
            ctx.log("Erasing $partition…")
            fb.erase(partition)
            return "Erased $partition."
        } finally {
            ctx.writingPartition(false)
            fb.close()
        }
    }

    fun installApk(ctx: JobContext, apk: File, flags: String = "-r"): String =
        installApks(ctx, listOf(apk), flags, apk.name)

    /**
     * Install one APK, or a split set (base + splits) via pm install-multiple.
     * Every part is sync-pushed on the reused session (16 KiB USB chunks in
     * the transport), then installed in one session on the target.
     */
    fun installApks(ctx: JobContext, apks: List<File>, flags: String = "-r", label: String = "APK"): String {
        require(apks.isNotEmpty()) { "No APK files to install" }
        apks.forEach { require(it.isFile && it.length() > 0) { "APK file missing or empty: ${it.name}" } }
        if (useBinaryAdb()) {
            val flagList = flags.split(Regex("\\s+")).filter { it in setOf("-r", "-d", "-g", "-t") }
            val sendApks = apks.map { stageForShizuku(ctx, it) }
            try {
                val args = if (sendApks.size == 1) {
                    listOf("install") + flagList + sendApks[0].absolutePath
                } else {
                    listOf("install-multiple") + flagList + sendApks.map { it.absolutePath }
                }
                ctx.log("Installing $label on target…")
                // vc30: counting MB between adb's integer % reports;
                // bar capped at 99% until install success is confirmed.
                val totalBytes = apks.sumOf { it.length() }
                var installConfirmed = false
                val counter = CountingProgressTicker(totalBytes) { counting, total, _ ->
                    ctx.progress(if (installConfirmed) total else minOf(counting, total * 99 / 100),
                        total.coerceAtLeast(1),
                        "Installing $label · ${PushProgress.fmtBytes(counting)} / ${PushProgress.fmtBytes(total)}")
                }
                counter.start()
                val r = try {
                    binAdb(ctx, args, 900_000,
                        progressPercent = { pct -> counter.onPercent(pct) })
                } finally {
                    counter.stop()
                }
                ctx.log(r.output.trim().takeLast(1000))
                val (ok, reason) = BinaryOutputParser.installResult(r.output)
                if (!ok || r.exitCode != 0) throw IllegalStateException("Install failed: $reason")
                installConfirmed = true
                counter.finish()
                return if (apks.size == 1) "APK installed on target."
                else "$label installed on target (${apks.size} parts)."
            } finally {
                sendApks.zip(apks).forEach { (send, orig) ->
                    if (send != orig) try { send.delete() } catch (e: Exception) { /* staged cleanup */ }
                }
            }
        }
        val conn = connectAdb(ctx, 60)
        val remotes = apks.indices.map { "/data/local/tmp/superflasher-install-$it.apk" }
        try {
            val totalBytes = apks.sumOf { it.length() }
            var pushedBase = 0L
            apks.forEachIndexed { index, apk ->
                ctx.checkCancelled()
                ctx.log(
                    if (apks.size == 1) "Pushing ${apk.name} (${PushProgress.fmtBytes(apk.length())})…"
                    else "Pushing part ${index + 1}/${apks.size}: ${apk.name} (${PushProgress.fmtBytes(apk.length())})…",
                )
                val base = pushedBase
                FileInputStream(apk).use { input ->
                    conn.syncPush(input, apk.length(), remotes[index],
                        progress = { done, _ -> ctx.progress(base + done, totalBytes, "Pushing $label") },
                        cancelled = { ctx.cancelled() })
                }
                pushedBase += apk.length()
            }
            ctx.checkCancelled()
            // Verify every pushed part landed at full size before installing.
            val statOut = conn.shell(
                com.shivrajtode.superflasher.core.InstallCommands.statSizesCommand(remotes), 60_000)
            val remoteSizes = com.shivrajtode.superflasher.core.InstallCommands.parseStatSizes(statOut)
            if (remoteSizes.size != apks.size || remoteSizes.zip(apks).any { (r, a) -> r != a.length() }) {
                throw IllegalStateException(
                    "Pushed APK size mismatch on target (expected " +
                        apks.joinToString(",") { it.length().toString() } +
                        ", got ${remoteSizes.joinToString(",").ifEmpty { "none" }})")
            }
            ctx.log("All ${apks.size} part(s) verified on target (${PushProgress.fmtBytes(totalBytes)}).")
            ctx.log(if (apks.size == 1) "Installing on target…" else "Installing ${apks.size} parts on target…")
            val out = if (apks.size == 1) {
                conn.shell(
                    com.shivrajtode.superflasher.core.InstallCommands.installCommand(flags, remotes[0]),
                    300_000)
            } else {
                installSplitSession(ctx, conn, flags, apks, remotes, totalBytes)
            }
            ctx.log(out.trim())
            if ("Success" in out && "Failure" !in out) {
                return if (apks.size == 1) "APK installed on target."
                else "$label installed on target (${apks.size} parts)."
            }
            val reason = out.lineSequence().map { it.trim() }
                .firstOrNull { it.startsWith("Failure") || it.contains("INSTALL_FAILED") }
                ?: out.trim().lines().lastOrNull { it.isNotBlank() }
                ?: "unknown"
            throw IllegalStateException("Install failed: $reason")
        } finally {
            try { conn.shell("rm -f ${remotes.joinToString(" ")}", 30_000) } catch (e: Exception) { /* best effort */ }
            releaseAdb(conn)
        }
    }

    /**
     * Split install the way real adb does it: cmd package install-create,
     * install-write per part, install-commit. On-device `pm` has no
     * install-multiple subcommand. Abandons the session on any failure.
     * Returns the commit output.
     */
    private fun installSplitSession(
        ctx: JobContext, conn: AdbConnection, flags: String,
        apks: List<File>, remotes: List<String>, totalBytes: Long,
    ): String {
        val ic = com.shivrajtode.superflasher.core.InstallCommands
        val createOut = conn.shell(ic.installCreateCommand(flags, totalBytes), 120_000)
        ctx.log(createOut.trim())
        val sessionId = ic.parseSessionId(createOut)
            ?: throw IllegalStateException("Install failed: could not create install session: ${createOut.trim()}")
        try {
            apks.forEachIndexed { index, apk ->
                ctx.checkCancelled()
                val name = remotes[index].substringAfterLast('/')
                val writeOut = conn.shell(
                    ic.installWriteCommand(sessionId, apk.length(), name, remotes[index]), 300_000)
                ctx.log("Part ${index + 1}/${apks.size} written: ${writeOut.trim()}")
                if ("Success" !in writeOut) {
                    throw IllegalStateException("Install failed writing part ${index + 1}: ${writeOut.trim()}")
                }
            }
            ctx.checkCancelled()
            return conn.shell(ic.installCommitCommand(sessionId), 300_000)
        } catch (e: Exception) {
            try { conn.shell(ic.installAbandonCommand(sessionId), 30_000) } catch (x: Exception) { /* best effort */ }
            throw e
        }
    }

    fun rebootTarget(ctx: JobContext, target: String): String {
        // target: system, recovery, bootloader, fastbootd
        if (useBinaryAdb()) {
            if (wirelessConnected && deviceInfo() == null) {
                // Wi-Fi only: no USB kind to probe, reboot over TLS adb.
                val arg = when (target) {
                    "system" -> emptyList()
                    "recovery" -> listOf("recovery")
                    "bootloader" -> listOf("bootloader")
                    "fastbootd" -> listOf("fastboot")
                    else -> listOf(target)
                }
                binAdb(ctx, listOf("reboot") + arg, 60_000)
                return "Reboot to $target sent over Wi-Fi."
            }
            when (currentKind() ?: throw IllegalStateException("No device connected")) {
                DeviceKind.ADB -> {
                    val arg = when (target) {
                        "system" -> emptyList()
                        "recovery" -> listOf("recovery")
                        "bootloader" -> listOf("bootloader")
                        "fastbootd" -> listOf("fastboot")
                        else -> listOf(target)
                    }
                    binAdb(ctx, listOf("reboot") + arg, 60_000)
                }
                DeviceKind.FASTBOOT -> {
                    val arg = when (target) {
                        "system" -> listOf("reboot")
                        "recovery" -> listOf("reboot", "recovery")
                        "bootloader" -> listOf("reboot-bootloader")
                        "fastbootd" -> listOf("reboot", "fastboot")
                        else -> listOf("reboot", target)
                    }
                    binFastboot(ctx, arg, 60_000)
                }
                else -> throw IllegalStateException("Target is in ${currentDetected().headline}; reboot from here is not possible.")
            }
            return "Reboot to $target sent."
        }
        val info = deviceInfo() ?: throw IllegalStateException("No device connected")
        when (info.kind) {
            DeviceKind.ADB -> {
                val conn = connectAdb(ctx, 30)
                try {
                    conn.reboot(
                        when (target) {
                            "system" -> ""
                            "recovery" -> "recovery"
                            "bootloader" -> "bootloader"
                            "fastbootd" -> "fastboot"
                            else -> target
                        },
                    )
                } finally { invalidateAdb(conn) }
            }
            DeviceKind.FASTBOOT -> {
                val fb = connectFastboot(ctx, 30)
                try {
                    when (target) {
                        "system" -> fb.reboot()
                        "recovery" -> fb.rebootRecovery()
                        "bootloader" -> fb.rebootBootloader()
                        "fastbootd" -> fb.rebootFastbootd()
                        else -> fb.rawCommand("reboot-$target")
                    }
                } finally { fb.close() }
            }
            else -> throw IllegalStateException("Target is in ${info.kind.label}; reboot from here is not possible.")
        }
        return "Reboot to $target sent."
    }

    /** GSI: stage1 vbmeta (bootloader), stage2 fastbootd, stage3 system/super. */
    fun gsiFlash(
        ctx: JobContext,
        mode: String, // clean, dirty, dirty-super
        vbmeta: File?,
        image: File,
    ): String {
        if (useBinary()) {
            waitFor(DeviceKind.FASTBOOT, 60, ctx)
            if (vbmeta != null) {
                ctx.log("== Step 1/3: vbmeta in bootloader ==")
                if (binGetvar(ctx, "is-userspace") == "yes") {
                    binFastboot(ctx, listOf("reboot-bootloader"), 60_000)
                    Thread.sleep(4000); waitFor(DeviceKind.FASTBOOT, 60, ctx)
                }
                ctx.writingPartition(true)
                try {
                    val r = binaryFlash(ctx, "vbmeta", vbmeta, 600_000)
                    ctx.log(r.output.trim().takeLast(800))
                    if (r.exitCode != 0 || !BinaryOutputParser.fastbootOk(r.output)) {
                        throw IllegalStateException("vbmeta flash failed (exit=${r.exitCode})")
                    }
                } finally { ctx.writingPartition(false) }
            }
            ctx.log("== Step 2/3: reboot to fastbootd ==")
            if (binGetvar(ctx, "is-userspace") != "yes") {
                binFastboot(ctx, listOf("reboot", "fastboot"), 60_000)
                Thread.sleep(4000); waitFor(DeviceKind.FASTBOOT, 90, ctx)
            }
            if (binGetvar(ctx, "is-userspace") != "yes") {
                throw IllegalStateException("Target did not come back in fastbootd. Check its screen and run GSI again.")
            }
            val partition = if (mode == "dirty-super") "super" else "system"
            ctx.log("== Step 3/3: flash $partition ($mode) ==")
            ctx.writingPartition(true)
            try {
                if (mode == "clean") {
                    binFastboot(ctx, listOf("delete-logical-partition", "product"), 120_000)
                }
                var r = binaryFlash(ctx, partition, image)
                ctx.log(r.output.trim().takeLast(800))
                if ((r.exitCode != 0 || !BinaryOutputParser.fastbootOk(r.output)) &&
                    mode == "clean" && r.output.contains("space", true)) {
                    ctx.log("Not enough space; freeing logical partitions and retrying…")
                    for (part in listOf("system_ext", "system_ext_a", "system_ext_b", "product", "product_a", "product_b")) {
                        binFastboot(ctx, listOf("delete-logical-partition", part), 120_000)
                    }
                    r = binaryFlash(ctx, partition, image)
                    ctx.log(r.output.trim().takeLast(800))
                }
                if (r.exitCode != 0 || !BinaryOutputParser.fastbootOk(r.output)) {
                    throw IllegalStateException("GSI flash failed (exit=${r.exitCode})")
                }
            } finally { ctx.writingPartition(false) }
            return if (mode == "clean") "GSI flashed. Now on the device: open Recovery, then Factory reset."
            else "GSI flashed (dirty). Reboot normally; no factory reset needed."
        }
        if (vbmeta != null) {
            ctx.log("== Step 1/3: vbmeta in bootloader ==")
            var fb = connectFastboot(ctx, 60)
            try {
                if (fb.isUserspaceFastboot()) {
                    ctx.log("Target is in fastbootd; vbmeta needs bootloader. Rebooting…")
                    fb.rebootBootloader()
                    fb.close()
                    Thread.sleep(4000)
                    fb = connectFastboot(ctx, 60)
                }
                ctx.writingPartition(true)
                // --disable-verification equivalent: flash vbmeta with flags via
                // download + flash; bootloader honours vbmeta flags in image.
                fb.flashImage("vbmeta", vbmeta,
                    progress = { d, t, l -> ctx.progress(d, t, if (l == "Downloading") FlashProgress.sendingLabel("vbmeta", d, t) else l) },
                    cancelled = { ctx.cancelled() })
                ctx.log("vbmeta flashed")
            } finally {
                ctx.writingPartition(false)
                fb.close()
            }
        }
        ctx.log("== Step 2/3: reboot to fastbootd ==")
        var fb2 = connectFastboot(ctx, 60)
        try {
            if (!fb2.isUserspaceFastboot()) {
                fb2.rebootFastbootd()
                fb2.close()
                Thread.sleep(4000)
                fb2 = connectFastboot(ctx, 90)
            }
            if (!fb2.isUserspaceFastboot()) {
                throw IllegalStateException("Target did not come back in fastbootd. Check its screen and run GSI again.")
            }
            ctx.log("fastbootd is up")
            val partition = if (mode == "dirty-super") "super" else "system"
            ctx.log("== Step 3/3: flash $partition ($mode) ==")
            ctx.writingPartition(true)
            if (mode == "clean") {
                try { fb2.rawCommand("delete-logical-partition:product") } catch (e: Exception) {
                    ctx.log("delete-logical-partition product: ${e.message}")
                }
            }
            try {
                fb2.flashImage(partition, image,
                    progress = { d, t, l -> ctx.progress(d, t, if (l == "Downloading") FlashProgress.sendingLabel(partition, d, t) else l) },
                    cancelled = { ctx.cancelled() })
            } catch (e: Exception) {
                if (mode == "clean" && (e.message?.contains("space", true) == true)) {
                    ctx.log("Not enough space; freeing logical partitions and retrying…")
                    for (p in listOf("system_ext", "system_ext_a", "system_ext_b", "product", "product_a", "product_b")) {
                        try { fb2.rawCommand("delete-logical-partition:$p") } catch (ex: Exception) {
                            ctx.log("delete $p: ${ex.message}")
                        }
                    }
                    fb2.flashImage(partition, image,
                        progress = { d, t, l -> ctx.progress(d, t, if (l == "Downloading") FlashProgress.sendingLabel(partition, d, t) else l) },
                        cancelled = { ctx.cancelled() })
                } else throw e
            }
        } finally {
            ctx.writingPartition(false)
            fb2.close()
        }
        return if (mode == "clean") {
            "GSI flashed. Now on the device: open Recovery, then Factory reset."
        } else {
            "GSI flashed (dirty). Reboot normally; no factory reset needed."
        }
    }

    /** Black-screen recovery fix: mount vendor. */
    fun recoveryFix(ctx: JobContext): String {
        if (useBinary()) {
            ctx.log("Waiting for target in recovery…")
            waitForAny(setOf(DeviceKind.ADB), 90, ctx)
            ctx.log(binShell(ctx, "getprop ro.twrp.boot 2>/dev/null; echo ---; ls /tmp/recovery.log 2>/dev/null", 30_000).trim())
            ctx.log("Mounting vendor…")
            ctx.log(binShell(ctx, "mount -t ext4 /dev/block/mapper/vendor /vendor 2>&1; echo RC:\$?", 60_000).trim())
            val mounts = binShell(ctx, "mount | grep ' /vendor '", 30_000)
            if (mounts.contains("/vendor")) {
                ctx.log(binShell(ctx, "ls /vendor | head -n 8", 30_000).trim())
                return "Vendor mounted. Check the target screen now."
            }
            ctx.log(binShell(ctx, "ls -l /dev/block/mapper", 30_000).trim())
            throw IllegalStateException("Vendor still not mounted. See /dev/block/mapper listing in log.")
        }
        ctx.log("Waiting for target in recovery…")
        val conn = connectAdb(ctx, 90)
        try {
            val state = conn.shell("getprop ro.twrp.boot 2>/dev/null; echo ---; ls /tmp/recovery.log 2>/dev/null", 30_000)
            ctx.log(state.trim())
            ctx.log("Mounting vendor…")
            val out = conn.shell("mount -t ext4 /dev/block/mapper/vendor /vendor 2>&1; echo RC:\$?", 60_000)
            ctx.log(out.trim())
            val mounts = conn.shell("mount | grep ' /vendor '", 30_000)
            if (mounts.contains("/vendor")) {
                val listing = conn.shell("ls /vendor | head -n 8", 30_000)
                ctx.log(listing.trim())
                return "Vendor mounted. Check the target screen now."
            }
            val mapper = conn.shell("ls -l /dev/block/mapper", 30_000)
            ctx.log(mapper.trim())
            throw IllegalStateException("Vendor still not mounted. See /dev/block/mapper listing in log.")
        } finally {
            releaseAdb(conn)
        }
    }

    fun fixConnection(ctx: JobContext): String {
        return try {
            ctx.checkCancelled()
            fixConnectionInner(ctx).also { ctx.checkCancelled() }
        } catch (e: JobCancelledException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = e.message ?: e.javaClass.simpleName
            throw IllegalStateException(
                "Connection check failed: $reason. Replug the OTG cable, unlock the target, " +
                    "allow USB debugging, then tap Refresh status.",
                e,
            )
        }
    }

    private fun fixConnectionInner(ctx: JobContext): String {
        // FlashKit-style: probe with binaries (Root/Shizuku) or USB list
        // (Non-root). No permission popup in Root/Shizuku, ever.
        var d = detectNow()
        ctx.log("Detected: ${d.headline}${d.serial?.let { " · $it" } ?: ""}${d.model?.let { " · $it" } ?: ""}${d.usbId?.let { " · USB $it" } ?: ""} (Mode: ${currentMode().label})")
        fun healthy(x: DetectedDevice) = x.state in setOf(
            DetectedState.ADB_DEVICE, DetectedState.RECOVERY, DetectedState.SIDELOAD,
            DetectedState.FASTBOOT, DetectedState.FASTBOOTD,
        )
        if (useBinary() && !healthy(d) && d.state != DetectedState.NONE &&
            d.state != DetectedState.BROM && d.state != DetectedState.EDL
        ) {
            ctx.log("Restarting adb server through ${currentMode().label}…")
            try {
                binary.runScript(currentMode(),
                    "'${binary.adbPath.absolutePath}' kill-server 2>/dev/null; sleep 1; " +
                    "chmod 666 /dev/bus/usb/*/* 2>/dev/null; " +
                    "'${binary.adbPath.absolutePath}' start-server 2>&1", 30_000)
            } catch (e: Exception) { ctx.log("Server restart: ${e.message}") }
            // A restarted adb server needs time to re-enumerate USB
            // (recovery sideload especially): re-detect with retries
            // instead of judging from one immediate empty probe.
            for (attempt in 1..6) {
                Thread.sleep(1500)
                d = detectNow()
                ctx.log("After restart (try $attempt): ${d.headline}${d.serial?.let { " · $it" } ?: ""}")
                if (healthy(d)) break
            }
        }
        return when (d.state) {
            DetectedState.NONE -> "No device. Check cable and target mode, then Refresh."
            DetectedState.BROM -> "MediaTek BROM mode: adb/fastboot cannot talk to it. Boot to recovery/bootloader with key combo, or use a BROM tool (SP Flash Tool / mtkclient)."
            DetectedState.EDL -> "Qualcomm EDL mode: adb/fastboot cannot talk to it. It needs an EDL/firehose tool."
            DetectedState.SIDELOAD -> "Recovery sideload ready. Use Sideload ROM to send the zip."
            DetectedState.ADB_DEVICE -> "ADB connection OK${d.model?.let { " — $it" } ?: ""}."
            DetectedState.RECOVERY -> "Recovery ADB connection OK${d.model?.let { " — $it" } ?: ""}."
            DetectedState.FASTBOOT -> {
                if (useBinary()) ctx.log(binFastboot(ctx, listOf("getvar", "all"), 60_000)
                    .output.lineSequence().take(30).joinToString("\n"))
                "Fastboot connection OK."
            }
            DetectedState.FASTBOOTD -> "Fastbootd connection OK."
            DetectedState.UNAUTHORIZED -> "Target is unauthorized. Unlock it and tap Allow USB debugging, then Refresh."
            DetectedState.OFFLINE -> "Target is offline. Replug the OTG cable, then Refresh."
            DetectedState.UNKNOWN_USB -> "USB device seen but adb/fastboot is not answering. ${d.hint}"
        }
    }

    /** Console: preset/custom command routed by prefix adb/fastboot/shell. */
    /** Host Flasher folder: Download/SuperFlasher (created if needed). */
    fun flasherDir(): File {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "SuperFlasher",
        )
        dir.mkdirs()
        return dir
    }


    /**
     * vc56: Console fastboot entry (Root/Shizuku binary route).
     * `-w`/`format` are intercepted (see ConsoleCommands.fastbootWipePlan):
     * the bundled binary cannot exec its sibling mke2fs helper inside
     * an APK, so it erased userdata then failed generating the image.
     * Erasing userdata makes the bootloader/fastbootd format it —
     * the same result as recovery Format data, in every mode.
     */
    private fun runFastbootConsole(ctx: JobContext, args: List<String>): BinaryTransport.Result {
        val plan = ConsoleCommands.fastbootWipePlan(args)
            ?: return binFastboot(ctx, args, 900_000)
        val lines = mutableListOf<String>()
        ctx.writingPartition(true)
        try {
            for (part in plan.partitions) {
                ctx.log("Formatting $part (erase)…")
                val r = binFastboot(ctx, plan.serialArgs + listOf("erase", part), 600_000)
                val out = r.output.trim()
                if (out.isNotBlank()) lines += out
                val ok = r.exitCode == 0 && BinaryOutputParser.fastbootOk(r.output)
                if (!ok) {
                    if (part in plan.required) {
                        throw IllegalStateException(
                            "Format $part failed (exit=${r.exitCode}): " +
                                out.lineSequence().lastOrNull { it.isNotBlank() }.orEmpty())
                    }
                    lines += "$part: skipped (not present on this device)"
                    ctx.log("$part erase not OK — skipped (partition may not exist)")
                }
            }
        } finally { ctx.writingPartition(false) }
        lines += "Format done: ${plan.required.joinToString()} wiped. " +
            "The phone will set up fresh data on next boot."
        var exit = 0
        if (plan.remainingArgs.isNotEmpty()) {
            val r = binFastboot(ctx, plan.serialArgs + plan.remainingArgs, 900_000)
            exit = r.exitCode
            if (r.output.isNotBlank()) lines += r.output.trim()
        }
        return BinaryTransport.Result(exit, lines.joinToString("\n"))
    }

    fun consoleCommand(ctx: JobContext, raw: String): String {
        val cmd = raw.trim()
        // vc56: no auto reboot-to-sideload anywhere, Console included.
        if (cmd.replace(Regex("\\s+"), " ").lowercase() in
            setOf("adb reboot sideload", "adb reboot-sideload")) {
            throw IllegalStateException(SideloadFlow.MANUAL_SIDELOAD_INSTRUCTION)
        }
        if (useBinaryAdb()) {
            fun splitArgs(text: String): List<String> {
                val out = mutableListOf<String>(); val cur = StringBuilder(); var quote: Char? = null
                for (c in text) {
                    when {
                        quote != null -> if (c == quote) quote = null else cur.append(c)
                        c == '"' || c == '\'' -> quote = c
                        c.isWhitespace() -> if (cur.isNotEmpty()) { out += cur.toString(); cur.clear() }
                        else -> cur.append(c)
                    }
                }
                if (cur.isNotEmpty()) out += cur.toString()
                return out
            }
            return when {
                cmd.startsWith("fastboot ") -> {
                    // fastboot fetch lands in Download/SuperFlasher by default.
                    val rw = ConsoleCommands.rewriteFastbootFetch(
                        splitArgs(cmd.removePrefix("fastboot ").trim()), flasherDir().absolutePath)
                    val r = runFastbootConsole(ctx, rw.args)
                    val out = r.output.trim()
                    if (rw.savedTo != null && r.exitCode == 0) "$out\nSaved to: ${rw.savedTo}" else out
                }
                cmd.startsWith("adb ") -> {
                    // adb pull lands in Download/SuperFlasher by default
                    // (relative destination joins it, absolute respected).
                    val rw = ConsoleCommands.rewriteAdbPull(
                        splitArgs(cmd.removePrefix("adb ").trim()), flasherDir().absolutePath)
                    val r = binAdb(ctx, rw.args, 900_000)
                    val out = r.output.trim()
                    if (rw.savedTo != null && r.exitCode == 0) "$out\nSaved to: ${rw.savedTo}" else out
                }
                currentKind() == DeviceKind.FASTBOOT ->
                    runFastbootConsole(ctx, splitArgs(cmd)).output.trim()
                else -> binShell(ctx, cmd, 900_000).trim()
            }
        }
        return when {
            cmd.startsWith("fastboot ") -> {
                val fb = connectFastboot(ctx, 30)
                try {
                    val rest = cmd.removePrefix("fastboot ").trim()
                    when {
                        rest == "devices" -> usb.listDevices().joinToString("\n") {
                            "${it.serial ?: it.device.deviceName}\t${it.kind.label}"
                        }.ifBlank { "no devices" }
                        rest == "getvar all" -> fb.getvarAll().entries.joinToString("\n") { "${it.key}: ${it.value}" }
                        rest.startsWith("getvar ") -> "${rest.removePrefix("getvar ")}: ${fb.getvar(rest.removePrefix("getvar ").trim())}"
                        rest == "reboot" -> { fb.reboot(); "Reboot sent" }
                        rest == "reboot bootloader" -> { fb.rebootBootloader(); "Reboot to bootloader sent" }
                        rest == "reboot recovery" -> { fb.rebootRecovery(); "Reboot to recovery sent" }
                        rest == "reboot fastboot" -> { fb.rebootFastbootd(); "Reboot to fastbootd sent" }
                        rest == "continue" -> fb.rawCommand("continue")
                        rest == "-w" || rest.startsWith("-w ") ||
                            rest == "format" || rest.startsWith("format ") ||
                            rest.startsWith("format:") -> {
                            val plan = ConsoleCommands.fastbootWipePlan(
                                ConsoleCommands.splitArgs(rest))
                                ?: throw IllegalStateException(
                                    "Usage: fastboot -w  OR  fastboot format userdata")
                            val done = mutableListOf<String>()
                            for (part in plan.partitions) {
                                try {
                                    ctx.log("Formatting $part (erase)…")
                                    fb.erase(part); done += part
                                } catch (e: Exception) {
                                    if (part in plan.required) throw e
                                    ctx.log("$part skipped (may not exist): ${e.message}")
                                }
                            }
                            "Format done: ${done.joinToString()} wiped. " +
                                "The phone will set up fresh data on next boot."
                        }
                        rest.startsWith("erase ") -> { val part = rest.removePrefix("erase ").trim(); fb.erase(part); "Erased $part" }
                        rest.startsWith("flashing ") -> fb.rawCommand("flashing:" + rest.removePrefix("flashing ").trim().replace(' ', ':'))
                        rest.startsWith("oem ") -> fb.rawCommand("oem " + rest.removePrefix("oem ").trim())
                        rest.startsWith("set_active ") -> fb.rawCommand("set_active:" + rest.removePrefix("set_active ").trim())
                        else -> fb.rawCommand(rest.replace(' ', ':'))
                    }
                } finally { fb.close() }
            }
            cmd.startsWith("adb shell ") -> {
                val conn = connectAdb(ctx, 30)
                try { conn.shell(cmd.removePrefix("adb shell ").trim()).trim() } finally { releaseAdb(conn) }
            }
            cmd.startsWith("adb ") -> {
                val rest = cmd.removePrefix("adb ").trim()
                when {
                    rest == "devices" || rest == "devices -l" -> usb.listDevices().joinToString("\n") {
                        "${it.serial ?: it.device.deviceName}\t${it.kind.label}"
                    }.ifBlank { "no devices" }
                    rest == "get-state" -> (deviceInfo()?.kind?.label ?: "no device")
                    rest.startsWith("logcat") -> {
                        val conn = connectAdb(ctx, 30)
                        try { conn.shell(rest, 60_000).trim() } finally { releaseAdb(conn) }
                    }
                    rest == "remount" -> {
                        val conn = connectAdb(ctx, 30)
                        try { conn.shell("mount -o rw,remount / 2>&1; echo RC:\$?", 60_000).trim() } finally { releaseAdb(conn) }
                    }
                    rest.startsWith("pull ") -> {
                        val rw = ConsoleCommands.rewriteAdbPull(
                            ConsoleCommands.splitArgs(rest), flasherDir().absolutePath)
                        val remote = rw.args.getOrNull(1)
                            ?: throw IllegalStateException("Usage: adb pull <remote> [local]")
                        val destArg = rw.savedTo ?: flasherDir().absolutePath
                        val dest = if (destArg.endsWith("/"))
                            File(destArg, remote.trimEnd('/').substringAfterLast('/'))
                        else File(destArg)
                        dest.parentFile?.mkdirs()
                        targetPull(ctx, remote, dest) + "\nSaved to: ${dest.absolutePath}"
                    }
                    rest.startsWith("reboot") -> rebootTarget(ctx, rest.removePrefix("reboot").trim().ifBlank { "system" })
                    else -> throw IllegalStateException("Unsupported adb command here. Use 'adb shell <cmd>', 'adb devices', 'adb reboot …' or 'fastboot <cmd>'.")
                }
            }
            else -> {
                // Bare command = target shell if ADB, else fastboot raw.
                val info = deviceInfo() ?: throw IllegalStateException("No device connected")
                if (info.kind == DeviceKind.FASTBOOT) {
                    val fb = connectFastboot(ctx, 30)
                    try { fb.rawCommand(cmd) } finally { fb.close() }
                } else {
                    val conn = connectAdb(ctx, 30)
                    try { conn.shell(cmd).trim() } finally { releaseAdb(conn) }
                }
            }
        }
    }

    // ---- Target files ----

    data class TargetListing(
        val path: String,
        val entries: List<TargetEntry>,
        val note: String? = null,
    )

    /** Quiet shell (no job log / cancel-hook pollution) for listings. */
    private fun quietShell(command: String, timeoutMs: Long = 60_000): BinaryTransport.Result {
        if (wirelessConnected) {
            return binary.runWirelessAdb(null,
                listOf("-s", "$wirelessHost:$wirelessPort", "shell", command), timeoutMs)
        }
        val mode = currentMode()
        return binary.run(null, mode, "adb", listOf("shell", command), timeoutMs)
    }

    /** True sizes via one stat batch (ls/sync sizes lie for some files). */
    private fun statSizesBinary(path: String): Map<String, Long> = runCatching {
        val q = BinaryOutputParser.shellQuote(path.trimEnd('/').ifEmpty { "/" })
        val glob = if (path == "/") "/* /.[!.]*" else "$q/* $q/.[!.]*"
        TargetFilesLogic.parseStatBatch(
            quietShell("stat -c '%s|%n' $glob 2>/dev/null").output, path)
    }.getOrDefault(emptyMap())

    private fun listOneBinary(path: String): TargetListing {
        // No 2>/dev/null: vc12 swallowed ls errors and showed a fake
        // "This folder is empty." (recovery /sdcard unmounted).
        val r = quietShell("ls -la " + BinaryOutputParser.shellQuote(path))
        val entries = TargetFilesLogic.mergeStatSizes(
            TargetFilesLogic.parseLsLa(r.output), statSizesBinary(path))
        val errLines = r.output.lineSequence().map { it.trim() }
            .filter { it.contains("Permission denied", true) || it.contains("No such file", true) ||
                it.contains("Not a directory", true) || it.contains("cannot", true) }
            .toList()
        if (entries.isEmpty() && (r.exitCode != 0 || errLines.isNotEmpty())) {
            throw IllegalStateException(
                errLines.firstOrNull() ?: "Could not list $path (exit ${r.exitCode}): " +
                    r.output.trim().lines().lastOrNull { it.isNotBlank() }.orEmpty(),
            )
        }
        return TargetListing(path, entries,
            note = if (errLines.isNotEmpty()) "Some items could not be read: ${errLines.first()}" else null)
    }

    /**
     * List [root]/[path]. Internal storage in recovery tries
     * /sdcard -> /storage/emulated/0 -> /data/media/0; SD card in recovery
     * tries /external_sd -> /sdcard1 -> /storage/<id>. Empty recovery
     * internal storage is reported truthfully (data not decrypted/mounted),
     * never as a fake empty folder.
     */
    fun targetList(root: FilesRoot, path: String, sdPath: String?): TargetListing {
        val inRecovery = currentDetected().state == DetectedState.RECOVERY
        if (!useBinaryAdb()) {
            // Non-root sync protocol; needs a JobContext-free path, so use
            // the cached session via a minimal context from jobs is not
            // available here — connectAdb needs ctx. Callers in non-root
            // go through targetListNonRoot below.
            throw IllegalStateException("NON_ROOT_LIST")
        }
        val candidates = TargetFilesLogic.candidatesFor(root, path, sdPath, inRecovery)
        var lastError: Exception? = null
        var emptyListing: TargetListing? = null
        for (cand in candidates) {
            try {
                val listing = listOneBinary(cand)
                if (listing.entries.isNotEmpty()) {
                    return if (cand != candidates.first())
                        listing.copy(note = "Showing $cand" + (listing.note?.let { " · $it" } ?: ""))
                    else listing
                }
                if (emptyListing == null) emptyListing = listing
            } catch (e: Exception) { lastError = e }
        }
        if (emptyListing != null) {
            val note = when {
                root == FilesRoot.INTERNAL && inRecovery ->
                    "Internal storage looks empty in recovery — data is probably not decrypted/mounted yet. " +
                        "Decrypt/mount data in recovery, or browse Root Directory / SD Card."
                root == FilesRoot.SD_CARD && inRecovery ->
                    "SD card looks empty or is not mounted in recovery. Check the card is inserted and mounted."
                else -> emptyListing.note
            }
            return emptyListing.copy(note = note)
        }
        throw IllegalStateException(lastError?.message ?: "Could not list $path")
    }

    /**
     * In-app engine listing (Non-root, and Shizuku fallback when its
     * shell-uid adb cannot see USB / the SD FUSE view). Shell ls + stat
     * batch for true sizes (sync LIST size is uint32 and wraps >4GB);
     * sync LIST only as fallback. SD/internal candidates tried in order,
     * errors truthful, never a fake empty folder.
     */
    fun targetListNonRoot(
        ctx: JobContext, root: FilesRoot, path: String, sdPath: String?,
        allowInApp: Boolean = false,
    ): TargetListing {
        val inRecovery = currentDetected().state == DetectedState.RECOVERY
        val candidates = TargetFilesLogic.candidatesFor(root, path, sdPath, inRecovery)
        val conn = connectAdb(ctx, 30, allowInApp = allowInApp,
            kinds = setOf(DeviceKind.ADB))
        try {
            var lastError: Exception? = null
            var empty: TargetListing? = null
            for (cand in candidates) {
                try {
                    val listing = listOneInApp(conn, cand)
                    if (listing.entries.isNotEmpty()) {
                        return if (cand != candidates.first())
                            listing.copy(note = "Showing $cand") else listing
                    }
                    if (empty == null) empty = listing
                } catch (e: Exception) { lastError = e }
            }
            if (empty != null) {
                val note = when {
                    root == FilesRoot.SD_CARD ->
                        "SD card looks empty or is not mounted/accessible in this mode. " +
                            "Check the card is inserted; in recovery mount external storage."
                    root == FilesRoot.INTERNAL && inRecovery ->
                        "Internal storage looks empty in recovery — data is probably not decrypted/mounted yet."
                    else -> empty.note
                }
                return empty.copy(note = note)
            }
            throw IllegalStateException(
                lastError?.message ?: "Could not list $path in this mode")
        } finally { releaseAdb(conn) }
    }

    fun targetListNonRoot(ctx: JobContext, path: String): TargetListing =
        targetListNonRoot(ctx, FilesRoot.INTERNAL, path, null)

    private fun listOneInApp(conn: AdbConnection, path: String): TargetListing {
        val out = runCatching {
            conn.shell("ls -la " + BinaryOutputParser.shellQuote(path) + " 2>&1", 30_000)
        }.getOrDefault("")
        val parsed = TargetFilesLogic.parseLsLa(out)
        val err = out.lineSequence().map { it.trim() }.firstOrNull {
            it.contains("Permission denied", true) || it.contains("No such file", true) ||
                it.contains("Not a directory", true)
        }
        if (parsed.isNotEmpty() || (err == null && out.isNotBlank())) {
            val q = BinaryOutputParser.shellQuote(path.trimEnd('/').ifEmpty { "/" })
            val glob = if (path == "/") "/* /.[!.]*" else "$q/* $q/.[!.]*"
            val sizes = runCatching {
                TargetFilesLogic.parseStatBatch(
                    conn.shell("stat -c '%s|%n' $glob 2>/dev/null", 30_000), path)
            }.getOrDefault(emptyMap())
            return TargetListing(path, TargetFilesLogic.mergeStatSizes(parsed, sizes),
                note = err?.let { "Some items could not be read: $it" })
        }
        // Shell ls unusable (very old recovery): sync LIST fallback.
        try {
            val entries = conn.syncList(path)
                .filter { it.name != "." && it.name != ".." }
                .map { e ->
                    TargetEntry(e.name, e.isDir, (e.mode and 0xF000) == 0xA000, null, e.size,
                        if (e.isDir) "drwxr-xr-x" else "-rw-r--r--", "")
                }
            if (entries.isEmpty() && err != null) throw IllegalStateException(err)
            return TargetListing(path, entries)
        } catch (e: Exception) {
            throw IllegalStateException(err ?: e.message ?: "Could not list $path")
        }
    }

    /** SD detect via in-app engine (Non-root / Shizuku fallback). */
    fun detectSdCardInApp(ctx: JobContext, allowInApp: Boolean = false): String? {
        sdCache?.let { (at, path) ->
            if (System.currentTimeMillis() - at < 30_000 && path != null) return path
        }
        val inRecovery = currentDetected().state == DetectedState.RECOVERY
        val found = runCatching {
            val conn = connectAdb(ctx, 30, allowInApp = allowInApp,
                kinds = setOf(DeviceKind.ADB))
            try {
                if (inRecovery) {
                    val names = TargetFilesLogic.parseLsLa(
                        conn.shell("ls -la / 2>/dev/null", 20_000)).map { it.name }.toSet()
                    TargetFilesLogic.recoverySdPathFromLsRoot(names)?.let { return@runCatching it }
                }
                val lsStorage = conn.shell("ls /storage 2>/dev/null; ls /mnt/media_rw 2>/dev/null", 20_000)
                val sm = if (inRecovery) "" else
                    runCatching { conn.shell("sm list-volumes 2>/dev/null", 20_000) }.getOrDefault("")
                TargetFilesLogic.parseStorageListing(lsStorage, sm)
            } finally { releaseAdb(conn) }
        }.getOrNull()
        if (found != null) sdCache = System.currentTimeMillis() to found
        return found
    }

    /** Detect external SD card path on target, or null when absent. */
    @Volatile private var sdCache: Pair<Long, String?>? = null

    fun detectSdCard(): String? {
        if (!useBinaryAdb()) return null
        // SD probing is 2-3 shell round-trips; cache 30s so returning to
        // the Files tab does not repeat the slow loading every time.
        sdCache?.let { (at, path) ->
            if (System.currentTimeMillis() - at < 30_000) return path
        }
        val found = detectSdCardUncached()
        sdCache = System.currentTimeMillis() to found
        return found
    }

    private fun detectSdCardUncached(): String? {
        val inRecovery = currentDetected().state == DetectedState.RECOVERY
        return try {
            if (inRecovery) {
                val rootNames = runCatching {
                    TargetFilesLogic.parseLsLa(quietShell("ls -la /").output).map { it.name }.toSet()
                }.getOrDefault(emptySet())
                TargetFilesLogic.recoverySdPathFromLsRoot(rootNames)?.let { return it }
            }
            val lsStorage = runCatching { quietShell("ls /storage").output }.getOrDefault("")
            val sm = if (inRecovery) "" else
                runCatching { quietShell("sm list-volumes").output }.getOrDefault("")
            TargetFilesLogic.parseStorageListing(lsStorage, sm)
        } catch (e: Exception) { null }
    }

    fun targetPull(ctx: JobContext, remote: String, dest: File, isDir: Boolean = false): String {
        if (useBinaryAdb()) {
            dest.parentFile?.mkdirs()
            if (dest.exists() && !isDir) dest.delete()
            val r = binAdb(ctx, listOf("pull", remote, dest.absolutePath), 900_000,
                progressPercent = { pct -> ctx.progress(pct.toLong(), 100, "Pulling") })
            ctx.log(r.output.trim().takeLast(600))
            if (r.exitCode != 0 || !dest.exists())
                throw IllegalStateException("Copy failed: ${r.output.trim().lines().lastOrNull { it.isNotBlank() }}")
            val size = if (dest.isDirectory)
                dest.walkTopDown().filter { it.isFile }.sumOf { it.length() } else dest.length()
            return "Copied $remote ($size bytes) to ${dest.absolutePath}"
        }
        val conn = connectAdb(ctx, 30)
        try {
            if (isDir) {
                dest.mkdirs()
                var count = 0
                fun pullDir(remoteDir: String, localDir: File) {
                    for (e in conn.syncList(remoteDir)) {
                        if (e.name == "." || e.name == "..") continue
                        val r = TargetFilesLogic.joinPath(remoteDir, e.name)
                        val l = File(localDir, e.name)
                        if (e.isDir) { l.mkdirs(); pullDir(r, l) } else {
                            FileOutputStream(l).use { out ->
                                conn.syncPull(r, out, progress = { ctx.progress(it, 0, "Pulling") },
                                    cancelled = { ctx.cancelled() })
                            }
                            count++
                        }
                    }
                }
                pullDir(remote, dest)
                return "Copied folder $remote ($count files) to ${dest.absolutePath}"
            }
            FileOutputStream(dest).use { out ->
                val total = conn.syncPull(remote, out,
                    progress = { done -> ctx.progress(done, 0, "Pulling") },
                    cancelled = { ctx.cancelled() })
                return "Copied $remote ($total bytes) to ${dest.absolutePath}"
            }
        } finally { releaseAdb(conn) }
    }

    fun targetPush(ctx: JobContext, file: File, remoteDir: String): String {
        val remote = TargetFilesLogic.joinPath(remoteDir, file.name)
        val total = file.length()
        ctx.progress(0, total, PushProgress.label(0, total))
        if (useBinaryAdb()) {
            fun pushFailure(output: String): Nothing {
                val tail = output.trim().lines().lastOrNull { it.isNotBlank() }.orEmpty()
                val hint = if (tail.contains("Read-only", true) || tail.contains("Permission denied", true))
                    " This location is read-only or not writable — mount it read-write in recovery / use Internal storage or SD Card." else ""
                throw IllegalStateException("Push failed: $tail$hint")
            }
            if (total <= PushProgress.SINGLE_PUSH_MAX) {
                val counter = CountingProgressTicker(total) { counting, t, _ ->
                    ctx.progress(counting, t, PushProgress.label(counting, t))
                }
                counter.start()
                val r = try {
                    binAdb(ctx, listOf("push", file.absolutePath, remote), 900_000,
                        progressPercent = { pct -> counter.onPercent(pct) })
                } finally {
                    counter.stop()
                }
                ctx.log(r.output.trim().takeLast(600))
                if (r.exitCode != 0) pushFailure(r.output)
                counter.finish()
            } else {
                // adb push prints no % without a TTY, so push in chunks and
                // report exact bytes after each chunk (dialog bar + % +
                // MB/total, wavy notification). First chunk lands directly
                // on the destination; later chunks append via a part file.
                val chunks = PushProgress.chunkSizes(total)
                val part = "$remote.sfa-part"
                val chunkFile = File(context.cacheDir, "sfa-push-chunk.tmp")
                var done = 0L
                var lastLoggedPct = -10
                ctx.log("Pushing ${file.name} (${PushProgress.fmtBytes(total)}) in ${chunks.size} chunks…")
                // vc30: MB counts live inside each chunk too, at the
                // rate measured from finished chunks, capped below
                // the next chunk boundary.
                val counter = CountingProgressTicker(total) { counting, t, _ ->
                    ctx.progress(counting, t, PushProgress.label(counting, t))
                }
                counter.start()
                try {
                    java.io.RandomAccessFile(file, "r").use { input ->
                        chunks.forEachIndexed { index, size ->
                            ctx.checkCancelled()
                            FileOutputStream(chunkFile).use { out ->
                                val buffer = ByteArray(256 * 1024)
                                var left = size
                                while (left > 0) {
                                    val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                                    if (read < 0) throw IllegalStateException("Could not read ${file.name} fully")
                                    out.write(buffer, 0, read)
                                    left -= read
                                }
                            }
                            val dest = if (index == 0) remote else part
                            val r = binAdb(ctx, listOf("push", chunkFile.absolutePath, dest),
                                900_000, quiet = true)
                            if (r.exitCode != 0) pushFailure(r.output)
                            if (index > 0) {
                                val q = BinaryOutputParser.shellQuote(part)
                                val qr = BinaryOutputParser.shellQuote(remote)
                                val cat = binAdb(ctx, listOf("shell", "cat $q >> $qr && rm -f $q"),
                                    300_000, quiet = true)
                                if (cat.exitCode != 0) pushFailure(cat.output)
                            }
                            done += size
                            val nextSize = chunks.getOrElse(index + 1) { 0L }
                            counter.onBytes(done,
                                if (nextSize > 0) minOf(total, done + nextSize) - 1 else total)
                            val pct = PushProgress.percent(done, total)
                            if (pct - lastLoggedPct >= 10 || pct == 100) {
                                lastLoggedPct = pct
                                ctx.log("${PushProgress.label(done, total)} ($pct%)")
                            }
                        }
                    }
                } finally {
                    counter.stop()
                    try { chunkFile.delete() } catch (_: Exception) {}
                }
                // Verify final size on the target; a mismatch is a failure,
                // never a fake success. Unreadable stat only logs a note.
                val stat = binAdb(ctx, listOf("shell",
                    "stat -c %s ${BinaryOutputParser.shellQuote(remote)}"), 60_000, quiet = true)
                val remoteSize = PushProgress.parseRemoteSize(stat.output)
                when {
                    remoteSize == total -> ctx.log("Verified on target: ${PushProgress.fmtBytes(total)}")
                    remoteSize != null -> throw IllegalStateException(
                        "Push incomplete: target has ${PushProgress.fmtBytes(remoteSize)} of " +
                            "${PushProgress.fmtBytes(total)}. Retry the push.")
                    else -> ctx.log("Pushed (could not verify size on target)")
                }
            }
            ctx.progress(total, total, PushProgress.label(total, total))
            return "Pushed ${file.name} to $remote"
        }
        val conn = connectAdb(ctx, 30)
        try {
            FileInputStream(file).use { input ->
                conn.syncPush(input, total, remote,
                    progress = { done, t -> ctx.progress(done, t, PushProgress.label(done, t)) },
                    cancelled = { ctx.cancelled() })
            }
            ctx.progress(total, total, PushProgress.label(total, total))
            return "Pushed ${file.name} to $remote"
        } finally { releaseAdb(conn) }
    }

    fun targetShell(ctx: JobContext, command: String): String {
        if (useBinaryAdb()) return binShell(ctx, command, 300_000).trim()
        val conn = connectAdb(ctx, 30)
        try { return conn.shell(command).trim() } finally { releaseAdb(conn) }
    }

    /** chmod via adb shell; verifies with stat/ls and reports truthfully. */
    fun targetChmod(ctx: JobContext, remote: String, octal: String, recursive: Boolean): String {
        require(octal.matches(Regex("[0-7]{3,4}"))) { "Invalid permission value: $octal" }
        val q = BinaryOutputParser.shellQuote(remote)
        val cmd = "chmod ${if (recursive) "-R " else ""}$octal $q; echo EXIT:\$?; " +
            "stat -c '%a %A %n' $q 2>/dev/null || ls -ld $q"
        val out = targetShell(ctx, cmd)
        ctx.log(out.takeLast(600))
        val exit = Regex("EXIT:(\\d+)").find(out)?.groupValues?.get(1)?.toIntOrNull()
        if (exit != null && exit != 0) {
            val hint = if (out.contains("Read-only", true))
                " The filesystem is read-only here — mount read-write in recovery first." else ""
            throw IllegalStateException("chmod failed (exit $exit): " +
                out.lineSequence().firstOrNull { it.isNotBlank() && !it.startsWith("EXIT:") }.orEmpty() + hint)
        }
        val statLine = out.lineSequence().lastOrNull { it.isNotBlank() && !it.startsWith("EXIT:") }?.trim()
        return "Permissions of $remote set to $octal${if (recursive) " (recursive)" else ""}" +
            (statLine?.let { " — now: $it" } ?: "")
    }


    // ---- Rescue Doctor probe ----
    fun rescueProbe(ctx: JobContext): Pair<String?, String> {
        if (useBinary()) {
            val kind = currentKind()
            if (kind == null && !wirelessConnected) return null to ""
            val detail = try {
                when (kind) {
                    DeviceKind.SIDELOAD -> "recovery sideload (only accepts a ROM zip)"
                    DeviceKind.ADB, null -> binShell(ctx,
                        "getprop ro.product.model; getprop ro.twrp.boot; ls /tmp/recovery.log 2>/dev/null", 20_000).trim()
                    DeviceKind.FASTBOOT -> {
                        val userspace = binGetvar(ctx, "is-userspace")
                        val product = binGetvar(ctx, "product")
                        val slot = binGetvar(ctx, "current-slot")
                        ctx.log("product=$product slot=$slot is-userspace=$userspace")
                        if (userspace == "yes") "fastbootd userspace" else "bootloader product=$product slot=$slot"
                    }
                    else -> kind?.label ?: "ADB device"
                }
            } catch (e: Exception) {
                ctx.log("Probe detail failed: ${e.message}")
                "unauthorized or not answering: ${e.message}"
            }
            return (kind?.label ?: "ADB device") to detail
        }
        val info = deviceInfo()
        if (info == null && !wirelessConnected) return null to ""
        if (wirelessConnected && info == null) {
            return try {
                val conn = connectAdb(ctx, 15)
                try {
                    val model = conn.shell("getprop ro.product.model", 15_000).trim()
                    "ADB device" to "wireless $model"
                } finally { releaseAdb(conn) }
            } catch (e: Exception) {
                "Unknown USB device" to "wireless connect failed: ${e.message}"
            }
        }
        val kind = info!!.kind
        val detail = try {
            when (kind) {
                DeviceKind.ADB -> {
                    val conn = connectAdb(ctx, 20)
                    try {
                        val out = conn.shell(
                            "getprop ro.product.model; getprop ro.twrp.boot; ls /tmp/recovery.log 2>/dev/null",
                            20_000,
                        )
                        ctx.log(out.trim())
                        if (out.contains("recovery.log")) "recovery" else out.trim()
                    } finally { releaseAdb(conn) }
                }
                DeviceKind.FASTBOOT -> {
                    val fb = connectFastboot(ctx, 20)
                    try {
                        val userspace = fb.getvar("is-userspace")
                        val product = fb.getvar("product")
                        val slot = fb.getvar("current-slot")
                        ctx.log("product=$product slot=$slot is-userspace=$userspace")
                        if (userspace == "yes") "fastbootd userspace" else "bootloader product=$product slot=$slot"
                    } finally { fb.close() }
                }
                else -> kind.label
            }
        } catch (e: Exception) {
            ctx.log("Probe detail failed: ${e.message}")
            "unauthorized or not answering: ${e.message}"
        }
        return kind.label to detail
    }

    // ---- Pre-flash safety data ----
    data class SafetyData(
        val partitionSizeBytes: Long?,
        val currentSlot: String?,
        val deviceKindLabel: String?,
        val batteryPercent: Int?,
    )

    fun safetyData(ctx: JobContext, partition: String?): SafetyData {
        if (useBinary()) {
            val kind = currentKind()
            var partSize: Long? = null; var slot: String? = null; var battery: Int? = null
            try {
                when (kind) {
                    DeviceKind.FASTBOOT -> {
                        slot = binGetvar(ctx, "current-slot")
                        if (partition != null) {
                            val raw = binGetvar(ctx, "partition-size:$partition")
                                ?: binGetvar(ctx, "partition-size:${partition}_a")
                            partSize = raw?.trim()?.removePrefix("0x")?.toLongOrNull(16)
                                ?: raw?.trim()?.toLongOrNull()
                        }
                    }
                    DeviceKind.ADB, null -> if (kind != null || wirelessConnected) {
                        slot = binShell(ctx, "getprop ro.boot.slot_suffix", 15_000).trim()
                            .removePrefix("_").ifBlank { null }
                        val batt = binShell(ctx, "dumpsys battery | grep -E 'level:'", 15_000)
                        battery = Regex("(\\d+)").find(batt)?.groupValues?.get(1)?.toIntOrNull()
                    }
                    else -> {}
                }
            } catch (e: Exception) { ctx.log("Safety data partial: ${e.message}") }
            return SafetyData(partSize, slot,
                kind?.label ?: if (wirelessConnected) "ADB device (wireless)" else null, battery)
        }
        val info = deviceInfo()
        var partSize: Long? = null
        var slot: String? = null
        var battery: Int? = null
        try {
            when (info?.kind) {
                DeviceKind.FASTBOOT -> {
                    val fb = connectFastboot(ctx, 20)
                    try {
                        slot = fb.getvar("current-slot")
                        if (partition != null) {
                            val raw = fb.getvar("partition-size:$partition")
                                ?: fb.getvar("partition-size:${partition}_a")
                            partSize = raw?.trim()?.removePrefix("0x")?.toLongOrNull(16)
                                ?: raw?.trim()?.toLongOrNull()
                        }
                    } finally { fb.close() }
                }
                DeviceKind.ADB -> {
                    val conn = connectAdb(ctx, 20)
                    try {
                        slot = conn.shell("getprop ro.boot.slot_suffix", 15_000).trim()
                            .removePrefix("_").ifBlank { null }
                        val batt = conn.shell("dumpsys battery | grep -E 'level:'", 15_000)
                        battery = Regex("(\\d+)").find(batt)?.groupValues?.get(1)?.toIntOrNull()
                    } finally { releaseAdb(conn) }
                }
                else -> {
                    if (wirelessConnected) {
                        val conn = connectAdb(ctx, 15)
                        try {
                            slot = conn.shell("getprop ro.boot.slot_suffix", 15_000).trim()
                                .removePrefix("_").ifBlank { null }
                            val batt = conn.shell("dumpsys battery | grep -E 'level:'", 15_000)
                            battery = Regex("(\\d+)").find(batt)?.groupValues?.get(1)?.toIntOrNull()
                        } finally { releaseAdb(conn) }
                    }
                }
            }
        } catch (e: Exception) {
            ctx.log("Safety data partial: ${e.message}")
        }
        return SafetyData(partSize, slot, info?.kind?.label ?: if (wirelessConnected) "ADB device (wireless)" else null, battery)
    }

    // ---- Auto backup / restore ----
    fun backupDir(): File =
        File(android.os.Environment.getExternalStorageDirectory(), "Download/SuperFlasher/backups")
            .apply { mkdirs() }

    /**
     * Back up boot/dtbo/vbmeta where possible: fastboot fetch first, then
     * ADB root dd. Returns human summary; never fakes a backup.
     */
    fun autoBackup(ctx: JobContext, partitions: List<String> = listOf("boot", "dtbo", "vbmeta")): String {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
            .format(java.util.Date())
        val dir = File(backupDir(), stamp).apply { mkdirs() }
        val saved = mutableListOf<String>()
        val failed = mutableListOf<String>()
        val kind = if (useBinary()) currentKind() else null
        if (useBinary()) {
            if (kind == DeviceKind.FASTBOOT) {
                val slot = binGetvar(ctx, "current-slot")?.trim()
                for (part in partitions) {
                    val candidates = if (!slot.isNullOrBlank()) listOf("${part}_$slot", part) else listOf(part)
                    var done = false
                    for (cand in candidates) {
                        val dest = File(dir, "$cand.img")
                        val r = binFastboot(ctx, listOf("fetch", cand, dest.absolutePath), 600_000)
                        ctx.log(r.output.trim().takeLast(400))
                        if (r.exitCode == 0 && dest.isFile && dest.length() > 0) {
                            ctx.log("Backed up $cand (${dest.length()} bytes) -> ${dest.absolutePath}")
                            saved += cand; done = true; break
                        } else dest.delete()
                    }
                    if (!done) failed += part
                }
            }
            if (saved.isEmpty() && (kind == DeviceKind.ADB || wirelessConnected)) {
                val rootCheck = binShell(ctx, "su -c id 2>/dev/null || id", 20_000)
                if (!rootCheck.contains("uid=0")) {
                    ctx.log("ADB root not available on target; dd backup skipped.")
                    failed += partitions
                } else {
                    val slot = binShell(ctx, "getprop ro.boot.slot_suffix", 15_000).trim()
                    for (part in partitions) {
                        val cand = part + slot
                        val remote = "/data/local/tmp/superflasher-$cand.img"
                        val out = binShell(ctx,
                            "su -c 'dd if=/dev/block/by-name/$cand of=$remote bs=1M && echo DD_OK'", 180_000)
                        if ("DD_OK" in out) {
                            val dest = File(dir, "$cand.img")
                            val r = binAdb(ctx, listOf("pull", remote, dest.absolutePath), 600_000)
                            binShell(ctx, "rm -f $remote", 15_000)
                            if (r.exitCode == 0 && dest.isFile && dest.length() > 0) {
                                ctx.log("Backed up $cand (${dest.length()} bytes)"); saved += cand
                            } else { dest.delete(); failed += part }
                        } else { ctx.log("dd $cand failed: ${out.trim()}"); failed += part }
                    }
                }
            }
            if (saved.isEmpty()) {
                dir.delete()
                return "Auto-backup NOT possible on this device/mode " +
                    "(fastboot fetch unsupported and no ADB root). Nothing was backed up. " +
                    "Failed: ${failed.distinct().joinToString()}"
            }
            return "Backed up ${saved.joinToString()} to ${dir.absolutePath}" +
                if (failed.isNotEmpty()) " (could not back up: ${failed.distinct().joinToString()})" else ""
        }
        val info = deviceInfo()
        if (info?.kind == DeviceKind.FASTBOOT) {
            val fb = connectFastboot(ctx, 30)
            try {
                val slot = fb.getvar("current-slot")?.trim()
                for (part in partitions) {
                    val candidates = if (!slot.isNullOrBlank()) {
                        listOf("${part}_$slot", part)
                    } else listOf(part)
                    var done = false
                    for (cand in candidates) {
                        try {
                            val dest = File(dir, "$cand.img")
                            java.io.FileOutputStream(dest).use { out ->
                                fb.fetch(cand, out,
                                    progress = { d, t -> ctx.progress(d, t, "Backing up $cand") },
                                    cancelled = { ctx.cancelled() })
                            }
                            if (dest.length() > 0) {
                                ctx.log("Backed up $cand (${dest.length()} bytes) -> ${dest.absolutePath}")
                                saved += cand
                                done = true
                                break
                            } else dest.delete()
                        } catch (e: Exception) {
                            ctx.log("fetch $cand failed: ${e.message}")
                        }
                    }
                    if (!done) failed += part
                }
            } finally { fb.close() }
        }
        if (saved.isEmpty() && (info?.kind == DeviceKind.ADB || wirelessConnected)) {
            try {
                val conn = connectAdb(ctx, 30)
                try {
                    val rootCheck = conn.shell("su -c id 2>/dev/null || id", 20_000)
                    if (!rootCheck.contains("uid=0")) {
                        ctx.log("ADB root not available on target ($rootCheck); dd backup skipped.")
                        failed += partitions
                    } else {
                        val slot = conn.shell("getprop ro.boot.slot_suffix", 15_000).trim()
                        for (part in partitions) {
                            val cand = part + slot
                            val remote = "/data/local/tmp/superflasher-$cand.img"
                            val out = conn.shell(
                                "su -c 'dd if=/dev/block/by-name/$cand of=$remote bs=1M && echo DD_OK'",
                                180_000,
                            )
                            if ("DD_OK" in out) {
                                val dest = File(dir, "$cand.img")
                                java.io.FileOutputStream(dest).use { o ->
                                    conn.syncPull(remote, o,
                                        progress = { d -> ctx.progress(d, 0, "Pulling $cand backup") },
                                        cancelled = { ctx.cancelled() })
                                }
                                conn.shell("rm -f $remote", 15_000)
                                if (dest.length() > 0) {
                                    ctx.log("Backed up $cand (${dest.length()} bytes)")
                                    saved += cand
                                } else {
                                    dest.delete()
                                    failed += part
                                }
                            } else {
                                ctx.log("dd $cand failed: ${out.trim()}")
                                failed += part
                            }
                        }
                    }
                } finally { releaseAdb(conn) }
            } catch (e: Exception) {
                ctx.log("ADB backup failed: ${e.message}")
                if (failed.isEmpty()) failed += partitions
            }
        }
        if (saved.isEmpty()) {
            dir.delete()
            return "Auto-backup NOT possible on this device/mode " +
                "(fastboot fetch unsupported and no ADB root). Nothing was backed up. " +
                "Failed: ${failed.distinct().joinToString()}"
        }
        return "Backed up ${saved.joinToString()} to ${dir.absolutePath}" +
            if (failed.isNotEmpty()) " (could not back up: ${failed.distinct().joinToString()})" else ""
    }

    fun restoreBackup(ctx: JobContext, image: File, partition: String): String {
        ctx.log("Restoring ${image.name} to $partition…")
        return flashImage(ctx, partition, image)
    }

    // ---- Wireless ADB (TLS pairing + connect + panel, vc43) ----
    // Android 11+ Wireless debugging is TLS: plain ADB gets an STLS
    // reply (vc41 failure). Pairing (SPAKE2) and TLS connect run in
    // the bundled official adb binary as app uid, in every mode.
    // Keys/certs persist in adbhome-wireless, so pairing is one-time.
    //
    // vc42 lessons (user hardware test):
    // - QR scan stuck on "loading", Cancel did nothing: cancelling the
    //   coroutine never interrupted the blocking adb process / sleeps,
    //   and mDNS discovery ran without a Wi-Fi multicast lock, so the
    //   pairing service could stay invisible forever. Now: multicast
    //   lock held while discovering, every wait is in 100 ms slices,
    //   the adb process itself is killed on cancel, hard timeout with
    //   an easy-English message. No infinite loading anywhere.
    // - Code pairing worked but auto-connect looped on mDNS and the
    //   user was left with no options. Now: paired IP is remembered
    //   and pre-filled, auto-connect also checks `adb devices` (adb
    //   often auto-connects after pairing), and a connected phone
    //   opens a full control panel in the Wireless screen.

    private val wirelessPrefs
        get() = context.getSharedPreferences("wireless_adb", Context.MODE_PRIVATE)

    /** Model name of the wireless phone, for Home card / chip / panel. */
    @Volatile var wirelessModel: String? = null
        private set

    /** Easy label, e.g. "Phone connected on Wi-Fi". */
    fun wirelessLabel(): String =
        if (!wirelessConnected) "Not connected on Wi-Fi"
        else listOfNotNull(
            "Phone connected on Wi-Fi",
            wirelessModel?.takeIf { it.isNotBlank() },
            wirelessHost,
        ).joinToString(" · ")

    /** Last successfully connected endpoint, for one-tap reconnect. */
    fun savedWirelessEndpoint(): Pair<String, Int>? {
        val host = wirelessPrefs.getString("host", null) ?: return null
        val port = wirelessPrefs.getInt("port", 0)
        return if (host.isNotBlank() && port in 1..65535) host to port else null
    }

    /** IP of the last paired phone (even if connect port still needed). */
    fun pairedWirelessHost(): String? =
        wirelessPrefs.getString("pairedHost", null)?.takeIf { it.isNotBlank() }

    private fun rememberWireless(host: String, port: Int) {
        try {
            wirelessPrefs.edit().putString("host", host).putInt("port", port)
                .putString("pairedHost", host).apply()
        } catch (_: Throwable) { }
    }

    private fun rememberPairedHost(host: String) {
        try { wirelessPrefs.edit().putString("pairedHost", host).apply() }
        catch (_: Throwable) { }
    }

    /**
     * Android filters multicast packets unless the app holds a
     * WifiManager.MulticastLock — without it `adb mdns services`
     * (child process, same uid) can see nothing and QR pairing waits
     * forever. Held only while discovering; always released.
     */
    private fun <T> withMulticastLock(block: () -> T): T {
        var lock: android.net.wifi.WifiManager.MulticastLock? = null
        try {
            val wifi = context.applicationContext
                .getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
            lock = wifi?.createMulticastLock("superflasher-mdns")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Throwable) { lock = null }
        try {
            return block()
        } finally {
            try { if (lock?.isHeld == true) lock.release() } catch (_: Throwable) { }
        }
    }

    /** Sleep that wakes up fast on cancel (never a stuck Cancel button). */
    private fun sleepCancellable(ms: Long, cancelled: () -> Boolean) {
        var left = ms
        while (left > 0) {
            if (cancelled()) throw JobCancelledException()
            val step = minOf(left, 100L)
            Thread.sleep(step)
            left -= step
        }
        if (cancelled()) throw JobCancelledException()
    }

    /**
     * vc48: 1-second status ticker so QR/connect never looks frozen
     * ("still loads") while a blocking discovery/adb call runs.
     * Returns a stop function; always call it.
     */
    private fun statusTicker(
        deadlineMs: Long, cancelled: () -> Boolean,
        onStatus: (String) -> Unit, label: (Long) -> String,
    ): () -> Unit {
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val t = Thread({
            while (!stop.get() && !cancelled()) {
                val left = ((deadlineMs - System.currentTimeMillis()) / 1000)
                    .coerceAtLeast(0)
                runCatching { onStatus(label(left)) }
                var slept = 0
                while (slept < 1000 && !stop.get()) { Thread.sleep(100); slept += 100 }
            }
        }, "wireless-status-ticker")
        t.isDaemon = true
        t.setUncaughtExceptionHandler { _, _ -> }
        t.start()
        return { stop.set(true) }
    }

    private fun wirelessAdb(
        ctx: JobContext?, args: List<String>, timeoutMs: Long = 60_000,
        stdin: String? = null,
        cancelled: () -> Boolean = { false },
        stdoutFile: File? = null,
    ): BinaryTransport.Result {
        if (!binary.available()) {
            throw IllegalStateException(
                "This build is missing its adb tool, so Wi-Fi connection cannot start.")
        }
        return binary.runWirelessAdb(
            ctx, args, timeoutMs, stdin = stdin,
            stdoutFile = stdoutFile, cancelled = cancelled,
        )
    }

    fun wirelessConnect(
        ctx: JobContext, host: String, port: Int,
        cancelled: () -> Boolean = { false },
        deadlineMs: Long = 0,
    ): String {
        // vc48: every sub-call bounded by the caller's deadline. Before,
        // one auto-connect attempt could block 30s connect + 6s search +
        // recursive connect, far past the 25s loop deadline = stuck loading.
        fun remaining(): Long =
            if (deadlineMs <= 0) Long.MAX_VALUE
            else deadlineMs - System.currentTimeMillis()
        fun bounded(maxMs: Long): Long =
            minOf(maxMs, remaining()).coerceAtLeast(1_000)
        val h = host.trim()
        require(com.shivrajtode.superflasher.core.WirelessPairing.validHost(h)) {
            "Type the phone's IP address. You will see it on the other phone in " +
                "Developer options > Wireless debugging."
        }
        require(com.shivrajtode.superflasher.core.WirelessPairing.validPort(port)) {
            "Type the connect port. It is on the Wireless debugging screen, " +
                "next to the IP address. It is not the pairing port."
        }
        ctx.log("Connecting to $h:$port on Wi-Fi…")
        var r = wirelessAdb(ctx, listOf("connect", "$h:$port"), bounded(15_000), cancelled = cancelled)
        if (!com.shivrajtode.superflasher.core.WirelessPairing.connectSucceeded(r.output)) {
            // Connect port changes every time Wireless debugging
            // restarts: find the phone's current connect service.
            val found = withMulticastLock {
                discoverViaNsd(
                    com.shivrajtode.superflasher.core.WirelessPairing.CONNECT_SERVICE_TYPE,
                    hostHint = h, timeoutMs = bounded(6_000), cancelled = cancelled)
            }
            if (found != null && (found.host != h || found.port != port) &&
                remaining() > 3_000) {
                ctx.log("Phone found on Wi-Fi at ${found.host}:${found.port}, connecting there…")
                return wirelessConnect(ctx, found.host, found.port, cancelled, deadlineMs)
            }
        }
        ctx.log(r.output.trim())
        if (!com.shivrajtode.superflasher.core.WirelessPairing.connectSucceeded(r.output)) {
            throw IllegalStateException(
                "Could not connect. " +
                    com.shivrajtode.superflasher.core.WirelessPairing.friendlyError(r.output) +
                    " If this phone was never paired with this app, pair first " +
                    "with the 6-digit code — no QR scan needed.")
        }
        // "connected to" can still mean offline/unauthorized: prove the
        // phone answers before showing the control panel.
        val devices = runCatching {
            wirelessAdb(ctx, listOf("devices"), bounded(6_000), cancelled = cancelled).output
        }.getOrDefault("")
        val live = com.shivrajtode.superflasher.core.WirelessPairing
            .connectedEndpoint(devices, h)
        if (live == null) {
            throw IllegalStateException(
                "The phone did not answer. Keep Wireless debugging ON on the " +
                    "other phone, keep both phones on the same Wi-Fi, then tap " +
                    "Connect again. If it still fails, pair again with the 6-digit code.")
        }
        setWireless(h, port)
        rememberWireless(h, port)
        val model = runCatching {
            binShell(ctx, "getprop ro.product.model", bounded(6_000)).trim()
                .lines().firstOrNull()?.trim().orEmpty()
        }.getOrDefault("")
        wirelessModel = model.ifBlank { null }
        return "Connected to ${model.ifBlank { h }} on Wi-Fi.\n" +
            "Now you can see its screen, send files, install apps and more " +
            "from the options below. Installing a ROM still needs a USB cable."
    }

    /**
     * Pair with the 6-digit code, then connect by itself.
     * Runs in the Wireless screen (not a job popup) so Cancel always
     * works and the IP can be pre-filled if the connect port is needed.
     */
    fun wirelessPairWithCode(
        ctx: JobContext, host: String, pairingPort: Int, code: String,
        cancelled: () -> Boolean = { false },
        onStatus: (String) -> Unit = {},
    ): String {
        val h = host.trim()
        val c = code.trim()
        require(com.shivrajtode.superflasher.core.WirelessPairing.validHost(h)) {
            "Type the IP address shown on the pairing screen of the other phone."
        }
        require(com.shivrajtode.superflasher.core.WirelessPairing.validPort(pairingPort)) {
            "Type the pairing port shown with the code. It is different from the connect port."
        }
        require(com.shivrajtode.superflasher.core.WirelessPairing.validPairingCode(c)) {
            "Type the 6-digit code shown on the other phone."
        }
        onStatus("Pairing… keep the pairing screen open on the other phone.")
        ctx.log("Pairing with $h:$pairingPort…")
        var r = wirelessAdb(
            ctx, listOf("pair", "$h:$pairingPort", c), 45_000,
            cancelled = cancelled,
        )
        if (!com.shivrajtode.superflasher.core.WirelessPairing.pairSucceeded(r.output)) {
            // Pairing port may have changed / been typed wrong: find the
            // real pairing service on Wi-Fi (NSD, same route as Search
            // for phones which works on user's tablet) and retry once.
            val found = discoverViaNsd(
                com.shivrajtode.superflasher.core.WirelessPairing.PAIRING_SERVICE_TYPE,
                hostHint = h, timeoutMs = 6_000, cancelled = cancelled)
            if (found != null && found.port != pairingPort) {
                ctx.log("Pairing port found on Wi-Fi: ${found.host}:${found.port}, retrying…")
                r = wirelessAdb(
                    ctx, listOf("pair", "${found.host}:${found.port}", c), 45_000,
                    cancelled = cancelled,
                )
            }
        }
        ctx.log(r.output.trim())
        if (!com.shivrajtode.superflasher.core.WirelessPairing.pairSucceeded(r.output)) {
            throw IllegalStateException(
                com.shivrajtode.superflasher.core.WirelessPairing.friendlyError(r.output))
        }
        val pairedHost =
            com.shivrajtode.superflasher.core.WirelessPairing.pairedHost(r.output) ?: h
        rememberPairedHost(pairedHost)
        onStatus("Paired! Now connecting by itself…")
        return connectAfterPairing(ctx, pairedHost, cancelled, onStatus)
    }

    /**
     * Pair via QR: this app shows the QR, the other phone scans it.
     * Waits for the pairing service on Wi-Fi (multicast lock held),
     * pairs, then connects by itself. Cancel kills the wait and the
     * adb process immediately; hard timeout, never infinite loading.
     */
    fun wirelessPairWithQr(
        ctx: JobContext,
        pairing: com.shivrajtode.superflasher.core.WirelessPairing.QrPairing,
        timeoutMs: Long = 90_000,
        cancelled: () -> Boolean = { false },
        onStatus: (String) -> Unit = {},
    ): String = withMulticastLock {
        // vc48 root causes of "after scanning QR it still loads":
        // 1) discovery ran adb-mdns (6s) THEN NSD (4s) per loop and the
        //    countdown only updated between loops -> frozen "Waiting…".
        // 2) after pairing, auto-connect never used NSD (the proven
        //    Search route), only adb mdns which often sees nothing, and
        //    each attempt could block far past its deadline.
        // Now: NSD first, 1s status ticker with clear steps, every call
        // deadline-bounded, pair retried once, connect via NSD.
        runCatching { wirelessAdb(ctx, listOf("kill-server"), 8_000, cancelled = cancelled) }
        runCatching { wirelessAdb(ctx, listOf("start-server"), 10_000, cancelled = cancelled) }
        val deadline = System.currentTimeMillis() + timeoutMs
        ctx.log("Waiting for QR scan…")
        var endpoint: com.shivrajtode.superflasher.core.WirelessPairing.MdnsService? = null
        val stopTicker = statusTicker(deadline, cancelled, onStatus) { left ->
            "Step 1 of 3: Waiting for the other phone to scan the QR code… " +
                "(${left}s left. You can tap Cancel any time.)"
        }
        try {
            while (System.currentTimeMillis() < deadline) {
                ctx.checkCancelled()
                if (cancelled()) throw JobCancelledException()
                // NSD first: same route as Search for phones (proven).
                endpoint = discoverViaNsd(
                    com.shivrajtode.superflasher.core.WirelessPairing.PAIRING_SERVICE_TYPE,
                    nameHint = pairing.serviceName, timeoutMs = 5_000,
                    cancelled = cancelled)
                if (endpoint != null) break
                val services = runCatching {
                    com.shivrajtode.superflasher.core.WirelessPairing.parseMdnsServices(
                        wirelessAdb(ctx, listOf("mdns", "services"), 3_000,
                            cancelled = cancelled).output)
                }.getOrElse { e ->
                    if (e is JobCancelledException) throw e
                    emptyList()
                }
                endpoint = com.shivrajtode.superflasher.core.WirelessPairing
                    .pairingEndpoint(services, pairing.serviceName)
                if (endpoint != null) break
                sleepCancellable(300, cancelled)
            }
        } finally { stopTicker() }
        val ep = endpoint ?: throw IllegalStateException(
            "The scan was not seen in time. On the other phone open " +
                "Developer options > Wireless debugging > Pair device with " +
                "QR code and scan the QR on this screen. Both phones must " +
                "be on the same Wi-Fi. Easier: use Search for phones or " +
                "the 6-digit code — no QR scan needed there.")
        // Remember the phone now, so even if pairing/connect fails the
        // screen can pre-fill its IP for the code/manual fallback.
        rememberPairedHost(ep.host)
        ctx.log("QR scanned by ${ep.host}; pairing…")
        var pairOutput = ""
        var paired = false
        for (attempt in 1..2) {
            onStatus("Step 2 of 3: Phone found (${ep.host}). Pairing…" +
                if (attempt > 1) " (try $attempt)" else "")
            val r = wirelessAdb(
                ctx, listOf("pair", "${ep.host}:${ep.port}", pairing.password),
                20_000, cancelled = cancelled,
            )
            pairOutput = r.output
            ctx.log(r.output.trim())
            if (com.shivrajtode.superflasher.core.WirelessPairing
                    .pairSucceeded(r.output)) { paired = true; break }
            if (cancelled()) throw JobCancelledException()
            if (attempt == 1) sleepCancellable(1_000, cancelled)
        }
        if (!paired) {
            throw IllegalStateException(
                com.shivrajtode.superflasher.core.WirelessPairing
                    .friendlyError(pairOutput) +
                    " The phone IP ${ep.host} is filled in below — " +
                    "try the 6-digit code, it is easier.")
        }
        val pairedHost =
            com.shivrajtode.superflasher.core.WirelessPairing
                .pairedHost(pairOutput) ?: ep.host
        rememberPairedHost(pairedHost)
        connectAfterPairing(ctx, pairedHost, cancelled, onStatus)
    }

    /**
     * After pairing, connect by itself. vc48: NSD connect discovery
     * (proven Search route) + adb devices + adb mdns, all bounded by
     * one hard 30s deadline passed into wirelessConnect, with a 1s
     * status ticker. If it still cannot connect, pairing stays saved
     * and the caller pre-fills the IP for Search/manual fallback.
     */
    private fun connectAfterPairing(
        ctx: JobContext, host: String,
        cancelled: () -> Boolean = { false },
        onStatus: (String) -> Unit = {},
    ): String = withMulticastLock {
        val deadline = System.currentTimeMillis() + 30_000
        var attempt = 0
        val stopTicker = statusTicker(deadline, cancelled, onStatus) { left ->
            "Step 3 of 3: Paired ✓ Connecting to $host… (${left}s left)"
        }
        try {
            while (System.currentTimeMillis() < deadline - 2_000) {
                ctx.checkCancelled()
                if (cancelled()) throw JobCancelledException()
                attempt++
                // 1) adb may already have auto-connected after pairing.
                val devices = runCatching {
                    wirelessAdb(ctx, listOf("devices"), 4_000,
                        cancelled = cancelled).output
                }.getOrElse { e -> if (e is JobCancelledException) throw e else "" }
                com.shivrajtode.superflasher.core.WirelessPairing
                    .connectedEndpoint(devices, host)?.let { (h, p) ->
                        return@withMulticastLock wirelessConnect(
                            ctx, h, p, cancelled, deadline)
                    }
                // 2) NSD connect service (same route as Search).
                val nsdEp = discoverViaNsd(
                    com.shivrajtode.superflasher.core.WirelessPairing.CONNECT_SERVICE_TYPE,
                    hostHint = host, timeoutMs = 5_000, cancelled = cancelled)
                // 3) adb mdns fallback, same host only.
                val ep = nsdEp ?: runCatching {
                    com.shivrajtode.superflasher.core.WirelessPairing.parseMdnsServices(
                        wirelessAdb(ctx, listOf("mdns", "services"), 3_000,
                            cancelled = cancelled).output)
                }.getOrElse { e ->
                    if (e is JobCancelledException) throw e else emptyList()
                }.let {
                    com.shivrajtode.superflasher.core.WirelessPairing
                        .connectEndpoint(it, host)
                }
                if (ep != null) {
                    try {
                        return@withMulticastLock wirelessConnect(
                            ctx, ep.host, ep.port, cancelled, deadline)
                    } catch (e: JobCancelledException) {
                        throw e
                    } catch (e: Exception) {
                        ctx.log("Auto-connect try $attempt did not work yet: ${e.message}")
                    }
                }
                sleepCancellable(800, cancelled)
            }
        } finally { stopTicker() }
        "Paired successfully ✓ Pairing is saved in this app.\n" +
            "Connecting by itself did not finish. No need to pair again: " +
            "tap Search for phones and tap your phone, or type the " +
            "connect port from the other phone's Wireless debugging " +
            "screen below (IP $host is already filled) and tap Connect."
    }

    /**
     * Discover an adb mDNS service via Android NSD — the same route
     * as "Search for phones", which is hardware-proven on user's
     * tablet while adb-server mDNS saw nothing (vc43 QR failure).
     * Blocking; cancellable; null on timeout/failure, never throws
     * except JobCancelledException.
     */
    private fun discoverViaNsd(
        serviceType: String,
        nameHint: String? = null,
        hostHint: String? = null,
        timeoutMs: Long = 6_000,
        cancelled: () -> Boolean = { false },
    ): com.shivrajtode.superflasher.core.WirelessPairing.MdnsService? {
        val nsd = context.getSystemService(Context.NSD_SERVICE)
            as? android.net.nsd.NsdManager ?: return null
        val latch = java.util.concurrent.CountDownLatch(1)
        val result = java.util.concurrent.atomic.AtomicReference<
            com.shivrajtode.superflasher.core.WirelessPairing.MdnsService?>(null)
        val listener = object : android.net.nsd.NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, errorCode: Int) { latch.countDown() }
            override fun onStopDiscoveryFailed(type: String, errorCode: Int) {}
            override fun onServiceLost(info: android.net.nsd.NsdServiceInfo) {}
            override fun onServiceFound(info: android.net.nsd.NsdServiceInfo) {
                if (nameHint != null && info.serviceName != nameHint &&
                    !info.serviceName.startsWith("$nameHint ")) return
                resolve(info, 0)
            }
            // Android NSD allows one resolve at a time and fails with
            // ALREADY_ACTIVE under contention; retry a few times instead
            // of silently giving up (a QR-stuck cause).
            fun resolve(info: android.net.nsd.NsdServiceInfo, tries: Int) {
                @Suppress("DEPRECATION")
                nsd.resolveService(info, object : android.net.nsd.NsdManager.ResolveListener {
                    override fun onResolveFailed(i: android.net.nsd.NsdServiceInfo, e: Int) {
                        if (tries < 3 && result.get() == null) {
                            Thread {
                                try { Thread.sleep(400) } catch (_: Throwable) {}
                                resolve(i, tries + 1)
                            }.apply { isDaemon = true; start() }
                        }
                    }
                    override fun onServiceResolved(resolved: android.net.nsd.NsdServiceInfo) {
                        val addr = resolved.host?.hostAddress ?: return
                        if (hostHint != null && addr != hostHint) return
                        if (resolved.port !in 1..65535) return
                        result.compareAndSet(null,
                            com.shivrajtode.superflasher.core.WirelessPairing.MdnsService(
                                resolved.serviceName, serviceType, addr, resolved.port))
                        latch.countDown()
                    }
                })
            }
        }
        try {
            nsd.discoverServices(serviceType,
                android.net.nsd.NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Throwable) { return null }
        try {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                if (cancelled()) throw JobCancelledException()
                if (latch.await(100, java.util.concurrent.TimeUnit.MILLISECONDS)) break
            }
        } finally {
            try { nsd.stopServiceDiscovery(listener) } catch (_: Throwable) { }
        }
        return result.get()
    }

    /** Find pairing service for a host (no-QR: ask only 6-digit code). */
    fun discoverPairingEndpoint(host: String): Pair<String,Int>? = withMulticastLock {
        discoverViaNsd(com.shivrajtode.superflasher.core.WirelessPairing.PAIRING_SERVICE_TYPE,
            hostHint = host, timeoutMs = 6_000)?.let { it.host to it.port }
    }
    /** Real screen size of wireless phone. */
    fun wirelessScreenSize(): Pair<Int,Int>? {
        if (!wirelessConnected) return null
        val out = runCatching { wirelessAdb(null, listOf("-s","$wirelessHost:$wirelessPort","shell","wm","size"),15_000).output }.getOrDefault("")
        return com.shivrajtode.superflasher.core.WirelessPairing.parseWmSize(out)
    }
    /** Start H.264 screen stream process; caller destroys it. */
    fun startWirelessScreenStream(width:Int,height:Int): Process {
        requireWireless()
        val (w,h)=com.shivrajtode.superflasher.core.WirelessPairing.streamSize(width,height)
        return binary.startWirelessStream(listOf("-s","$wirelessHost:$wirelessPort",
            "exec-out","screenrecord","--output-format=h264","--size=${w}x${h}",
            "--bit-rate","4000000","--time-limit","170","-"))
    }
    /**
     * Start other-phone SOUND: push tiny audio server (REMOTE_SUBMIX
     * capture, same route scrcpy uses; Android 11+, 12+ out of the
     * box) and stream raw PCM 48kHz stereo to caller. Caller destroys
     * the process. Throws with easy message if push/start fails.
     */
    fun startWirelessAudioStream(): Process {
        requireWireless()
        val jar = File(context.cacheDir, "sf-audio.jar")
        context.assets.open("sf-audio.jar").use { input ->
            jar.outputStream().use { input.copyTo(it) }
        }
        val push = wirelessAdb(null, listOf("-s", "$wirelessHost:$wirelessPort",
            "push", jar.absolutePath, "/data/local/tmp/sf-audio.jar"), 30_000)
        if (push.exitCode != 0) throw IllegalStateException(
            "Could not send the sound helper to the other phone.")
        return binary.startWirelessStream(listOf("-s", "$wirelessHost:$wirelessPort",
            "exec-out", "CLASSPATH=/data/local/tmp/sf-audio.jar",
            "app_process", "/",
            "com.shivrajtode.superflasher.server.AudioMain"))
    }
    /** vc50: which sound route the helper actually got: dup/submix/fail. */
    fun wirelessAudioMode(): String? {
        if (!wirelessConnected) return null
        val out = runCatching { wirelessAdb(null, listOf("-s",
            "$wirelessHost:$wirelessPort", "shell",
            "cat /data/local/tmp/sf-audio-mode.txt"), 10_000).output }
            .getOrDefault("").trim().lines().lastOrNull()?.trim()
        return out?.takeIf { it in setOf("dup", "submix", "fail") }
    }
    fun wirelessTargetSdk(): Int? {
        if (!wirelessConnected) return null
        val out = runCatching { wirelessAdb(null, listOf("-s",
            "$wirelessHost:$wirelessPort", "shell",
            "getprop ro.build.version.sdk"), 10_000).output }.getOrDefault("")
        return out.trim().lines().lastOrNull()?.trim()?.toIntOrNull()
    }
    fun wirelessDisconnect(): String {
        invalidateAdb()
        val host = wirelessHost
        val port = wirelessPort
        setWireless(null)
        wirelessModel = null
        if (host != null) {
            runCatching {
                binary.runWirelessAdb(null, listOf("disconnect", "$host:$port"), 15_000)
            }
        }
        return "Disconnected from Wi-Fi. Pairing stays saved, so next time " +
            "just tap Connect — no code needed again."
    }

    // ---- Wireless control panel (phone connected on Wi-Fi) ----
    // Every button here runs a real adb command on the connected
    // phone; nothing is a dummy. Screen view = repeated screencap
    // pictures (about 1-3 per second on Wi-Fi). Full video streaming
    // (scrcpy-style) needs a pushed server program and a video
    // decoder pipeline; screencap is the honest, crash-safe option
    // that works on low-end phones, and taps/swipes/keys are real.

    private fun requireWireless() {
        if (!wirelessConnected) throw IllegalStateException(
            "Phone is not connected on Wi-Fi. Pair and connect first, above.")
    }

    /** Press a button on the other phone: volume, power, home… */
    fun wirelessKey(name: String) {
        requireWireless()
        val code = com.shivrajtode.superflasher.core.WirelessPairing.keyCode(name)
            ?: throw IllegalArgumentException("Unknown button: $name")
        val r = wirelessAdb(
            null,
            listOf("-s", "$wirelessHost:$wirelessPort", "shell", "input", "keyevent", code.toString()),
            15_000,
        )
        if (r.exitCode != 0) throw IllegalStateException(
            "The phone did not accept the button press. Is it still on the same Wi-Fi?")
    }

    /** Is the other phone on its lock screen? null = could not tell. */
    fun wirelessIsLocked(): Boolean? {
        if (!wirelessConnected) return null
        val out = runCatching {
            wirelessAdb(null, listOf("-s", "$wirelessHost:$wirelessPort",
                "shell", "dumpsys", "window", "policy"), 10_000).output
        }.getOrDefault("")
        com.shivrajtode.superflasher.core.WirelessPairing.parseLocked(out)
            ?.let { return it }
        val trust = runCatching {
            wirelessAdb(null, listOf("-s", "$wirelessHost:$wirelessPort",
                "shell", "dumpsys", "trust"), 10_000).output
        }.getOrDefault("")
        return com.shivrajtode.superflasher.core.WirelessPairing.parseLocked(trust)
    }

    /**
     * Wake the other phone and swipe up so the pattern/PIN screen
     * shows ON THAT PHONE. Android blocks capturing the secure
     * lockscreen (FLAG_SECURE) in screenrecord/screencap/scrcpy, so
     * the pattern itself can never appear here — user enters it on
     * the other phone and the live screen resumes after unlock.
     */
    fun wirelessWakeToLock(screenW: Int, screenH: Int) {
        requireWireless()
        runCatching {
            wirelessAdb(null, listOf("-s", "$wirelessHost:$wirelessPort",
                "shell", "input", "keyevent", "224"), 10_000) // WAKEUP
        }
        if (screenW > 0 && screenH > 0) {
            runCatching {
                wirelessSwipe(screenW / 2, (screenH * 0.85).toInt(),
                    screenW / 2, (screenH * 0.35).toInt(), 350)
            }
        }
    }

    /** Tap on the other phone's screen (real screen pixels). */
    fun wirelessTap(x: Int, y: Int) {
        requireWireless()
        val r = wirelessAdb(
            null,
            listOf("-s", "$wirelessHost:$wirelessPort", "shell", "input", "tap",
                x.coerceAtLeast(0).toString(), y.coerceAtLeast(0).toString()),
            15_000,
        )
        if (r.exitCode != 0) throw IllegalStateException("Tap did not reach the phone.")
    }

    /** Swipe on the other phone's screen (real screen pixels). */
    fun wirelessSwipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int = 300) {
        requireWireless()
        val r = wirelessAdb(
            null,
            listOf("-s", "$wirelessHost:$wirelessPort", "shell", "input", "swipe",
                x1.coerceAtLeast(0).toString(), y1.coerceAtLeast(0).toString(),
                x2.coerceAtLeast(0).toString(), y2.coerceAtLeast(0).toString(),
                durationMs.coerceIn(50, 2_000).toString()),
            15_000,
        )
        if (r.exitCode != 0) throw IllegalStateException("Swipe did not reach the phone.")
    }

    /**
     * One picture of the other phone's screen (PNG file in cache).
     * Caller decodes + downscales; sequential calls only, so a slow
     * phone just means a slower picture rate, never a pile-up.
     */
    fun wirelessScreenFrame(cancelled: () -> Boolean = { false }): File {
        requireWireless()
        val dest = File(context.cacheDir, "wireless-frame.png")
        val tmp = File(context.cacheDir, "wireless-frame.tmp.png")
        try { tmp.delete() } catch (_: Throwable) { }
        val r = wirelessAdb(
            null,
            listOf("-s", "$wirelessHost:$wirelessPort", "exec-out", "screencap", "-p"),
            20_000, cancelled = cancelled, stdoutFile = tmp,
        )
        val ok = r.exitCode == 0 && tmp.isFile && tmp.length() > 1_000 &&
            runCatching {
                tmp.inputStream().use { input ->
                    val magic = ByteArray(4)
                    input.read(magic) == 4 &&
                        magic[0] == 0x89.toByte() && magic[1] == 'P'.code.toByte()
                }
            }.getOrDefault(false)
        if (!ok) {
            try { tmp.delete() } catch (_: Throwable) { }
            throw IllegalStateException(
                "Could not get the phone's screen picture. " +
                    "Unlock the other phone and keep it on the same Wi-Fi.")
        }
        try { dest.delete() } catch (_: Throwable) { }
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            try { tmp.delete() } catch (_: Throwable) { }
        }
        return dest
    }

    // ---- Target app manager ----
    data class TargetApp(val packageName: String, val system: Boolean, val enabled: Boolean)

    fun listTargetApps(ctx: JobContext): List<TargetApp> {
        if (useBinaryAdb()) {
            fun pkgs(cmd: String) = binShell(ctx, cmd, 60_000).lines()
                .map { it.removePrefix("package:").trim() }.filter { it.isNotBlank() }.toSet()
            val user = pkgs("pm list packages -3")
            val system = pkgs("pm list packages -s")
            val disabled = pkgs("pm list packages -d")
            return (user.map { TargetApp(it, false, it !in disabled) } +
                system.map { TargetApp(it, true, it !in disabled) }).sortedBy { it.packageName }
        }
        val conn = connectAdb(ctx, 30)
        try {
            val user = conn.shell("pm list packages -3", 60_000).lines()
                .map { it.removePrefix("package:").trim() }.filter { it.isNotBlank() }.toSet()
            val system = conn.shell("pm list packages -s", 60_000).lines()
                .map { it.removePrefix("package:").trim() }.filter { it.isNotBlank() }.toSet()
            val disabled = conn.shell("pm list packages -d", 60_000).lines()
                .map { it.removePrefix("package:").trim() }.filter { it.isNotBlank() }.toSet()
            return (user.map { TargetApp(it, false, it !in disabled) } +
                system.map { TargetApp(it, true, it !in disabled) })
                .sortedBy { it.packageName }
        } finally { releaseAdb(conn) }
    }

    fun targetAppAction(ctx: JobContext, action: String, pkg: String): String {
        if (useBinaryAdb()) {
            val cmd = when (action) {
                "disable" -> "pm disable-user --user 0 $pkg; echo EXIT:\$?"
                "enable" -> "pm enable $pkg; echo EXIT:\$?"
                "uninstall" -> "pm uninstall --user 0 $pkg; echo EXIT:\$?"
                "clear" -> "pm clear $pkg; echo EXIT:\$?"
                "clearcache" -> "pm clear --cache-only $pkg 2>/dev/null || cmd package clear --cache-only $pkg; echo EXIT:\$?"
                else -> throw IllegalArgumentException("Unknown action $action")
            }
            val out = binShell(ctx, cmd, 120_000).trim()
            ctx.log(out)
            return "$action $pkg: ${out.lines().firstOrNull() ?: "done"}"
        }
        val conn = connectAdb(ctx, 30)
        try {
            val cmd = when (action) {
                "disable" -> "pm disable-user --user 0 $pkg; echo EXIT:\$?"
                "enable" -> "pm enable $pkg; echo EXIT:\$?"
                "uninstall" -> "pm uninstall --user 0 $pkg; echo EXIT:\$?"
                "clear" -> "pm clear $pkg; echo EXIT:\$?"
                "clearcache" -> "pm clear --cache-only $pkg 2>/dev/null || cmd package clear --cache-only $pkg; echo EXIT:\$?"
                else -> throw IllegalArgumentException("Unknown action $action")
            }
            val out = conn.shell(cmd, 120_000).trim()
            ctx.log(out)
            return "$action $pkg: ${out.lines().firstOrNull() ?: "done"}"
        } finally { releaseAdb(conn) }
    }

    fun extractTargetApk(ctx: JobContext, pkg: String): String {
        if (useBinaryAdb()) {
            val pathOut = binShell(ctx, "pm path $pkg", 30_000).trim()
            val remote = pathOut.lines().firstOrNull { it.startsWith("package:") }
                ?.removePrefix("package:")?.trim()
                ?: throw IllegalStateException("APK path not found for $pkg: $pathOut")
            val destDir = File(android.os.Environment.getExternalStorageDirectory(),
                "Download/SuperFlasher/apks").apply { mkdirs() }
            val dest = File(destDir, "$pkg.apk")
            val r = binAdb(ctx, listOf("pull", remote, dest.absolutePath), 600_000)
            if (r.exitCode != 0 || !dest.isFile) throw IllegalStateException("Extract failed: ${r.output.trim()}")
            return "Extracted $pkg (${dest.length()} bytes) to ${dest.absolutePath}" +
                if (pathOut.lines().size > 1) " (split APKs exist; only base extracted)" else ""
        }
        val conn = connectAdb(ctx, 30)
        try {
            val pathOut = conn.shell("pm path $pkg", 30_000).trim()
            val remote = pathOut.lines().firstOrNull { it.startsWith("package:") }
                ?.removePrefix("package:")?.trim()
                ?: throw IllegalStateException("APK path not found for $pkg: $pathOut")
            val destDir = File(
                android.os.Environment.getExternalStorageDirectory(),
                "Download/SuperFlasher/apks",
            ).apply { mkdirs() }
            val dest = File(destDir, "$pkg.apk")
            java.io.FileOutputStream(dest).use { out ->
                conn.syncPull(remote, out,
                    progress = { d -> ctx.progress(d, 0, "Extracting APK") },
                    cancelled = { ctx.cancelled() })
            }
            return "Extracted $pkg (${dest.length()} bytes) to ${dest.absolutePath}" +
                if (pathOut.lines().size > 1) " (split APKs exist; only base extracted)" else ""
        } finally { releaseAdb(conn) }
    }

    // ---- Screenshot / logcat / partitions ----
    fun targetScreenshot(ctx: JobContext): File {
        if (useBinaryAdb()) {
            val destDir = File(android.os.Environment.getExternalStorageDirectory(),
                "Download/SuperFlasher/screenshots").apply { mkdirs() }
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                .format(java.util.Date())
            val dest = File(destDir, "screenshot-$stamp.png")
            val args = (if (wirelessConnected) listOf("-s", "$wirelessHost:$wirelessPort") else emptyList()) +
                listOf("exec-out", "screencap", "-p")
            val r = binRun(ctx, "adb", args, 120_000, stdoutFile = dest)
            if (r.exitCode != 0 || !dest.isFile || dest.length() == 0L) {
                throw IllegalStateException("Screenshot failed (exit=${r.exitCode})")
            }
            return dest
        }
        val conn = connectAdb(ctx, 30)
        try {
            val remote = "/data/local/tmp/superflasher-shot.png"
            val out = conn.shell("screencap -p $remote; echo EXIT:\$?", 60_000)
            if ("EXIT:0" !in out) throw IllegalStateException("screencap failed: ${out.trim()}")
            val destDir = File(
                android.os.Environment.getExternalStorageDirectory(),
                "Download/SuperFlasher/screenshots",
            ).apply { mkdirs() }
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                .format(java.util.Date())
            val dest = File(destDir, "screenshot-$stamp.png")
            java.io.FileOutputStream(dest).use { o ->
                conn.syncPull(remote, o,
                    progress = { d -> ctx.progress(d, 0, "Pulling screenshot") },
                    cancelled = { ctx.cancelled() })
            }
            conn.shell("rm -f $remote", 15_000)
            return dest
        } finally { releaseAdb(conn) }
    }

    /** Stream logcat lines until cancelled. Runs on caller thread. */
    suspend fun streamLogcat(ctx: JobContext, onLine: (String) -> Unit) = runInterruptible {
        if (useBinaryAdb()) {
            val args = (if (wirelessConnected) listOf("-s", "$wirelessHost:$wirelessPort") else emptyList()) +
                listOf("logcat", "-v", "time")
            try {
                binRun(ctx, "adb", args, 3_600_000, onLine = onLine)
            } catch (e: JobCancelledException) {
                // Stop pressed: process already killed by cancel hook.
            }
            return@runInterruptible
        }
        val conn = connectAdb(ctx, 30)
        try {
            val stream = conn.openStream("shell:logcat -v time")
            try {
                val buf = StringBuilder()
                while (!ctx.cancelled()) {
                    val chunk = stream.readChunk(2_000) ?: break
                    buf.append(String(chunk, Charsets.UTF_8))
                    var idx = buf.indexOf("\n")
                    while (idx >= 0) {
                        onLine(buf.substring(0, idx))
                        buf.delete(0, idx + 1)
                        idx = buf.indexOf("\n")
                    }
                }
            } finally { stream.close() }
        } finally { releaseAdb(conn) }
    }

    fun partitionReport(ctx: JobContext): String {
        if (useBinaryAdb()) {
            val sb = StringBuilder()
            val kind = currentKind()
            sb.appendLine("Device: ${kind?.label ?: if (wirelessConnected) "ADB (wireless)" else "none"}")
            when {
                kind == DeviceKind.FASTBOOT -> {
                    val r = binFastboot(ctx, listOf("getvar", "all"), 60_000)
                    sb.appendLine("== fastboot getvar ==")
                    sb.appendLine(r.output.lineSequence().map { it.removePrefix("(bootloader)").trim() }
                        .filter { it.startsWith("partition-size:") || it.startsWith("partition-type:") ||
                            it.substringBefore(":") in setOf("current-slot", "slot-count", "is-userspace", "product") }
                        .joinToString("\n"))
                }
                kind == DeviceKind.SIDELOAD ->
                    sb.appendLine("Recovery sideload mode: partitions are not readable here. Sideload a zip or reboot normally.")
                kind == DeviceKind.ADB || wirelessConnected -> {
                    sb.appendLine("== slot ==")
                    sb.appendLine(binShell(ctx, "getprop ro.boot.slot_suffix; getprop ro.boot.dynamic_partitions", 20_000).trim())
                    sb.appendLine("== /dev/block/by-name ==")
                    sb.appendLine(binShell(ctx, "ls -l /dev/block/by-name 2>/dev/null | head -n 120", 30_000).trim())
                    sb.appendLine("== /proc/partitions ==")
                    sb.appendLine(binShell(ctx, "cat /proc/partitions 2>/dev/null | head -n 120", 30_000).trim())
                    sb.appendLine("== dynamic / super ==")
                    sb.appendLine(binShell(ctx, "ls -l /dev/block/mapper 2>/dev/null | head -n 60; getprop ro.boot.super_partition", 30_000).trim())
                }
                else -> sb.appendLine("No device. Connect target in ADB or fastboot mode, then refresh.")
            }
            return sb.toString().trim()
        }
        val sb = StringBuilder()
        val info = deviceInfo()
        sb.appendLine("Device: ${info?.kind?.label ?: if (wirelessConnected) "ADB (wireless)" else "none"}")
        if (info?.kind == DeviceKind.FASTBOOT) {
            val fb = connectFastboot(ctx, 30)
            try {
                val vars = fb.getvarAll()
                sb.appendLine("== fastboot getvar ==")
                vars.entries.filter { (k, _) ->
                    k.startsWith("partition-size:") || k.startsWith("partition-type:") ||
                        k in setOf("current-slot", "slot-count", "is-userspace", "product",
                            "super-partition-name", "has-slot:boot", "has-slot:system")
                }.sortedBy { it.key }.forEach { (k, v) -> sb.appendLine("$k = $v") }
                if (vars.none { it.key.startsWith("partition-size:") }) {
                    sb.appendLine("(bootloader did not report partition sizes)")
                }
            } finally { fb.close() }
        }
        if (info?.kind == DeviceKind.ADB || wirelessConnected) {
            val conn = connectAdb(ctx, 30)
            try {
                sb.appendLine("== slot ==")
                sb.appendLine(conn.shell("getprop ro.boot.slot_suffix; getprop ro.boot.dynamic_partitions", 20_000).trim())
                sb.appendLine("== /dev/block/by-name ==")
                sb.appendLine(conn.shell("ls -l /dev/block/by-name 2>/dev/null | head -n 120", 30_000).trim())
                sb.appendLine("== /proc/partitions ==")
                sb.appendLine(conn.shell("cat /proc/partitions 2>/dev/null | head -n 120", 30_000).trim())
                sb.appendLine("== dynamic / super ==")
                sb.appendLine(
                    conn.shell(
                        "ls -l /dev/block/mapper 2>/dev/null | head -n 60; getprop ro.boot.super_partition",
                        30_000,
                    ).trim(),
                )
            } finally { releaseAdb(conn) }
        }
        if (info == null && !wirelessConnected) {
            sb.appendLine("No device. Connect target in ADB or fastboot mode, then refresh.")
        }
        return sb.toString().trim()
    }

    fun doctor(ctx: JobContext, mode: com.shivrajtode.superflasher.core.Mode): String {
        ctx.log("Mode: ${mode.label}")
        ctx.log("Bundled adb/fastboot binaries: ${if (binary.available()) "present (${binary.adbPath.parent})" else "MISSING"}; binary transport active: ${useBinary()}")
        ctx.log("Root available (su in PATH): ${com.shivrajtode.superflasher.core.Privilege.isRootAvailable()}")
        ctx.log("Shizuku running: ${com.shivrajtode.superflasher.core.Privilege.isShizukuRunning()}, permission: ${com.shivrajtode.superflasher.core.Privilege.hasShizukuPermission()}, uid: ${com.shivrajtode.superflasher.core.Privilege.shizukuUid()}")
        val devices = usb.listDevices()
        if (devices.isEmpty()) ctx.log("USB: no devices")
        devices.forEach {
            ctx.log("USB: ${it.displayName} ${it.vendorId.toString(16)}:${it.productId.toString(16)} ${it.kind.label} permission=${usb.hasPermission(it.device)}")
        }
        ctx.log("Storage: ${android.os.Environment.getExternalStorageDirectory().absolutePath} readable=${android.os.Environment.getExternalStorageDirectory().canRead()}")
        ctx.log("Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}), ${android.os.Build.MODEL}")
        return "Doctor check complete. See log."
    }
}
