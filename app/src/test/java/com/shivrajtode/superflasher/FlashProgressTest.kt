package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.engine.BinaryFlashTracker
import com.shivrajtode.superflasher.engine.FlashProgress
import com.shivrajtode.superflasher.engine.ShizukuRoute
import com.shivrajtode.superflasher.engine.SideloadProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** vc28: fix list — flash 100% early, Shizuku verify slow, Root progress. */
class FlashProgressTest {
    @Test fun sendingNeverReports100() {
        // Boot/recovery flash said 100% while bootloader still writing.
        assertEquals(99, FlashProgress.overallPercent(100))
        assertEquals(0, FlashProgress.overallPercent(0))
        assertTrue(FlashProgress.sendingDone(100, 64L * 1024 * 1024) < 64L * 1024 * 1024)
        assertTrue(FlashProgress.writingDone(64L * 1024 * 1024) < 64L * 1024 * 1024)
    }

    @Test fun trackerWritingPhaseAt99AndFinishOnly100() {
        val total = 32L * 1024 * 1024
        val t = BinaryFlashTracker("boot", total)
        val sending = t.onPercent(100)!!
        assertTrue(sending.first < total)
        assertTrue(sending.third.startsWith("Sending boot"))
        val writing = t.onLine("Writing 'boot'                            OKAY [  1.234s]")!!
        assertEquals(FlashProgress.Phase.WRITING, t.phase)
        assertTrue(writing.first < total)
        assertEquals("Writing boot…", writing.third)
        // Percent lines during writing change nothing.
        assertNull(t.onPercent(100))
        val done = t.finish()
        assertEquals(total, done.first)
        assertEquals(total, done.second)
    }

    @Test fun trackerMonotonicAndPhaseParsing() {
        val t = BinaryFlashTracker("recovery", 1000)
        assertTrue(t.onPercent(50) != null)
        assertNull(t.onPercent(40)) // no backwards jump
        assertEquals(FlashProgress.Phase.SENDING,
            FlashProgress.phaseOf("Sending 'recovery' (65536 KB)"))
        assertEquals(FlashProgress.Phase.DONE,
            FlashProgress.phaseOf("Finished. Total time: 2.0s"))
        assertNull(FlashProgress.phaseOf("(bootloader) partition-size:boot: 0x4000000"))
    }

    @Test fun shizukuRouteFromUidInstantly() {
        // Shell uid: straight to in-app, no verify. Root uid: binary.
        assertEquals(ShizukuRoute.Route.IN_APP, ShizukuRoute.decide(2000, -1, null))
        assertEquals(ShizukuRoute.Route.BINARY, ShizukuRoute.decide(0, -1, null))
        // Uid wins over a stale cache from the other start mode.
        assertEquals(ShizukuRoute.Route.IN_APP, ShizukuRoute.decide(2000, 0, "BINARY"))
        assertEquals(ShizukuRoute.Route.BINARY, ShizukuRoute.decide(0, 2000, "IN_APP"))
    }

    @Test fun shizukuRouteCacheOnlyForSameUid() {
        assertEquals(ShizukuRoute.Route.BINARY, ShizukuRoute.decide(-1, -1, "BINARY"))
        assertEquals(ShizukuRoute.Route.IN_APP, ShizukuRoute.decide(12345, 12345, "IN_APP"))
        assertEquals(ShizukuRoute.Route.VERIFY, ShizukuRoute.decide(-1, 0, "BINARY"))
        assertEquals(ShizukuRoute.Route.VERIFY, ShizukuRoute.decide(-1, Int.MIN_VALUE, null))
    }

    @Test fun sideloadLabelWithEtaLikeNonRoot() {
        val total = 2L * 1024 * 1024 * 1024
        val label = SideloadProgress.label(total / 2, total, 65)
        assertTrue(label.startsWith("Sending zip ·"))
        assertTrue(label.contains("about 1m 5s left"))
        assertEquals(SideloadProgress.label(0, total), SideloadProgress.label(0, total, 65))
    }
}
