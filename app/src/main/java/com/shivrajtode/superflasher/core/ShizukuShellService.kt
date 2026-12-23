package com.shivrajtode.superflasher.core

import android.content.Context
import android.os.Binder
import android.os.Parcel
import java.io.File

/** A Binder user service executes binaries as Shizuku's UID without the private process API. */
class ShizukuShellService() : Binder() {
    private var context: Context? = null

    constructor(context: Context) : this() {
        this.context = context
    }

    @Volatile private var currentProcess: Process? = null
    @Volatile private var killRequested = false

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        when (code) {
            CODE_DESTROY -> {
                destroy()
                return true
            }
            CODE_KILL -> {
                data.enforceInterface(DESCRIPTOR)
                killCurrent()
                reply?.writeNoException()
                return true
            }
            CODE_RUN -> {
                data.enforceInterface(DESCRIPTOR)
                val cmd = data.createStringArray() ?: emptyArray()
                val outputPath = data.readString() ?: ""
                val home = data.readString() ?: ""
                val tmp = data.readString() ?: ""
                val stdoutPath = data.readString() ?: ""
                // Own adb server port (5040), never Root's 5039: a server
                // started by root (uid 0, root HOME/keys) reused by the
                // shell-uid client drops transfers mid-sideload.
                val adbPort = if (data.dataAvail() > 0) data.readString() ?: "5040" else "5040"
                killRequested = false
                val exitCode = try {
                    require(cmd.isNotEmpty()) { "No binary command supplied" }
                    require(outputPath.isNotBlank()) { "No output log path supplied" }
                    try {
                        Runtime.getRuntime().exec(arrayOf(
                            "sh", "-c", "chmod 666 /dev/bus/usb/*/* 2>/dev/null",
                        )).waitFor()
                    } catch (_: Exception) {
                        // Shell USB permissions depend on the device's security policy.
                    }
                    val output = File(outputPath)
                    output.parentFile?.mkdirs()
                    if (stdoutPath.isNotBlank()) File(stdoutPath).parentFile?.mkdirs()
                    // vc57: unbuffer adb sideload progress (see
                    // BinaryTransport) so % streams live in Shizuku too.
                    val effectiveCmd = if ("sideload" in cmd &&
                        File("/system/bin/stdbuf").exists()) {
                        arrayOf("stdbuf", "-o0", "-e0", *cmd)
                    } else cmd
                    val builder = ProcessBuilder(*effectiveCmd)
                    // adb must never block waiting on stdin during a long op.
                    try { builder.redirectInput(File("/dev/null")) } catch (_: Exception) {}
                    builder.environment().apply {
                        if (home.isNotBlank()) put("HOME", home)
                        if (tmp.isNotBlank()) put("TMPDIR", tmp)
                        put("ANDROID_ADB_SERVER_PORT", adbPort)
                    }
                    if (stdoutPath.isBlank()) {
                        builder.redirectErrorStream(true)
                        output.outputStream().use { log ->
                            val process = builder.start()
                            currentProcess = process
                            // A kill can arrive while chmod or file preparation is still running.
                            if (killRequested) process.destroyForcibly()
                            process.inputStream.use { input ->
                                val buffer = ByteArray(8192)
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    log.write(buffer, 0, count)
                                    log.flush()
                                }
                            }
                            process.waitFor()
                        }
                    } else {
                        builder.redirectOutput(File(stdoutPath)).redirectError(output)
                        val process = builder.start()
                        currentProcess = process
                        if (killRequested) process.destroyForcibly()
                        process.waitFor()
                    }
                } catch (e: Throwable) {
                    // Kill races the output copy loop (InterruptedIO-
                    // Exception on close): report exit -1, never crash
                    // the shell service process.
                    killCurrent()
                    try {
                        File(outputPath).appendText("error: ${e.message ?: e.javaClass.simpleName}\n")
                    } catch (_: Exception) {}
                    -1
                } finally {
                    currentProcess = null
                }
                reply?.writeNoException()
                reply?.writeInt(exitCode)
                return true
            }
            else -> return super.onTransact(code, data, reply, flags)
        }
    }

    private fun killCurrent() {
        killRequested = true
        try { currentProcess?.destroyForcibly() } catch (_: Exception) {}
    }

    /** Shizuku sends its reserved destroy transaction when removing this user service. */
    fun destroy() {
        killCurrent()
        kotlin.system.exitProcess(0)
    }

    companion object {
        const val DESCRIPTOR = "com.shivrajtode.superflasher.IShizukuShell"
        const val CODE_RUN = 1
        const val CODE_KILL = 2
        const val CODE_DESTROY = 16777114
    }
}
