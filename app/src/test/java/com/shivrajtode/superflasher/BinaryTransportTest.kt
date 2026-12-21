package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.engine.BinaryOutputParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Only pure output parsing is covered here; privileged execution needs real devices. */
class BinaryTransportTest {
    @Test fun parseAdbDevicesSkipsHeadersAndDaemonMessages() {
        val output = """
            * daemon not running; starting now at tcp:5039
            * daemon started successfully
            List of devices attached

            usb-device device product:example model:example
            usb-locked unauthorized
            usb-offline offline
            usb-sideload sideload
        """.trimIndent()
        assertEquals(listOf(
            "usb-device" to "device",
            "usb-locked" to "unauthorized",
            "usb-offline" to "offline",
            "usb-sideload" to "sideload",
        ), BinaryOutputParser.parseAdbDevices(output))
    }

    @Test fun parseAdbDevicesAcceptsTabsAndFastbootStates() {
        assertEquals(listOf(
            "a" to "device", "b" to "recovery", "c" to "fastboot", "d" to "bootloader",
        ), BinaryOutputParser.parseAdbDevices("a\tdevice\nb\trecovery\nc\tfastboot\nd\tbootloader"))
    }

    @Test fun parseAdbDevicesAcceptsEmptyOutput() {
        assertTrue(BinaryOutputParser.parseAdbDevices("").isEmpty())
        assertTrue(BinaryOutputParser.parseAdbDevices("\n  \n").isEmpty())
    }

    @Test fun sideloadPercentReadsServingAndPlainProgress() {
        assertEquals(47, BinaryOutputParser.sideloadPercent("serving: rom.zip (~47%)"))
        assertEquals(47, BinaryOutputParser.sideloadPercent(" 47%"))
        assertEquals(100, BinaryOutputParser.sideloadPercent("(~100%)"))
        assertNull(BinaryOutputParser.sideloadPercent("Total xfer: 1.00x"))
        assertNull(BinaryOutputParser.sideloadPercent("plain text"))
    }

    @Test fun sideloadPercentClampsOutsideTheProgressRange() {
        assertEquals(0, BinaryOutputParser.sideloadPercent("-5%"))
        assertEquals(100, BinaryOutputParser.sideloadPercent("150%"))
        assertEquals(100, BinaryOutputParser.sideloadPercent("999999999999999999999999%"))
    }

    @Test fun installResultRecognizesSuccess() {
        val result = BinaryOutputParser.installResult("Performing Streamed Install\nSuccess")
        assertTrue(result.success)
        assertEquals("", result.reason)
    }

    @Test fun installResultReportsBracketedFailure() {
        val result = BinaryOutputParser.installResult("Failure [INSTALL_FAILED_VERSION_DOWNGRADE]")
        assertFalse(result.success)
        assertTrue(result.reason.contains("INSTALL_FAILED_VERSION_DOWNGRADE"))
    }

    @Test fun installResultReportsAdbFailure() {
        val result = BinaryOutputParser.installResult(
            "adb: failed to install x.apk: Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]",
        )
        assertFalse(result.success)
        assertTrue(result.reason.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE"))
    }

    @Test fun installResultReportsBareCodesAndOtherErrors() {
        val bare = BinaryOutputParser.installResult("INSTALL_FAILED_INVALID_APK: bad package")
        assertFalse(bare.success)
        assertTrue(bare.reason.contains("INSTALL_FAILED_INVALID_APK"))
        val error = BinaryOutputParser.installResult("adb: error: no devices/emulators found")
        assertFalse(error.success)
        assertTrue(error.reason.contains("no devices/emulators found"))
        assertFalse(BinaryOutputParser.installResult("").success)
    }

    @Test fun fastbootOkRecognizesSuccessfulTransfer() {
        assertTrue(BinaryOutputParser.fastbootOk(
            "Sending 'boot' (123 KB) OKAY [ 0.1s]\nFinished. Total time: 0.2s",
        ))
        assertTrue(BinaryOutputParser.fastbootOk("Finished. Total time: 0.2s"))
    }

    @Test fun fastbootOkRejectsFailuresEvenAfterEarlierSuccess() {
        assertFalse(BinaryOutputParser.fastbootOk("FAILED (remote: '...')"))
        assertFalse(BinaryOutputParser.fastbootOk("error: no devices/emulators found"))
        assertFalse(BinaryOutputParser.fastbootOk("OKAY\nFAILURE"))
        assertFalse(BinaryOutputParser.fastbootOk("Finished. Total time: 0.2s\nError: failed"))
        assertFalse(BinaryOutputParser.fastbootOk(""))
    }

    @Test fun shellQuoteHandlesSpacesQuotesAndEmptyStrings() {
        assertEquals("'plain'", BinaryOutputParser.shellQuote("plain"))
        assertEquals("'with space'", BinaryOutputParser.shellQuote("with space"))
        assertEquals("'it'\\''s'", BinaryOutputParser.shellQuote("it's"))
        assertEquals("''", BinaryOutputParser.shellQuote(""))
    }
}
