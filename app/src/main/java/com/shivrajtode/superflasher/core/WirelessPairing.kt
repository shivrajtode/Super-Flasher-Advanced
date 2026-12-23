package com.shivrajtode.superflasher.core

import java.security.SecureRandom

/**
 * Android 11+ Wireless debugging pairing (pure logic, unit-tested).
 *
 * Research summary (AOSP / Android Studio flow):
 * - The connect port speaks TLS: a plain ADB CNXN gets an STLS packet
 *   (0x534c5453) back, which is exactly the vc41 failure user hit.
 * - Pairing is SPAKE2 over TLS, done by the official adb binary
 *   (`adb pair host:pairingPort code`); it exchanges the host RSA key
 *   and a TLS client certificate, persisted under $HOME/.android in
 *   the wireless adb home, so later `adb connect` needs no pairing.
 * - QR flow direction: the HOST (this app) shows the QR, the TARGET
 *   scans it (Developer options > Wireless debugging > Pair device
 *   with QR code). Payload: WIFI:T:ADB;S:<service>;P:<password>;;
 *   After scanning, the target advertises an _adb-tls-pairing._tcp
 *   mDNS service with instance name <service>; the host discovers it
 *   and runs `adb pair ip:port <password>`.
 * - After pairing, the target's _adb-tls-connect._tcp mDNS service
 *   (different port) is used for `adb connect`.
 */
object WirelessPairing {
    const val PAIRING_SERVICE_TYPE = "_adb-tls-pairing._tcp"
    const val CONNECT_SERVICE_TYPE = "_adb-tls-connect._tcp"

    data class QrPairing(val serviceName: String, val password: String) {
        val payload: String get() = "WIFI:T:ADB;S:$serviceName;P:$password;;"
    }

    data class MdnsService(val name: String, val type: String, val host: String, val port: Int)

    private const val ALPHANUM =
        "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"

    /** Fresh single-use QR credentials, Android Studio style. */
    fun newQrPairing(random: SecureRandom = SecureRandom()): QrPairing {
        fun token(len: Int) = buildString {
            repeat(len) { append(ALPHANUM[random.nextInt(ALPHANUM.length)]) }
        }
        // "studio-" prefix is the convention target parsers expect to
        // see echoed as the mDNS instance name; suffix stays short so
        // the QR stays easy to scan on low-end cameras.
        return QrPairing("studio-" + token(10), token(12))
    }

    /** 6-digit pairing code shown on the target. */
    fun validPairingCode(code: String): Boolean =
        code.length == 6 && code.all { it.isDigit() }

    fun validHost(host: String): Boolean =
        host.isNotBlank() && host.none { it.isWhitespace() } &&
            host.all { it.isLetterOrDigit() || it in ".-_:" }

    fun validPort(port: Int): Boolean = port in 1..65535

    /**
     * Parse `adb mdns services` output:
     *   List of discovered mdns services
     *   studio-AbCd1234  _adb-tls-pairing._tcp  192.168.1.5:40349
     *   adb-XYZ          _adb-tls-connect._tcp  192.168.1.5:37123
     */
    fun parseMdnsServices(output: String): List<MdnsService> =
        output.lineSequence().mapNotNull { raw ->
            val parts = raw.trim().split(Regex("\\s+"))
            if (parts.size < 3) return@mapNotNull null
            val type = parts[1]
            if (!type.startsWith("_adb")) return@mapNotNull null
            val endpoint = parts[2]
            val host = endpoint.substringBeforeLast(':', "")
            val port = endpoint.substringAfterLast(':', "").toIntOrNull()
                ?: return@mapNotNull null
            if (host.isBlank() || !validPort(port)) return@mapNotNull null
            MdnsService(parts[0], type, host, port)
        }.toList()

    fun pairingEndpoint(services: List<MdnsService>, serviceName: String): MdnsService? =
        services.firstOrNull {
            it.type == PAIRING_SERVICE_TYPE &&
                (it.name == serviceName || it.name.startsWith("$serviceName "))
        }

    /** Connect endpoint for the same target IP after pairing. */
    fun connectEndpoint(services: List<MdnsService>, host: String): MdnsService? =
        services.firstOrNull {
            it.type == CONNECT_SERVICE_TYPE && it.host == host
        }

    /** `adb pair` success line: "Successfully paired to 192.168.1.5:40349 [guid=...]" */
    fun pairSucceeded(output: String): Boolean =
        output.contains("Successfully paired", ignoreCase = true)

    /** `adb connect` success (also "already connected to ..."). */
    fun connectSucceeded(output: String): Boolean {
        val o = output.lowercase()
        return ("connected to" in o || "already connected" in o) &&
            "failed" !in o && "cannot connect" !in o && "unable to connect" !in o
    }

    /** Easy-English hint for common pairing/connect failures. */
    fun friendlyError(output: String): String {
        val o = output.lowercase()
        return when {
            "wrong password" in o || "failed to pair" in o || "pairing failed" in o ->
                "Pairing failed. The code may be wrong or expired. On the target, " +
                    "open Wireless debugging > Pair device with pairing code again " +
                    "for a fresh code and port, then retry quickly."
            "connection refused" in o ->
                "Connection refused. The port changed or Wireless debugging " +
                    "turned off. Check the target screen for the current IP and port."
            "no route" in o || "timed out" in o || "timeout" in o ->
                "Could not reach the target. Both phones must be on the same " +
                    "Wi-Fi, with no VPN or hotspot isolation between them."
            "mdns" in o && ("not supported" in o || "disabled" in o) ->
                "mDNS discovery is not available here. Use Pair with code instead."
            else -> output.trim().take(400).ifBlank { "Wireless ADB failed." }
        }
    }

    /** Host IP from "Successfully paired to 192.168.1.5:40349 [guid=...]". */
    fun pairedHost(output: String): String? =
        Regex("""Successfully paired to\s+(\S+):(\d+)""", RegexOption.IGNORE_CASE)
            .find(output)?.groupValues?.get(1)?.takeIf { validHost(it) }

    /** Endpoint "host:port" that `adb devices` shows as state "device". */
    fun connectedEndpoint(devicesOutput: String, host: String? = null): Pair<String, Int>? {
        for (raw in devicesOutput.lineSequence()) {
            val parts = raw.trim().split(Regex("\\s+"))
            if (parts.size < 2 || parts[1] != "device") continue
            val h = parts[0].substringBeforeLast(':', "")
            val port = parts[0].substringAfterLast(':', "").toIntOrNull() ?: continue
            if (!validHost(h) || !validPort(port)) continue
            if (host == null || h == host) return h to port
        }
        return null
    }

    /** Easy panel buttons -> Android key codes (input keyevent). */
    val PANEL_KEYS: Map<String, Int> = linkedMapOf(
        "volume_up" to 24, "volume_down" to 25, "power" to 26,
        "back" to 4, "home" to 3, "recents" to 187, "menu" to 82,
    )

    fun keyCode(name: String): Int? = PANEL_KEYS[name]

    /**
     * Map a tap on the shown picture to real phone screen pixels.
     * Returns null for taps outside the picture (letterbox area).
     */
    enum class Gesture { TAP, SWIPE, LONG_PRESS, NONE }
    /** One classifier so tap/swipe/long-press never fight each other. */
    fun classifyGesture(durationMs: Long, distancePx: Float, slopPx: Float,
                        longPressMs: Long = 500): Gesture = when {
        distancePx > slopPx -> Gesture.SWIPE
        durationMs >= longPressMs -> Gesture.LONG_PRESS
        durationMs >= 0 -> Gesture.TAP
        else -> Gesture.NONE
    }
    /** Pairing endpoint for same host (no-QR code flow), else any. */
    fun pairingEndpointForHost(services: List<MdnsService>, host: String): MdnsService? =
        services.firstOrNull { it.type == PAIRING_SERVICE_TYPE && it.host == host }
    /** Even dimensions (H.264 requirement), max width, keep aspect. */
    fun streamSize(screenW: Int, screenH: Int, maxW: Int = 720): Pair<Int,Int> {
        if (screenW<=0||screenH<=0) return 720 to 1280
        val w=minOf(screenW,maxW); val h=(screenH.toFloat()*w/screenW).toInt()
        fun even(v:Int)= (v/2*2).coerceAtLeast(2)
        return even(w) to even(h)
    }
    fun parseWmSize(output:String): Pair<Int,Int>? {
        val m=Regex("""(\d+)x(\d+)""").findAll(output).lastOrNull() ?: return null
        val w=m.groupValues[1].toIntOrNull()?:return null
        val h=m.groupValues[2].toIntOrNull()?:return null
        return if(w>0&&h>0) w to h else null
    }
    /** Split Annex-B H.264 stream chunk; returns complete NALs + leftover. */
    fun splitAnnexB(data: ByteArray): Pair<List<ByteArray>, ByteArray> {
        val starts=mutableListOf<Int>()
        var i=0
        while(i+3<data.size){
            if(data[i]==0.toByte()&&data[i+1]==0.toByte()&&data[i+2]==0.toByte()&&data[i+3]==1.toByte()){starts+=i;i+=4}
            else if(data[i]==0.toByte()&&data[i+1]==0.toByte()&&data[i+2]==1.toByte()){starts+=i;i+=3}
            else i++
        }
        if(starts.size<2) return emptyList<ByteArray>() to data
        val nals=(0 until starts.size-1).map{data.copyOfRange(starts[it],starts[it+1])}
        return nals to data.copyOfRange(starts.last(),data.size)
    }
    fun nalType(nal: ByteArray): Int {
        var i=0; while(i<nal.size&&nal[i]==0.toByte())i++
        if(i<nal.size&&nal[i]==1.toByte())i++
        return if(i<nal.size) nal[i].toInt() and 0x1F else -1
    }
    /** Displayed rect (w,h,left,top) preserving target aspect inside a box. */
    fun letterboxRect(boxW: Float, boxH: Float, screenW: Int, screenH: Int):
            FloatArray? {
        if (boxW <= 0 || boxH <= 0 || screenW <= 0 || screenH <= 0) return null
        val scale = minOf(boxW / screenW, boxH / screenH)
        val w = screenW * scale; val h = screenH * scale
        return floatArrayOf(w, h, (boxW - w) / 2f, (boxH - h) / 2f)
    }
    /**
     * Lock state from `dumpsys window policy` / `dumpsys trust`.
     * Secure lockscreen (pattern/PIN/password) windows are FLAG_SECURE:
     * Android blacks them out of screencap/screenrecord/scrcpy alike —
     * no adb trick can capture the pattern screen. Best possible is
     * detect, wake, swipe to the pattern, tell the user honestly, and
     * resume by itself after unlock.
     */
    fun parseLocked(output: String): Boolean? {
        // vc49 false-positive fix: vc48 matched generic "showing=true"
        // anywhere near the word "keyguard" — every dumpsys contains
        // both (e.g. KeyguardServiceDelegate lines, mImeShowing=true),
        // so the red locked banner showed on an unlocked phone.
        // Only exact, named keyguard fields count, in priority order;
        // an explicit window-policy "not showing" beats a stale
        // trust deviceLocked line.
        val o = output.lowercase()
        fun field(name: String): Boolean? =
            Regex("(?:^|[\\s,])" + name + "=(true|false)")
                .find(o)?.groupValues?.get(1)?.toBoolean()
        field("mshowinglockscreen")?.let { return it }
        field("isstatusbarkeyguard")?.let { return it }
        // KeyguardServiceDelegate segment: "KeyguardServiceDelegate,
        // showing=false, inputRestricted=false, occluded=false..."
        val delegate = o.substringAfter("keyguardservicedelegate", "")
        if (delegate.isNotEmpty()) {
            Regex("showing=(true|false)").find(delegate.take(200))
                ?.groupValues?.get(1)?.toBoolean()?.let { return it }
        }
        // dumpsys trust: only a line that IS the deviceLocked field.
        for (line in o.lineSequence()) {
            val t = line.trim()
            if (t.startsWith("devicelocked="))
                return t.substringAfter('=').trim().startsWith("true")
        }
        return null
    }
    /** Audio stream constants: raw PCM from the pushed server. */
    const val AUDIO_RATE = 48000
    const val AUDIO_CHANNELS = 2
    const val AUDIO_BYTES_PER_SECOND = AUDIO_RATE * AUDIO_CHANNELS * 2
    /** True if sampled pixels are (nearly) all black = secure/black frame. */
    fun isBlackFrame(pixels: IntArray): Boolean {
        if (pixels.isEmpty()) return false
        var black = 0
        for (px in pixels) {
            val r = (px shr 16) and 0xFF; val g = (px shr 8) and 0xFF
            val b = px and 0xFF
            if (r < 16 && g < 16 && b < 16) black++
        }
        return black.toFloat() / pixels.size > 0.98f
    }
    fun mapPoint(
        tapX: Float, tapY: Float, viewW: Float, viewH: Float,
        screenW: Int, screenH: Int,
    ): Pair<Int, Int>? {
        if (viewW <= 0 || viewH <= 0 || screenW <= 0 || screenH <= 0) return null
        val scale = minOf(viewW / screenW, viewH / screenH)
        val shownW = screenW * scale
        val shownH = screenH * scale
        val left = (viewW - shownW) / 2f
        val top = (viewH - shownH) / 2f
        val x = (tapX - left) / scale
        val y = (tapY - top) / scale
        if (x < 0 || y < 0 || x > screenW || y > screenH) return null
        return x.toInt().coerceIn(0, screenW - 1) to y.toInt().coerceIn(0, screenH - 1)
    }
}
