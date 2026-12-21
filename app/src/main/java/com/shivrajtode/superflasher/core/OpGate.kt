package com.shivrajtode.superflasher.core

import java.util.concurrent.atomic.AtomicInteger

/**
 * Tracks running jobs so UI detector POLLING pauses while an operation
 * owns the USB link. Probing mid-flash (adb devices / fastboot devices)
 * races the transfer and can drop it (Shizuku sideload died at 11%).
 *
 * Only polling probes pause. A job's own probes (Fix connection,
 * waitFor, sideload target check) must NEVER pause: vc16 keyed this off
 * a ThreadLocal, but job bodies are coroutines that resume on other IO
 * threads, so the job's own detection could be silently served the
 * stale cached state (vc17 regression: 18d1:4ee7 sideload device read
 * as "Unknown USB device / adb not answering").
 */
object OpGate {
    private val active = AtomicInteger(0)

    val isActive: Boolean get() = active.get() > 0

    fun begin() {
        active.incrementAndGet()
    }

    fun end() {
        // Never below zero, even on unbalanced end() calls.
        active.updateAndGet { if (it > 0) it - 1 else 0 }
    }

    /**
     * True only for UI polling probes while a job is running.
     * Internal/job probes ([polling] = false) are never paused,
     * on any thread, job running or not.
     */
    fun shouldPauseProbe(polling: Boolean = false): Boolean = polling && isActive

    // inline so suspend job bodies can run inside it.
    inline fun <T> withOp(block: () -> T): T {
        begin()
        try {
            return block()
        } finally {
            end()
        }
    }
}
