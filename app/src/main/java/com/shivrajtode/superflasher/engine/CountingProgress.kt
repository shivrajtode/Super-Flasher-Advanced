package com.shivrajtode.superflasher.engine

/**
 * Live counting MB progress for binary (Root/Shizuku) jobs (vc30).
 *
 * Field report: Non-root sideload shows the MB counter counting live, but
 * Root/Shizuku only jumped in coarse integer adb % steps — the MB
 * label sat static between reports. The bundled adb/fastboot only
 * report integer percent, so between reports we interpolate the byte
 * counter at the measured transfer rate, ticking every ~150 ms.
 *
 * Truth rules:
 *  - monotonic: the counter never goes backwards;
 *  - capped: interpolation never reaches the next integer percent
 *    boundary (the next value adb could report) nor the total;
 *  - snaps truthfully: a new report at/above the interpolated value
 *    takes over immediately; a report below it just raises the cap.
 *  - no invented rate: before the first measurable report the
 *    counter stays where the reports put it.
 */
class CountingProgress(
    val totalBytes: Long,
    private val startMs: Long = System.currentTimeMillis(),
) {
    var displayedBytes: Long = 0
        private set
    var lastPercent: Int = -1
        private set

    private var anchorBytes: Long = 0
    private var anchorMs: Long = startMs
    private var capBytes: Long = 0
    private var rateBytesPerMs: Double = 0.0
    private var finished = false

    /** Measured rate for ETA; 0 until measurable. */
    val ratePerMs: Double get() = rateBytesPerMs

    fun etaSeconds(nowMs: Long): Long? {
        if (finished || rateBytesPerMs <= 0 || totalBytes <= displayedBytes) return null
        if (nowMs - startMs < 1000) return null
        return ((totalBytes - displayedBytes) / rateBytesPerMs / 1000).toLong()
            .takeIf { it > 0 }
    }

    /**
     * One integer percent report from adb/fastboot. Returns the byte
     * counter to display now.
     */
    fun onPercent(percent: Int, nowMs: Long = System.currentTimeMillis()): Long {
        if (finished || totalBytes <= 0) return displayedBytes
        val pct = percent.coerceIn(0, 100)
        if (pct < lastPercent) return displayedBytes // monotonic
        val bytes = if (pct >= 100) totalBytes else totalBytes * pct / 100
        val cap = if (pct >= 100) totalBytes
        else (totalBytes * (pct + 1) / 100 - 1).coerceAtLeast(bytes)
        return onBytes(bytes, cap, nowMs, pct)
    }

    /**
     * One exact byte report (e.g. a finished push chunk) with the cap
     * interpolation may approach but not reach before the next report.
     */
    fun onBytes(
        bytesIn: Long,
        capIn: Long,
        nowMs: Long = System.currentTimeMillis(),
        percent: Int = -1,
    ): Long {
        if (finished || totalBytes <= 0) return displayedBytes
        val bytes = bytesIn.coerceIn(0, totalBytes)
        if (percent >= 0) lastPercent = percent
        updateRate(bytes, nowMs)
        anchorBytes = bytes
        anchorMs = nowMs
        capBytes = capIn.coerceIn(bytes, totalBytes)
        if (bytes > displayedBytes) displayedBytes = bytes
        return displayedBytes
    }

    private fun updateRate(bytes: Long, nowMs: Long) {
        val deltaBytes = bytes - anchorBytes
        val deltaMs = nowMs - anchorMs
        if (deltaBytes > 0 && deltaMs >= 200) {
            val instant = deltaBytes.toDouble() / deltaMs
            rateBytesPerMs = if (rateBytesPerMs <= 0) instant
            else rateBytesPerMs * 0.5 + instant * 0.5
        } else if (rateBytesPerMs <= 0 && bytes > 0 && nowMs - startMs >= 500) {
            // First report: average rate since the job started sending.
            rateBytesPerMs = bytes.toDouble() / (nowMs - startMs)
        }
    }

    /** Interpolated counter at [nowMs]; call every ~100-200 ms. */
    fun tick(nowMs: Long = System.currentTimeMillis()): Long {
        if (finished || totalBytes <= 0 || rateBytesPerMs <= 0) return displayedBytes
        if (lastPercent >= 100) return displayedBytes
        val predicted = anchorBytes + (rateBytesPerMs * (nowMs - anchorMs)).toLong()
        val capped = predicted.coerceAtMost(capBytes).coerceAtMost(totalBytes)
        if (capped > displayedBytes) displayedBytes = capped
        return displayedBytes
    }

    /** Job really finished: the one place the counter shows total. */
    fun finish(): Long {
        finished = true
        displayedBytes = totalBytes
        lastPercent = 100
        return displayedBytes
    }

    /** A retry restarts the transfer; the counter honestly restarts. */
    fun reset(nowMs: Long = System.currentTimeMillis()) {
        displayedBytes = 0
        lastPercent = -1
        anchorBytes = 0
        anchorMs = nowMs
        capBytes = 0
        rateBytesPerMs = 0.0
        finished = false
    }
}

/**
 * Drives a [CountingProgress] on a daemon ticker thread so the MB
 * counter counts live between integer percent reports. Emissions are
 * serialized and only sent when the counter actually moved.
 */
class CountingProgressTicker(
    totalBytes: Long,
    private val tickMs: Long = 150,
    private val emit: (doneBytes: Long, totalBytes: Long, etaSeconds: Long?) -> Unit,
) {
    val counter = CountingProgress(totalBytes)
    private val lock = Any()
    @Volatile private var running = false
    private var thread: Thread? = null
    private var lastEmitted = -1L

    fun start() {
        synchronized(lock) {
            if (running) return
            running = true
            emitLocked(counter.displayedBytes, System.currentTimeMillis(), force = true)
        }
        thread = Thread({
          try {
            while (running) {
                try { Thread.sleep(tickMs) } catch (e: InterruptedException) { break }
                if (!running) break
                synchronized(lock) {
                    if (running) {
                        val now = System.currentTimeMillis()
                        emitLocked(counter.tick(now), now)
                    }
                }
            }
          } catch (_: Throwable) {
            // Ticker is cosmetic; never take the app down with it.
          }
        }, "counting-progress").apply { isDaemon = true; start() }
    }

    fun onPercent(percent: Int) {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            emitLocked(counter.onPercent(percent, now), now)
        }
    }

    fun onBytes(bytes: Long, capBytes: Long) {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            emitLocked(counter.onBytes(bytes, capBytes, now), now)
        }
    }

    fun reset() {
        synchronized(lock) {
            counter.reset()
            lastEmitted = -1L
            emitLocked(0, System.currentTimeMillis(), force = true)
        }
    }

    /** Stop ticking and show the full total (job confirmed done). */
    fun finish() {
        stopThread()
        synchronized(lock) {
            emitLocked(counter.finish(), System.currentTimeMillis(), force = true)
        }
    }

    fun stop() = stopThread()

    private fun stopThread() {
        running = false
        thread?.interrupt()
        thread = null
    }

    private fun emitLocked(done: Long, nowMs: Long, force: Boolean = false) {
        if (!force && done == lastEmitted) return
        lastEmitted = done
        try {
            emit(done, counter.totalBytes, counter.etaSeconds(nowMs))
        } catch (_: Throwable) {
            // Progress UI/notification failure must never crash the
            // ticker thread or the transfer calling onPercent/onBytes.
        }
    }
}
