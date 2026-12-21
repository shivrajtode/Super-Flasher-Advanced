package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.engine.SideloadProgress
import com.shivrajtode.superflasher.engine.SummaryLogThrottle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SideloadProgressTest {

    @Test
    fun lastBlockFirstDoesNotJumpTo100() {
        // vc25 bug: FUSE asks block 0, then the last block; highest-offset
        // progress read 100% while almost nothing was sent.
        val block = 64 * 1024
        val size = block * 1000L
        val tracker = SideloadProgress(size, block)
        assertTrue(tracker.markServed(0))
        assertTrue(tracker.markServed(999))
        assertEquals(2L * block, tracker.servedBytes)
        assertEquals(0, tracker.percent)
        assertFalse(tracker.allServed)
    }

    @Test
    fun reRequestedBlocksCountOnce() {
        val block = 64 * 1024
        val tracker = SideloadProgress(block * 10L, block)
        assertTrue(tracker.markServed(5))
        assertFalse(tracker.markServed(5))
        assertFalse(tracker.markServed(5))
        assertEquals(block.toLong(), tracker.servedBytes)
        assertEquals(10, tracker.percent)
    }

    @Test
    fun partialLastBlockAndCompletion() {
        val block = 64 * 1024
        val size = block * 2L + 100
        val tracker = SideloadProgress(size, block)
        assertEquals(3L, tracker.totalBlocks)
        tracker.markServed(2) // partial last block first
        assertEquals(100L, tracker.servedBytes)
        tracker.markServed(0)
        tracker.markServed(1)
        assertEquals(size, tracker.servedBytes)
        assertEquals(100, tracker.percent)
        assertTrue(tracker.allServed)
    }

    @Test
    fun outOfRangeBlocksIgnored() {
        val tracker = SideloadProgress(1024, 64 * 1024)
        assertFalse(tracker.markServed(-1))
        assertFalse(tracker.markServed(1))
        assertEquals(0L, tracker.servedBytes)
    }

    @Test
    fun summaryIsCleanOneLine() {
        val line = SideloadProgress.summary(900L * 1024 * 1024, 2_100L * 1024 * 1024, 65)
        assertTrue(line.startsWith("Sending… 42% (900.0 MB / 2.05 GB)"))
        assertTrue(line.contains("about 1m 5s left"))
        assertFalse(line.contains("block"))
    }

    @Test
    fun throttleLogsEveryFivePercentOrTenSeconds() {
        val throttle = SummaryLogThrottle()
        assertTrue(throttle.shouldLog(1, 0))
        assertFalse(throttle.shouldLog(2, 1000)) // too soon, <5% step
        assertFalse(throttle.shouldLog(1, 20_000)) // same percent never repeats
        assertTrue(throttle.shouldLog(6, 2000)) // 5% step
        assertFalse(throttle.shouldLog(8, 3000))
        assertTrue(throttle.shouldLog(9, 13_000)) // 10s elapsed
        assertFalse(throttle.shouldLog(100, 30_000)) // completion line owns 100%
        assertFalse(throttle.shouldLog(0, 30_000))
    }

    @Test
    fun etaNeedsMeasurableRate() {
        assertEquals(null, SideloadProgress.etaSeconds(0, 1000, 5000))
        assertEquals(null, SideloadProgress.etaSeconds(100, 1000, 100))
        assertEquals(9L, SideloadProgress.etaSeconds(100, 1000, 1000))
    }
}
