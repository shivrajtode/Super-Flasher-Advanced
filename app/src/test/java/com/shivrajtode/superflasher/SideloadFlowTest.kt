package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.engine.DetectedState
import com.shivrajtode.superflasher.engine.DeviceKind
import com.shivrajtode.superflasher.engine.SideloadFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** vc22: Shizuku + Non-root sideload regressions from the user's screenshots. */
class SideloadFlowTest {
    @Test fun nonRootSideloadAcceptsSideloadStateImmediately() {
        // vc21 looped "Waiting for ADB device... seen: Recovery sideload"
        // because the wait set excluded SIDELOAD.
        assertTrue(DeviceKind.SIDELOAD in SideloadFlow.acceptedKinds)
        assertTrue(SideloadFlow.matches(DeviceKind.SIDELOAD, DetectedState.SIDELOAD))
        // The old ADB-only wait could never match a sideload device.
        assertFalse(SideloadFlow.matches(DeviceKind.ADB, DetectedState.SIDELOAD))
        assertTrue(SideloadFlow.matches(DeviceKind.ADB, DetectedState.ADB_DEVICE))
        assertTrue(SideloadFlow.matches(DeviceKind.ADB, DetectedState.RECOVERY))
    }

    @Test fun noKillServerWhenAlreadyDetectedInSideload() {
        // Root is hardware-proven perfect: zero changes to its order.
        assertFalse(SideloadFlow.shouldKillServerBeforeSideload(DetectedState.SIDELOAD))
        assertFalse(SideloadFlow.shouldRestartShizukuServer(
            com.shivrajtode.superflasher.core.Mode.ROOT))
        assertFalse(SideloadFlow.shouldRestartShizukuServer(
            com.shivrajtode.superflasher.core.Mode.NON_ROOT))
    }

    @Test fun shizukuChmodBeforeServerRestartThenWait() {
        // vc24: Shizuku server started before chmod never saw the
        // sideload device. Order is chmod first, then restart, then wait.
        assertTrue(SideloadFlow.shouldRestartShizukuServer(
            com.shivrajtode.superflasher.core.Mode.SHIZUKU))
        assertEquals(
            listOf("chmod", "kill-server", "chmod", "start-server", "wait-sideload"),
            SideloadFlow.shizukuPrepareSteps,
        )
    }

    @Test fun shizukuShellAdbBlindToUsbFallsBackToInAppEngine() {
        // vc27 video: Shizuku adb devices empty, then
        // "device 4f90e433 not found". Shell domain has no SELinux
        // usb_device allow, so binary route cannot work shell-started.
        val shizuku = com.shivrajtode.superflasher.core.Mode.SHIZUKU
        assertTrue(SideloadFlow.shizukuNeedsInAppFallback(shizuku, null))
        assertTrue(SideloadFlow.shizukuNeedsInAppFallback(shizuku, ""))
        // Root-started Shizuku (uid 0) lists it: keep binary, no popup.
        assertFalse(SideloadFlow.shizukuNeedsInAppFallback(shizuku, "4f90e433"))
        // Root/Non-root never take the fallback branch.
        assertFalse(SideloadFlow.shizukuNeedsInAppFallback(
            com.shivrajtode.superflasher.core.Mode.ROOT, null))
        assertFalse(SideloadFlow.shizukuNeedsInAppFallback(
            com.shivrajtode.superflasher.core.Mode.NON_ROOT, null))
    }

    @Test fun shizukuBinaryMissedDeviceOnlyBeforeAnyProgress() {
        val shizuku = com.shivrajtode.superflasher.core.Mode.SHIZUKU
        assertTrue(SideloadFlow.shizukuBinaryMissedDevice(
            shizuku, 1, "adb: device '4f90e433' not found", -1))
        assertTrue(SideloadFlow.shizukuBinaryMissedDevice(
            shizuku, 1, "adb: sideload connection failed: no devices/emulators found", -1))
        // Mid-transfer failure: never silently restart via fallback.
        assertFalse(SideloadFlow.shizukuBinaryMissedDevice(
            shizuku, 1, "no devices/emulators found", 42))
        assertFalse(SideloadFlow.shizukuBinaryMissedDevice(
            com.shivrajtode.superflasher.core.Mode.ROOT, 1, "not found", -1))
        assertFalse(SideloadFlow.shizukuBinaryMissedDevice(shizuku, 0, "", -1))
    }

    @Test fun serialArgsOnlyWhenKnown() {
        assertEquals(listOf("-s", "4f90e433"), SideloadFlow.serialArgs("4f90e433"))
        assertEquals(emptyList<String>(), SideloadFlow.serialArgs(null))
        assertEquals(emptyList<String>(), SideloadFlow.serialArgs(" "))
    }
}
