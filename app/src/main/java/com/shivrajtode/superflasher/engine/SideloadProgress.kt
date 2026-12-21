package com.shivrajtode.superflasher.engine

import java.util.BitSet

/**
 * Truthful sideload progress (vc26).
 *
 * Recovery FUSE does not request blocks in order: it asks for block 0,
 * then a far/last block, then re-requests blocks it already got. The old
 * "highest offset served" therefore jumped to ~100% in the first seconds
 * (the user's vc25 proof: bar full while still sending). Progress is now
 * unique blocks served / total blocks; re-requests change nothing.
 */
class SideloadProgress(val size: Long, val blockSize: Int = 64 * 1024) {
    val totalBlocks: Long =
        if (size <= 0) 0 else (size + blockSize - 1) / blockSize
    private val served = BitSet(totalBlocks.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())

    var servedBlocks: Long = 0
        private set
    var servedBytes: Long = 0
        private set

    val percent: Int
        get() = if (size <= 0) 100
        else ((servedBytes.coerceIn(0, size) * 100) / size).toInt()

    val allServed: Boolean get() = totalBlocks == 0L || servedBlocks >= totalBlocks

    /** Mark [block] served; returns true only the first time. */
    fun markServed(block: Long): Boolean {
        if (block < 0 || block >= totalBlocks) return false
        val index = block.toInt()
        if (served.get(index)) return false
        served.set(index)
        servedBlocks++
        val offset = block * blockSize
        servedBytes += minOf(blockSize.toLong(), size - offset)
        return true
    }

    companion object {
        /** Job-dialog label; the dialog appends the % after it. */
        fun label(done: Long, total: Long): String =
            "Sending zip · ${PushProgress.fmtBytes(done)} / ${PushProgress.fmtBytes(total)}"

        /** Same label with ETA, so Root/Shizuku binary sideload reads
         *  exactly like the Non-root in-app one (vc28). */
        fun label(done: Long, total: Long, etaSeconds: Long?): String {
            val base = label(done, total)
            val pct = PushProgress.percent(done, total)
            return if (etaSeconds != null && etaSeconds > 0 && pct in 1..99) {
                "$base · about ${fmtEta(etaSeconds)} left"
            } else base
        }

        /** Clean one-line log summary, e.g. "Sending… 42% (900.0 MB / 2.01 GB)". */
        fun summary(done: Long, total: Long, etaSeconds: Long? = null): String {
            val pct = PushProgress.percent(done, total)
            val base = "Sending… $pct% (${PushProgress.fmtBytes(done)} / ${PushProgress.fmtBytes(total)})"
            return if (etaSeconds != null && etaSeconds > 0 && pct in 1..99) {
                "$base · about ${fmtEta(etaSeconds)} left"
            } else base
        }

        fun fmtEta(seconds: Long): String = when {
            seconds < 60 -> "${seconds}s"
            seconds < 3600 -> "${seconds / 60}m ${seconds % 60}s"
            else -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
        }

        /** ETA from elapsed time and bytes done; null until measurable. */
        fun etaSeconds(done: Long, total: Long, elapsedMs: Long): Long? {
            if (done <= 0 || total <= done || elapsedMs < 1000) return null
            val rate = done.toDouble() / elapsedMs // bytes per ms
            if (rate <= 0) return null
            return ((total - done) / rate / 1000).toLong()
        }
    }
}

/**
 * Throttles clean summary log lines: at most one per [minPercentStep]%
 * of progress or [minIntervalMs], whichever comes first. Never logs the
 * same percent twice in a row; 100% is left to the completion line.
 */
class SummaryLogThrottle(
    private val minPercentStep: Int = 5,
    private val minIntervalMs: Long = 10_000,
) {
    private var lastPercent = -1
    private var lastAtMs = 0L

    fun shouldLog(percent: Int, nowMs: Long): Boolean {
        if (percent <= 0 || percent >= 100 || percent == lastPercent) return false
        val due = lastPercent < 0 ||
            percent - lastPercent >= minPercentStep ||
            nowMs - lastAtMs >= minIntervalMs
        if (!due) return false
        lastPercent = percent
        lastAtMs = nowMs
        return true
    }
}
