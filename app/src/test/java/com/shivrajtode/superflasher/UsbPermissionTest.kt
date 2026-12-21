package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.engine.PermissionGate
import com.shivrajtode.superflasher.engine.pickInterfaceIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbPermissionTest {
    @Test
    fun concurrentPermissionAsksCoalesceIntoOnePopup() {
        val gate = PermissionGate()
        val results = mutableListOf<Boolean>()
        assertTrue(gate.begin(7) { results += it })   // first: show popup
        assertFalse(gate.begin(7) { results += it })  // retry: queued, no popup
        assertFalse(gate.begin(7) { results += it })
        assertTrue(gate.isPending(7))
        gate.finish(7, true)
        assertEquals(listOf(true, true, true), results)
        assertFalse(gate.isPending(7))
        // After finish, a new ask may show again (e.g. replug, new grant).
        assertTrue(gate.begin(7) { results += it })
        gate.finish(7, false)
        assertEquals(false, results.last())
    }

    @Test
    fun adbInterfaceBeatsDiagMtpAndFastboot() {
        // Composite 05c6:9039-style: diag, MTP, fastboot, ADB.
        val ifaces = listOf(
            Triple(0xFF, 0xFF, 0xFF),
            Triple(6, 1, 1),
            Triple(0xFF, 0x42, 0x03),
            Triple(0xFF, 0x42, 0x01),
        )
        assertEquals(3, pickInterfaceIndex(ifaces))
        assertEquals(2, pickInterfaceIndex(ifaces.dropLast(1)))
        assertEquals(-1, pickInterfaceIndex(listOf(Triple(6, 1, 1))))
    }
}
