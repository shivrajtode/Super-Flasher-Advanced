package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.core.Mode
import com.shivrajtode.superflasher.core.ModeRefresh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** vc23: saved mode must reflect real permission on every start/resume. */
class ModeRefreshTest {

    @Test
    fun shizukuPermissionRemoved_fallsBackToNonRoot() {
        val r = ModeRefresh.resolve(Mode.SHIZUKU, shizukuRunning = true, shizukuGranted = false, suAvailable = true)
        assertEquals(Mode.NON_ROOT, r.effective)
        assertTrue(r.changed)
        assertNotNull(r.message)
    }

    @Test
    fun shizukuNotRunning_fallsBackToNonRoot() {
        val r = ModeRefresh.resolve(Mode.SHIZUKU, shizukuRunning = false, shizukuGranted = false, suAvailable = true)
        assertEquals(Mode.NON_ROOT, r.effective)
        assertTrue(r.changed)
    }

    @Test
    fun shizukuGranted_staysShizuku() {
        val r = ModeRefresh.resolve(Mode.SHIZUKU, shizukuRunning = true, shizukuGranted = true, suAvailable = false)
        assertEquals(Mode.SHIZUKU, r.effective)
        assertFalse(r.changed)
    }

    @Test
    fun rootWithSu_staysRoot_noPopupCheck() {
        val r = ModeRefresh.resolve(Mode.ROOT, shizukuRunning = false, shizukuGranted = false, suAvailable = true)
        assertEquals(Mode.ROOT, r.effective)
        assertFalse(r.changed)
    }

    @Test
    fun rootWithoutSu_fallsBackToNonRoot() {
        val r = ModeRefresh.resolve(Mode.ROOT, shizukuRunning = true, shizukuGranted = true, suAvailable = false)
        assertEquals(Mode.NON_ROOT, r.effective)
        assertTrue(r.changed)
    }

    @Test
    fun nonRoot_alwaysStays() {
        val r = ModeRefresh.resolve(Mode.NON_ROOT, shizukuRunning = false, shizukuGranted = false, suAvailable = false)
        assertEquals(Mode.NON_ROOT, r.effective)
        assertFalse(r.changed)
    }
}
