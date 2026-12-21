package com.shivrajtode.superflasher.core

import android.content.Context
import android.content.pm.PackageManager
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit

/**
 * Root / Shizuku privilege handling. Root/Shizuku detection and operations
 * run the bundled adb/fastboot binaries through su / the Shizuku process;
 * no Android USB permission is requested in those modes.
 */
object Privilege {

    data class ShellResult(val exitCode: Int, val output: String)

    /** Run a command via su. Triggers the superuser popup if not yet granted. */
    fun rootShell(command: String, timeoutSec: Long = 30): ShellResult {
        return try {
            val process = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val output = StringBuilder()
            // Safe reader: destroy-on-timeout races readLine with
            // InterruptedIOException; that must never crash the app.
            val reader = ProcessLineRunner.startReader(process) { line ->
                synchronized(output) { output.appendLine(line) }
            }
            val finished = process.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                ProcessLineRunner.destroyQuietly(process)
                ProcessLineRunner.closeStreamsQuietly(process)
                reader.join(1000)
                return ShellResult(-1, "Timed out waiting for root. $output")
            }
            reader.join(2000)
            if (reader.isAlive) {
                ProcessLineRunner.closeStreamsQuietly(process)
                reader.join(500)
            }
            ShellResult(process.exitValue(), output.toString().trim())
        } catch (e: Exception) {
            ShellResult(-1, e.message ?: "su failed")
        }
    }

    /** True if root granted. Selecting Root mode calls this -> popup appears. */
    fun requestRoot(): Pair<Boolean, String> {
        val result = rootShell("id", 60)
        return if (result.exitCode == 0 && result.output.contains("uid=0")) {
            true to "Root granted"
        } else {
            false to "Root denied. Allow it in your root manager, or use another mode."
        }
    }

    fun isRootAvailable(): Boolean = try {
        ProcessBuilder("which", "su").start().waitFor() == 0
    } catch (e: Exception) {
        false
    }

    // ---- Shizuku ----

    fun isShizukuRunning(): Boolean = try {
        Shizuku.pingBinder()
    } catch (e: Exception) {
        false
    }

    fun hasShizukuPermission(): Boolean = try {
        isShizukuRunning() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Exception) {
        false
    }

    /**
     * Request Shizuku permission; the official popup appears.
     * onResult(granted, message). If Shizuku is not running, reports guidance.
     */
    fun requestShizuku(onResult: (Boolean, String) -> Unit) {
        if (!isShizukuRunning()) {
            onResult(
                false,
                "Shizuku is not running. Start Shizuku first.",
            )
            return
        }
        if (hasShizukuPermission()) {
            onResult(true, "Shizuku granted")
            return
        }
        // Exactly-once callback + timeout: if the result listener never
        // fires (permission removed in Shizuku, binder died mid-request),
        // the mode selector used to stay busy/stuck forever (vc23 fix).
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        lateinit var listener: Shizuku.OnRequestPermissionResultListener
        fun finish(ok: Boolean, msg: String) {
            if (!done.compareAndSet(false, true)) return
            handler.removeCallbacksAndMessages(null)
            try { Shizuku.removeRequestPermissionResultListener(listener) } catch (_: Exception) {}
            onResult(ok, msg)
        }
        listener = object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    finish(true, "Shizuku granted")
                } else {
                    finish(false, "Shizuku denied. Allow it in Shizuku.")
                }
            }
        }
        Shizuku.addRequestPermissionResultListener(listener)
        handler.postDelayed({
            // Re-check reality before declaring failure: the user may have
            // granted it in the Shizuku app without the callback firing.
            if (hasShizukuPermission()) finish(true, "Shizuku granted")
            else finish(false, "Shizuku did not answer. Open Shizuku, allow Super Flasher, then tap Shizuku again.")
        }, 90_000)
        try {
            Shizuku.requestPermission(1001)
        } catch (e: Exception) {
            finish(false, "Shizuku request failed. Start Shizuku, then tap Shizuku again.")
        }
    }

    fun shizukuUid(): Int = try { Shizuku.getUid() } catch (e: Exception) { -1 }
    fun shizukuVersion(): Int = try { Shizuku.getVersion() } catch (e: Exception) { -1 }

}
