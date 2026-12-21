package com.shivrajtode.superflasher.core

import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * Runs a child process and drains its merged output on a daemon reader
 * thread that can NEVER crash the app.
 *
 * vc40 crash (Shiva, patch boot -> Cancel): cancelling destroyed the
 * process while the reader thread was blocked in readLine(); Android
 * threw InterruptedIOException ("read interrupted by close() on another
 * thread") on that thread, nothing caught it, and the whole app died.
 * A close/destroy race on cancel is normal, not an error: the reader
 * swallows every Throwable, and cancel waits for the reader to finish
 * before reporting Cancelled.
 */
object ProcessLineRunner {

    class Cancelled : Exception("Cancelled")

    /**
     * Drain [process] output lines to [log] until it exits or
     * [cancelled] turns true. Returns the exit code; throws [Cancelled]
     * on cancel (process destroyed, reader joined first).
     */
    fun run(
        process: Process,
        log: (String) -> Unit,
        cancelled: () -> Boolean,
        pollMs: Long = 100,
    ): Int {
        val reader = startReader(process, log)
        try {
            while (true) {
                if (cancelled()) {
                    destroyQuietly(process)
                    closeStreamsQuietly(process)
                    reader.join(1_000)
                    // Reap it so isAlive is truthful for callers.
                    try { process.waitFor(1, TimeUnit.SECONDS) }
                    catch (_: Throwable) {}
                    throw Cancelled()
                }
                if (process.waitFor(pollMs, TimeUnit.MILLISECONDS)) break
            }
            reader.join(2_000)
            if (reader.isAlive) {
                // Output pipe held open by a grandchild: closing our end
                // unblocks the reader (its InterruptedIOException is
                // swallowed inside startReader).
                closeStreamsQuietly(process)
                reader.join(500)
            }
            return process.exitValue()
        } finally {
            destroyQuietly(process)
        }
    }

    /** Reader thread that swallows everything, including cancel races. */
    fun startReader(process: Process, log: (String) -> Unit): Thread =
        Thread({
            try {
                BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isNotBlank()) {
                            try {
                                log(line.trim())
                            } catch (_: Throwable) {
                                // A broken log sink must not kill the reader.
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                // Normal on cancel/destroy: read interrupted by close()
                // on another thread, broken pipe, stream closed. The
                // process exit/cancel path reports the real outcome.
            }
        }, "process-output-reader").apply {
            isDaemon = true
            // Belt and braces: even an Error escaping the catch above
            // must not reach the default uncaught handler.
            setUncaughtExceptionHandler { _, _ -> }
            start()
        }

    fun destroyQuietly(process: Process) {
        try {
            if (process.isAlive) process.destroyForcibly()
        } catch (_: Throwable) {
        }
    }

    fun closeStreamsQuietly(process: Process) {
        try { process.inputStream.close() } catch (_: Throwable) {}
        try { process.errorStream.close() } catch (_: Throwable) {}
        try { process.outputStream.close() } catch (_: Throwable) {}
    }
}
