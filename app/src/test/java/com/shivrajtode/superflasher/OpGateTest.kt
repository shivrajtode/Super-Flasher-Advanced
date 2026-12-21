package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.core.OpGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class OpGateTest {

    @Test
    fun `probe not paused when idle`() {
        assertFalse(OpGate.isActive)
        assertFalse(OpGate.shouldPauseProbe())
        assertFalse(OpGate.shouldPauseProbe(polling = true))
    }

    @Test
    fun `only polling pauses during op, job probe never pauses on any thread`() {
        // vc17: job bodies are coroutines resuming on other IO threads;
        // the job's own Fix-connection/waitFor probe must never be served
        // stale cached state, while UI polling must pause mid-transfer.
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val worker = Thread {
            OpGate.withOp {
                inside.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }.apply { isDaemon = true; start() }
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        assertTrue(OpGate.isActive)
        assertTrue("UI polling must pause during op", OpGate.shouldPauseProbe(polling = true))
        assertFalse("job/internal probe must never pause", OpGate.shouldPauseProbe())
        assertFalse("job/internal probe must never pause", OpGate.shouldPauseProbe(polling = false))
        release.countDown()
        worker.join(5_000)
        assertFalse(OpGate.isActive)
        assertFalse(OpGate.shouldPauseProbe(polling = true))
    }

    @Test
    fun `nested begin end keeps gate until outermost end`() {
        OpGate.begin()
        OpGate.begin()
        OpGate.end()
        assertTrue(OpGate.isActive)
        assertTrue(OpGate.shouldPauseProbe(polling = true))
        assertFalse(OpGate.shouldPauseProbe())
        OpGate.end()
        assertFalse(OpGate.isActive)
    }

    @Test
    fun `end never goes negative`() {
        OpGate.end()
        OpGate.end()
        assertFalse(OpGate.isActive)
        OpGate.withOp { assertTrue(OpGate.isActive) }
        assertFalse(OpGate.isActive)
    }

    @Test
    fun `withOp releases on exception and returns value`() {
        assertEquals(42, OpGate.withOp { 42 })
        try {
            OpGate.withOp<Unit> { throw IllegalStateException("boom") }
            fail("expected exception")
        } catch (e: IllegalStateException) {
            assertEquals("boom", e.message)
        }
        assertFalse(OpGate.isActive)
        assertFalse(OpGate.shouldPauseProbe(polling = true))
    }
}
