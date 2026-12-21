package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.engine.CountingProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** vc30: Root/Shizuku MB counter counts live like Non-root. */
class CountingProgressTest {
    private val total = 2L * 1024 * 1024 * 1024 // 2 GB zip

    @Test fun countsBetweenIntegerPercentReports() {
        val c = CountingProgress(total, startMs = 0)
        c.onPercent(13, nowMs = 10_000)
        val at14 = c.onPercent(14, nowMs = 12_000)
        assertEquals(total * 14 / 100, at14)
        // 1s later at the measured rate (1% per 2s): halfway to 15%.
        val ticked = c.tick(nowMs = 13_000)
        assertTrue("counter must move between % reports", ticked > at14)
        assertTrue(ticked < total * 15 / 100)
    }

    @Test fun neverExceedsNextPercentBoundaryOrTotal() {
        val c = CountingProgress(total, startMs = 0)
        c.onPercent(14, nowMs = 1_000)
        // Even long after the report, interpolation caps below 15%.
        val capped = c.tick(nowMs = 600_000)
        assertTrue(capped < total * 15 / 100)
        assertTrue(capped > total * 14 / 100)
        c.onPercent(99, nowMs = 601_000)
        assertTrue(c.tick(nowMs = 900_000) < total)
    }

    @Test fun monotonicAndSnapsTruthfullyOnNewReport() {
        val c = CountingProgress(total, startMs = 0)
        c.onPercent(20, nowMs = 10_000)
        val interpolated = c.tick(nowMs = 11_000)
        // A lower/stale report never moves the counter backwards.
        assertEquals(interpolated, c.onPercent(19, nowMs = 11_100))
        assertTrue(c.tick(nowMs = 11_200) >= interpolated)
        // A higher report snaps straight to its truthful bytes.
        assertEquals(total * 25 / 100, c.onPercent(25, nowMs = 12_000))
    }

    @Test fun noInventedRateBeforeFirstMeasurableReport() {
        val c = CountingProgress(total, startMs = 0)
        assertEquals(0, c.tick(nowMs = 5_000))
        c.onPercent(0, nowMs = 5_000)
        assertEquals(0, c.tick(nowMs = 9_000))
    }

    @Test fun chunkBytesCountWithinNextChunkCap() {
        val chunk = total / 100
        val c = CountingProgress(total, startMs = 0)
        c.onBytes(chunk, capIn = chunk * 2 - 1, nowMs = 2_000)
        val ticked = c.tick(nowMs = 3_000)
        assertTrue(ticked > chunk)
        assertTrue(ticked < chunk * 2)
        assertEquals(chunk * 2, c.onBytes(chunk * 2, total, nowMs = 4_000))
    }

    @Test fun finishShowsTotalAndResetRestarts() {
        val c = CountingProgress(total, startMs = 0)
        c.onPercent(50, nowMs = 10_000)
        assertEquals(total, c.finish())
        assertEquals(total, c.tick(nowMs = 99_000))
        c.reset(nowMs = 100_000)
        assertEquals(0, c.displayedBytes)
        assertEquals(total * 10 / 100, c.onPercent(10, nowMs = 110_000))
    }

    @Test fun labelCountsInMbLikeNonRoot() {
        // The displayed label is built from the counting bytes, so the
        // MB figure moves every tick, not only on integer %.
        val c = CountingProgress(total, startMs = 0)
        c.onPercent(13, nowMs = 10_000)
        c.onPercent(14, nowMs = 12_000)
        val a = com.shivrajtode.superflasher.engine.SideloadProgress
            .label(c.tick(nowMs = 12_500), total)
        val b = com.shivrajtode.superflasher.engine.SideloadProgress
            .label(c.tick(nowMs = 13_500), total)
        assertTrue(a.startsWith("Sending zip ·"))
        assertTrue("MB label must count: $a vs $b", a != b)
    }
}
