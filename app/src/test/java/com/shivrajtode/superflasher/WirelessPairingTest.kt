package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.core.WirelessPairing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WirelessPairingTest {
    @Test fun qrPayloadFormat() {
        val q = WirelessPairing.newQrPairing()
        assertTrue(q.serviceName.startsWith("studio-"))
        assertEquals(17, q.serviceName.length)
        assertEquals(12, q.password.length)
        assertEquals("WIFI:T:ADB;S:${q.serviceName};P:${q.password};;", q.payload)
        // Single-use secrets: two generations differ.
        assertNotEquals(q.payload, WirelessPairing.newQrPairing().payload)
    }

    @Test fun pairingCodeValidation() {
        assertTrue(WirelessPairing.validPairingCode("123456"))
        assertFalse(WirelessPairing.validPairingCode("12345"))
        assertFalse(WirelessPairing.validPairingCode("1234567"))
        assertFalse(WirelessPairing.validPairingCode("12a456"))
        assertFalse(WirelessPairing.validPairingCode(""))
    }

    @Test fun parseMdnsServices() {
        val out = """
            List of discovered mdns services
            studio-AbCd1234ef  _adb-tls-pairing._tcp  192.168.174.179:40349
            adb-XYZ123         _adb-tls-connect._tcp  192.168.174.179:37123
            junk line
            other _http._tcp 192.168.1.2:80
        """.trimIndent()
        val services = WirelessPairing.parseMdnsServices(out)
        assertEquals(2, services.size)
        val pairing = WirelessPairing.pairingEndpoint(services, "studio-AbCd1234ef")
        assertEquals("192.168.174.179", pairing?.host)
        assertEquals(40349, pairing?.port)
        assertNull(WirelessPairing.pairingEndpoint(services, "studio-other"))
        val connect = WirelessPairing.connectEndpoint(services, "192.168.174.179")
        assertEquals(37123, connect?.port)
    }

    @Test fun pairAndConnectSuccessParsing() {
        assertTrue(WirelessPairing.pairSucceeded(
            "Successfully paired to 192.168.1.5:40349 [guid=adb-XYZ]"))
        assertFalse(WirelessPairing.pairSucceeded("Failed: Wrong password or connection was dropped."))
        assertTrue(WirelessPairing.connectSucceeded("connected to 192.168.1.5:37123"))
        assertTrue(WirelessPairing.connectSucceeded("already connected to 192.168.1.5:37123"))
        assertFalse(WirelessPairing.connectSucceeded(
            "failed to connect to '192.168.1.5:37123': Connection refused"))
        assertFalse(WirelessPairing.connectSucceeded("cannot connect to 192.168.1.5:37123"))
    }

    @Test fun friendlyErrors() {
        assertTrue(WirelessPairing.friendlyError("Failed: Wrong password")
            .contains("fresh code"))
        assertTrue(WirelessPairing.friendlyError("Connection refused")
            .contains("port changed"))
        assertTrue(WirelessPairing.friendlyError("").isNotBlank())
    }

    @Test fun pairedHostFromPairOutput() {
        // user vc42: code pairing succeeded for this exact phone; the
        // IP must be remembered + pre-filled for the connect step.
        assertEquals("192.168.174.172", WirelessPairing.pairedHost(
            "Successfully paired to 192.168.174.172:38119 [guid=adb-4f90e433-Dqi7IU]"))
        assertNull(WirelessPairing.pairedHost("Failed: Wrong password"))
        assertNull(WirelessPairing.pairedHost(""))
    }

    @Test fun connectedEndpointFromDevices() {
        val out = """
            List of devices attached
            192.168.174.172:37123 device product:tulip model:Redmi
            192.168.1.9:5555 offline
        """.trimIndent()
        assertEquals("192.168.174.172" to 37123,
            WirelessPairing.connectedEndpoint(out, "192.168.174.172"))
        // Offline device never counts as connected (panel stays hidden).
        assertNull(WirelessPairing.connectedEndpoint(out, "192.168.1.9"))
        assertNull(WirelessPairing.connectedEndpoint("List of devices attached\n"))
        assertNull(WirelessPairing.connectedEndpoint(
            "emulator-5554\tdevice", "192.168.174.172"))
    }

    @Test fun panelKeyCodes() {
        assertEquals(24, WirelessPairing.keyCode("volume_up"))
        assertEquals(25, WirelessPairing.keyCode("volume_down"))
        assertEquals(26, WirelessPairing.keyCode("power"))
        assertEquals(4, WirelessPairing.keyCode("back"))
        assertEquals(3, WirelessPairing.keyCode("home"))
        assertEquals(187, WirelessPairing.keyCode("recents"))
        assertNull(WirelessPairing.keyCode("nope"))
    }

    @Test fun mapPointLetterbox() {
        // 1080x2400 phone shown in 540x1200 view: exact fit.
        assertEquals(540 to 1200,
            WirelessPairing.mapPoint(270f, 600f, 540f, 1200f, 1080, 2400))
        // Wider view: picture centred, side bars are not touchable.
        assertEquals(540 to 1200,
            WirelessPairing.mapPoint(400f, 600f, 800f, 1200f, 1080, 2400))
        assertNull(WirelessPairing.mapPoint(10f, 600f, 800f, 1200f, 1080, 2400))
        assertNull(WirelessPairing.mapPoint(790f, 600f, 800f, 1200f, 1080, 2400))
        assertNull(WirelessPairing.mapPoint(0f, 0f, 0f, 0f, 1080, 2400))
    }
}

class WirelessVc45Test {
    @org.junit.Test fun gestures() {
        val wp = com.shivrajtode.superflasher.core.WirelessPairing
        org.junit.Assert.assertEquals(com.shivrajtode.superflasher.core.WirelessPairing.Gesture.TAP, wp.classifyGesture(120, 2f, 18f))
        org.junit.Assert.assertEquals(com.shivrajtode.superflasher.core.WirelessPairing.Gesture.LONG_PRESS, wp.classifyGesture(650, 2f, 18f))
        org.junit.Assert.assertEquals(com.shivrajtode.superflasher.core.WirelessPairing.Gesture.SWIPE, wp.classifyGesture(650, 200f, 18f))
        org.junit.Assert.assertEquals(com.shivrajtode.superflasher.core.WirelessPairing.Gesture.SWIPE, wp.classifyGesture(120, 200f, 18f))
    }
    @org.junit.Test fun streamSizeEven() {
        val wp = com.shivrajtode.superflasher.core.WirelessPairing
        org.junit.Assert.assertEquals(720 to 1600, wp.streamSize(1080, 2400))
        org.junit.Assert.assertEquals(720 to 1280, wp.streamSize(0, 0))
        org.junit.Assert.assertEquals(1080 to 2400, wp.parseWmSize("Physical size: 1080x2400"))
    }
    @org.junit.Test fun annexBSplit() {
        val wp = com.shivrajtode.superflasher.core.WirelessPairing
        val sps = byteArrayOf(0,0,0,1,0x67,1,2)
        val pps = byteArrayOf(0,0,1,0x68,3)
        val idr = byteArrayOf(0,0,0,1,0x65,9,9)
        val (nals, rest) = wp.splitAnnexB(sps+pps+idr)
        org.junit.Assert.assertEquals(2, nals.size)
        org.junit.Assert.assertEquals(7, wp.nalType(nals[0]))
        org.junit.Assert.assertEquals(8, wp.nalType(nals[1]))
        org.junit.Assert.assertTrue(rest.contentEquals(idr))
    }
    @org.junit.Test fun pairingForHost() {
        val wp = com.shivrajtode.superflasher.core.WirelessPairing
        val services = listOf(
            com.shivrajtode.superflasher.core.WirelessPairing.MdnsService("a", wp.PAIRING_SERVICE_TYPE, "10.0.0.5", 40001),
            com.shivrajtode.superflasher.core.WirelessPairing.MdnsService("b", wp.CONNECT_SERVICE_TYPE, "10.0.0.5", 37001))
        org.junit.Assert.assertEquals(40001, wp.pairingEndpointForHost(services, "10.0.0.5")?.port)
        org.junit.Assert.assertNull(wp.pairingEndpointForHost(services, "10.0.0.9"))
    }

    @org.junit.Test fun letterboxAspect() {
        val wp = com.shivrajtode.superflasher.core.WirelessPairing
        // Tall phone (Infinix ~1080x2460) in wide-ish fullscreen box:
        // height fills, width shrinks, centered — never stretched.
        val r = wp.letterboxRect(1080f, 1600f, 1080, 2460)!!
        org.junit.Assert.assertEquals(1600f, r[1], 0.1f)
        org.junit.Assert.assertEquals(1080f * 1600f / 2460f, r[0], 0.1f)
        org.junit.Assert.assertEquals((1080f - r[0]) / 2, r[2], 0.1f)
        org.junit.Assert.assertEquals(0f, r[3], 0.1f)
        // Aspect of shown rect == target aspect exactly.
        org.junit.Assert.assertEquals(1080f / 2460f, r[0] / r[1], 0.0001f)
        // Inline box wider than phone: width fills.
        val r2 = wp.letterboxRect(1000f, 520f, 1080, 2460)!!
        org.junit.Assert.assertEquals(520f, r2[1], 0.1f)
        org.junit.Assert.assertTrue(r2[0] < 1000f)
        org.junit.Assert.assertNull(wp.letterboxRect(0f, 100f, 1080, 2460))
        org.junit.Assert.assertNull(wp.letterboxRect(100f, 100f, 0, 0))
        // Touch mapping inside shown rect: center -> screen center,
        // corners -> corners, letterbox bar -> null.
        val c = wp.mapPoint(r[2] + r[0] / 2, r[1] / 2, 1080f, 1600f, 1080, 2460)!!
        org.junit.Assert.assertEquals(540, c.first)
        org.junit.Assert.assertEquals(1230, c.second)
        org.junit.Assert.assertNull(wp.mapPoint(5f, 800f, 1080f, 1600f, 1080, 2460))
    }
    @org.junit.Test fun qrEndpointToleranceAndNoWrongPhone() {
        val wp = com.shivrajtode.superflasher.core.WirelessPairing
        val services = listOf(
            com.shivrajtode.superflasher.core.WirelessPairing.MdnsService("studio-abc (2)", wp.PAIRING_SERVICE_TYPE, "10.0.0.5", 40001),
            com.shivrajtode.superflasher.core.WirelessPairing.MdnsService("adb-x", wp.CONNECT_SERVICE_TYPE, "10.0.0.9", 37001))
        org.junit.Assert.assertEquals(40001,
            wp.pairingEndpoint(services, "studio-abc")?.port)
        // Connect must never fall back to a different phone.
        org.junit.Assert.assertNull(wp.connectEndpoint(services, "10.0.0.5"))
        org.junit.Assert.assertEquals(37001,
            wp.connectEndpoint(services, "10.0.0.9")?.port)
    }
    @org.junit.Test fun lockParseAndBlackFrame() {
        val wp = com.shivrajtode.superflasher.core.WirelessPairing
        org.junit.Assert.assertEquals(true,
            wp.parseLocked("mShowingLockscreen=true isStatusBarKeyguard=true"))
        org.junit.Assert.assertEquals(false,
            wp.parseLocked("mShowingLockscreen=false"))
        org.junit.Assert.assertNull(wp.parseLocked("nothing useful"))
        // vc49 Infinix false positive: generic showing/keyguard words
        // on an unlocked phone must NOT read as locked.
        org.junit.Assert.assertEquals(false, wp.parseLocked(
            "KeyguardServiceDelegate, showing=false, inputRestricted=false, " +
            "occluded=false, secure=true, deviceHasKeyguard=true " +
            "mImeShowing=true mShowingLockscreen=false"))
        org.junit.Assert.assertNull(wp.parseLocked(
            "mImeShowing=true deviceHasKeyguard=true secure=true"))
        // Explicit not-showing beats stale trust deviceLocked.
        org.junit.Assert.assertEquals(false, wp.parseLocked(
            "mShowingLockscreen=false\ndeviceLocked=true"))
        org.junit.Assert.assertEquals(true, wp.parseLocked(
            "Current Trust Manager state:\n  deviceLocked=true"))
        org.junit.Assert.assertEquals(false, wp.parseLocked(
            "KeyguardServiceDelegate, showing=false, secure=true"))
        org.junit.Assert.assertEquals(192000, wp.AUDIO_BYTES_PER_SECOND)
        org.junit.Assert.assertTrue(wp.isBlackFrame(IntArray(64) { 0xFF000000.toInt() }))
        org.junit.Assert.assertFalse(wp.isBlackFrame(IntArray(64) { 0xFFFFFFFF.toInt() }))
        org.junit.Assert.assertFalse(wp.isBlackFrame(IntArray(0)))
    }

    @org.junit.Test fun vc50SearchNeverAsksQrAndPipDupGuards() {
        fun src(path: String): String {
            val a = java.io.File(path)
            if (a.exists()) return a.readText()
            val b = java.io.File(path.removePrefix("app/"))
            if (b.exists()) return b.readText()
            return java.io.File(path.removePrefix("../")).readText()
        }
        val ops = src("app/src/main/java/com/shivrajtode/superflasher/engine/Operations.kt")
        // Connect errors must never send user to QR scan.
        org.junit.Assert.assertFalse(ops.contains("pair again with the QR"))
        org.junit.Assert.assertFalse(ops.contains("with the QR code or the 6-digit"))
        val tools = src("app/src/main/java/com/shivrajtode/superflasher/ui/ToolsScreens.kt")
        // Inline code + Shizuku-style notification in search flow.
        org.junit.Assert.assertTrue(tools.contains("Pair and connect"))
        org.junit.Assert.assertTrue(tools.contains("Pair with notification (like Shizuku)"))
        val notif = src("app/src/main/java/com/shivrajtode/superflasher/ui/WirelessPairNotification.kt")
        org.junit.Assert.assertTrue(notif.contains("RemoteInput"))
        val audio = src("../server-src/com/shivrajtode/superflasher/server/AudioMain.java")
        org.junit.Assert.assertTrue(audio.contains("ROUTE_FLAG_LOOP_BACK_RENDER"))
        org.junit.Assert.assertTrue(audio.contains("REMOTE_SUBMIX"))
        val live = src("app/src/main/java/com/shivrajtode/superflasher/ui/WirelessLiveScreen.kt")
        org.junit.Assert.assertTrue(live.contains("CompactKey"))
        org.junit.Assert.assertTrue(live.contains("both phones together"))
        val manifest = src("app/src/main/AndroidManifest.xml")
        org.junit.Assert.assertTrue(manifest.contains("supportsPictureInPicture"))
        val main = src("app/src/main/java/com/shivrajtode/superflasher/MainActivity.kt")
        org.junit.Assert.assertTrue(main.contains("onUserLeaveHint"))
        org.junit.Assert.assertTrue(main.contains("enterPictureInPictureMode"))
    }
}
