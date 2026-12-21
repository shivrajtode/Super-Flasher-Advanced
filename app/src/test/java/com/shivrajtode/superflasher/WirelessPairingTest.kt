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
        // Shiva vc42: code pairing succeeded for this exact phone; the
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
}
