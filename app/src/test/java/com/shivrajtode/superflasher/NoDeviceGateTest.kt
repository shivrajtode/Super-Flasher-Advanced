package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.core.FilesState
import com.shivrajtode.superflasher.core.FilesStateLogic
import com.shivrajtode.superflasher.core.TargetScreenGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** vc34: no device -> clear empty state, never skeleton/searching. */
class NoDeviceGateTest {
    @Test fun filesNoDeviceNeverListsOrLoads() {
        assertFalse(FilesStateLogic.shouldList("NONE", wirelessUsable = false))
        assertFalse(FilesStateLogic.shouldList(null, wirelessUsable = false))
        assertEquals(FilesState.NO_DEVICE,
            FilesStateLogic.stateForDetected("NONE", wirelessUsable = false))
        assertEquals(FilesState.NO_DEVICE,
            FilesStateLogic.stateForDetected(null, wirelessUsable = false))
    }

    @Test fun filesWrongModeNeverLists() {
        for (s in listOf("FASTBOOT", "FASTBOOTD", "SIDELOAD", "BROM", "EDL",
            "OFFLINE", "UNAUTHORIZED", "UNKNOWN_USB")) {
            assertFalse(s, FilesStateLogic.shouldList(s, wirelessUsable = false))
            assertEquals(s, FilesState.WRONG_MODE,
                FilesStateLogic.stateForDetected(s, wirelessUsable = false))
        }
    }

    @Test fun filesAdbAndRecoveryList() {
        assertTrue(FilesStateLogic.shouldList("ADB_DEVICE", false))
        assertTrue(FilesStateLogic.shouldList("RECOVERY", false))
        assertEquals(FilesState.LOADING,
            FilesStateLogic.stateForDetected("ADB_DEVICE", false))
    }

    @Test fun filesWirelessOnlyWhenBinaryUsable() {
        assertTrue(FilesStateLogic.shouldList("NONE", wirelessUsable = true))
        assertFalse(FilesStateLogic.shouldList("FASTBOOT", wirelessUsable = true))
    }

    @Test fun appManagerGate() {
        assertFalse(TargetScreenGate.canListApps("NONE", false))
        assertFalse(TargetScreenGate.canListApps(null, false))
        assertFalse(TargetScreenGate.canListApps("FASTBOOT", false))
        assertFalse(TargetScreenGate.canListApps("RECOVERY", false))
        assertTrue(TargetScreenGate.canListApps("ADB_DEVICE", false))
        assertTrue(TargetScreenGate.canListApps("NONE", true))
    }

    @Test fun partitionsGate() {
        assertFalse(TargetScreenGate.canReadPartitions("NONE", false))
        assertFalse(TargetScreenGate.canReadPartitions("SIDELOAD", false))
        assertTrue(TargetScreenGate.canReadPartitions("ADB_DEVICE", false))
        assertTrue(TargetScreenGate.canReadPartitions("RECOVERY", false))
        assertTrue(TargetScreenGate.canReadPartitions("FASTBOOT", false))
        assertTrue(TargetScreenGate.canReadPartitions("FASTBOOTD", false))
        assertTrue(TargetScreenGate.canReadPartitions("NONE", true))
        assertTrue(TargetScreenGate.isNoDevice("NONE", false))
        assertFalse(TargetScreenGate.isNoDevice("NONE", true))
        assertFalse(TargetScreenGate.isNoDevice("FASTBOOT", false))
    }

    @Test fun timeoutsBounded() {
        assertTrue(FilesStateLogic.DETECT_TIMEOUT_MS in 1..20_000)
        assertTrue(FilesStateLogic.SD_TIMEOUT_MS in 1..20_000)
        assertTrue(FilesStateLogic.LIST_TIMEOUT_MS in 1..60_000)
        assertTrue(FilesStateLogic.WATCH_INTERVAL_MS >= 2_000)
    }
}
