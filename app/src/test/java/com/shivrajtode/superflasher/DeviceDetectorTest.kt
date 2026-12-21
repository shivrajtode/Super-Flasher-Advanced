package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.engine.DetectedDevice
import com.shivrajtode.superflasher.engine.DetectedState
import com.shivrajtode.superflasher.engine.DetectionDebouncer
import com.shivrajtode.superflasher.engine.DeviceProbeParser
import com.shivrajtode.superflasher.engine.probeScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** FlashKit-style detection parsing; privileged execution needs real devices. */
class DeviceDetectorTest {
    @Test fun adbDevicesLAllStates() {
        val out = """
            * daemon not running; starting now at tcp:5039
            * daemon started successfully
            List of devices attached
            ABC123 device product:tulip model:Redmi_Note_6_Pro device:tulip transport_id:1
            DEF456 recovery product:tulip model:Redmi_Note_6_Pro
            GHI789 sideload
            JKL012 offline
            MNO345 unauthorized
            PQR678 no permissions
        """.trimIndent()
        val entries = DeviceProbeParser.parseAdbDevicesL(out)
        assertEquals(6, entries.size)
        assertEquals("Redmi Note 6 Pro", entries[0].model)
        assertEquals("tulip", entries[0].product)
        assertEquals("no permissions", entries[5].state)
    }

    @Test fun fastbootDevicesParse() {
        assertEquals(listOf("ABC123"), DeviceProbeParser.parseFastbootDevices("ABC123\tfastboot\n"))
        assertTrue(DeviceProbeParser.parseFastbootDevices("").isEmpty())
        assertTrue(DeviceProbeParser.parseFastbootDevices("< waiting for any device >").isEmpty())
    }

    @Test fun probeOutputStates() {
        fun probe(adb: String = "", fb: String = "", fbu: String = "", uinfo: String = "") =
            DeviceProbeParser.parseProbeOutput(
                "@@ADB\n$adb\n@@FB\n$fb\n@@FBU\n$fbu\n@@UINFO\n$uinfo\n@@END",
            )
        assertEquals(DetectedState.ADB_DEVICE, probe("A device model:X").state)
        assertEquals(DetectedState.RECOVERY, probe("A recovery").state)
        assertEquals(DetectedState.SIDELOAD, probe("A sideload").state)
        assertEquals(DetectedState.OFFLINE, probe("A offline").state)
        assertEquals(DetectedState.UNAUTHORIZED, probe("A unauthorized").state)
        assertEquals(DetectedState.FASTBOOT, probe(fb = "A fastboot").state)
        assertEquals(
            DetectedState.FASTBOOTD,
            probe(fb = "A fastboot", fbu = "(bootloader) is-userspace: yes").state,
        )
        assertEquals(
            DetectedState.BROM,
            probe(uinfo = "DEV|1|0e8d:0003|MediaTek|BROM\nIF|ff/ff/ff").state,
        )
        assertEquals(
            DetectedState.EDL,
            probe(uinfo = "DEV|1|05c6:9008|Qualcomm|EDL").state,
        )
        assertEquals(
            DetectedState.UNKNOWN_USB,
            probe(uinfo = "DEV|1|18d1:4ee2|Xiaomi|Redmi\nIF|ff/42/01").state,
        )
        assertEquals(DetectedState.NONE, probe().state)
    }

    @Test fun sideloadUsb4ee7NeverUnknownWhenAdbEmpty() {
        // vc17 regression: in recovery sideload (18d1:4ee7), one
        // adb probe empty -> vc16 said Unknown/not answering, sideload
        // blocked. 4ee7 IS sideload; it must classify SIDELOAD.
        fun probe(adb: String = "", uinfo: String = "") =
            DeviceProbeParser.parseProbeOutput("@@ADB\n$adb\n@@FB\n\n@@UINFO\n$uinfo\n@@END")
        val u = "DEV|1|18d1:4ee7|Xiaomi|Redmi Note 6 Pro\nIF|ff/42/01"
        assertEquals(DetectedState.SIDELOAD, probe(uinfo = u).state)
        assertEquals("18d1:4ee7", probe(uinfo = u).usbId)
        assertEquals(DetectedState.SIDELOAD, probe("4f90e433 sideload", u).state)
    }

    @Test fun debounceNeedsTwoPollsAndKeepsLastOnTransientEmpty() {
        val d = DetectionDebouncer(required = 2)
        val adb = DetectedDevice(DetectedState.ADB_DEVICE, serial = "A", headline = "ADB device", hint = "")
        assertEquals(DetectedState.NONE, d.offer(adb).state)
        assertEquals(DetectedState.ADB_DEVICE, d.offer(adb).state)
        // Transient empty polls must not flip-flop the card: disappearing
        // needs 3 consecutive empty polls (tab switch / Files shell work
        // right before a Home poll caused the vc19 "No device" flip).
        assertEquals(DetectedState.ADB_DEVICE, d.offer(DetectedDevice.NONE).state)
        assertEquals(DetectedState.ADB_DEVICE, d.offer(DetectedDevice.NONE).state)
        assertEquals(DetectedState.NONE, d.offer(DetectedDevice.NONE).state)
        // Same-state refresh updates fields immediately.
        d.offer(adb); d.offer(adb)
        val renamed = adb.copy(model = "Redmi Note 6 Pro")
        assertEquals("Redmi Note 6 Pro", d.offer(renamed).model)
    }

    @Test fun probeScriptIsBinaryOnlyNoUsbManager() {
        val script = probeScript("/data/app/libadb.so", "/data/app/libfastboot.so")
        assertTrue(script.contains("chmod 666 /dev/bus/usb/*/*"))
        assertTrue(script.contains("devices -l"))
        assertTrue(script.contains("getvar is-userspace"))
        assertTrue(script.contains("/sys/bus/usb/devices"))
        // Self-heal: 4ee7 present but adb empty -> restart server, re-probe.
        assertTrue(script.contains("4ee7"))
        assertTrue(script.contains("kill-server"))
    }
}

class DetectorTabSwitchTest {
    @Test fun recoverySurvivesTabSwitchTransientEmpty() {
        val d = DetectionDebouncer(required = 2)
        val recovery = DetectedDevice(
            DetectedState.RECOVERY, serial = "4f90e433",
            headline = "Recovery device", hint = "",
        )
        d.offer(recovery); d.offer(recovery)
        assertEquals(DetectedState.RECOVERY, d.current.state)
        // Files -> Home: one transient empty probe must keep RECOVERY.
        assertEquals(DetectedState.RECOVERY, d.offer(DetectedDevice.NONE).state)
        // Next good probe restores fields immediately, no NONE in between.
        assertEquals(DetectedState.RECOVERY, d.offer(recovery).state)
        // UNKNOWN transient also cannot blank it in one poll.
        val unknown = DetectedDevice(DetectedState.UNKNOWN_USB, headline = "Unknown", hint = "")
        assertEquals(DetectedState.RECOVERY, d.offer(unknown).state)
        assertEquals(DetectedState.RECOVERY, d.offer(recovery).state)
    }
}
