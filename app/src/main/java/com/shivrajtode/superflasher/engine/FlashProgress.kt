package com.shivrajtode.superflasher.engine

/**
 * Truthful partition-flash progress (vc28).
 *
 * Field report: boot/recovery flash said 100% before it was done. Cause: the
 * download/send phase reaching 100% was shown as the whole job, while
 * the bootloader was still WRITING the partition (the long part).
 * Now sending maps into 0..99% with real bytes, the writing phase is
 * labelled "Writing <partition>…" at 99%, and 100% happens only after
 * the bootloader answers OKAY / fastboot reports Finished.
 */
object FlashProgress {
    enum class Phase { SENDING, WRITING, DONE }

    /** Phase from one fastboot output line, or null if unrelated. */
    fun phaseOf(line: String): Phase? {
        val l = line.trim()
        return when {
            l.startsWith("Sending", ignoreCase = true) -> Phase.SENDING
            l.startsWith("Writing", ignoreCase = true) -> Phase.WRITING
            l.startsWith("Finished", ignoreCase = true) -> Phase.DONE
            else -> null
        }
    }

    /** Overall percent while sending: [sendPercent] scaled into 0..99. */
    fun overallPercent(sendPercent: Int): Int =
        (sendPercent.coerceIn(0, 100) * 99) / 100

    /** Bytes done to report for [sendPercent] of [totalBytes]; never total. */
    fun sendingDone(sendPercent: Int, totalBytes: Long): Long {
        if (totalBytes <= 0) return overallPercent(sendPercent).toLong()
        val done = totalBytes * overallPercent(sendPercent) / 100
        return done.coerceAtMost((totalBytes * 99 / 100).coerceAtLeast(0))
    }

    /** Done bytes for the writing phase: 99%, never 100% early. */
    fun writingDone(totalBytes: Long): Long =
        if (totalBytes <= 0) 99 else (totalBytes * 99 / 100).coerceAtLeast(0)

    fun sendingLabel(partition: String, done: Long, total: Long): String =
        "Sending $partition · ${PushProgress.fmtBytes(done)} / ${PushProgress.fmtBytes(total)}"

    fun writingLabel(partition: String): String = "Writing $partition…"
}

/**
 * Tracks one binary `fastboot flash` run: percent lines are the send
 * phase, "Writing …" flips to the writing phase at 99%, and only
 * [finish] (caller confirmed OKAY/exit 0) may report 100%.
 */
class BinaryFlashTracker(
    private val partition: String,
    private val totalBytes: Long,
) {
    var phase: FlashProgress.Phase = FlashProgress.Phase.SENDING
        private set
    private var lastPercent = -1

    /** Returns (done, total, label) to report, or null for no update. */
    fun onLine(line: String): Triple<Long, Long, String>? {
        val p = FlashProgress.phaseOf(line) ?: return null
        if (p == FlashProgress.Phase.WRITING && phase != FlashProgress.Phase.WRITING) {
            phase = p
            return Triple(
                FlashProgress.writingDone(totalBytes),
                totalOr100(),
                FlashProgress.writingLabel(partition),
            )
        }
        if (p == FlashProgress.Phase.SENDING) phase = p
        return null
    }

    fun onPercent(percent: Int): Triple<Long, Long, String>? {
        if (phase == FlashProgress.Phase.WRITING) return null
        val pct = percent.coerceIn(0, 100)
        if (pct < lastPercent) return null // monotonic, no backwards jumps
        lastPercent = pct
        val done = FlashProgress.sendingDone(pct, totalBytes)
        val shownDone = if (totalBytes > 0) totalBytes * pct / 100 else done
        return Triple(done, totalOr100(), FlashProgress.sendingLabel(partition, shownDone, totalBytes))
    }

    /** Only after bootloader OKAY: the one place 100% is reported. */
    fun finish(): Triple<Long, Long, String> {
        phase = FlashProgress.Phase.DONE
        return Triple(totalOr100(), totalOr100(), "Flashed $partition")
    }

    private fun totalOr100(): Long = if (totalBytes > 0) totalBytes else 100
}

/**
 * Shizuku sideload route (vc28): verify was too slow because every
 * sideload ran the full diag + server restart + wait loop. The route
 * is knowable up front: shell-started Shizuku (uid 2000) can never
 * see USB (SELinux), root-started (uid 0) uses the binary. Decide
 * instantly from the uid, cache the decision per uid across runs,
 * and only verify once when the uid is unknown and nothing cached.
 */
object ShizukuRoute {
    enum class Route { BINARY, IN_APP, VERIFY }

    const val UID_SHELL = 2000
    const val UID_ROOT = 0

    fun decide(uid: Int, cachedUid: Int, cachedRoute: String?): Route = when (uid) {
        UID_SHELL -> Route.IN_APP
        UID_ROOT -> Route.BINARY
        else -> when {
            cachedUid == uid && cachedRoute == Route.BINARY.name -> Route.BINARY
            cachedUid == uid && cachedRoute == Route.IN_APP.name -> Route.IN_APP
            else -> Route.VERIFY
        }
    }
}
