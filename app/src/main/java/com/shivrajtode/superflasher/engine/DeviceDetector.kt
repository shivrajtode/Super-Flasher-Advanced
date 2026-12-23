package com.shivrajtode.superflasher.engine

enum class DetectedState {
    NONE, ADB_DEVICE, RECOVERY, SIDELOAD, OFFLINE, UNAUTHORIZED,
    FASTBOOT, FASTBOOTD, BROM, EDL, UNKNOWN_USB,
}

data class DetectedDevice(
    val state: DetectedState,
    val serial: String? = null,
    val model: String? = null,
    val product: String? = null,
    val usbId: String? = null,
    val headline: String,
    val hint: String,
) {
    companion object {
        val NONE = DetectedDevice(
            state = DetectedState.NONE,
            headline = "No device detected",
            hint = "Connect a device with a USB data cable.",
        )
    }
}

object DeviceProbeParser {
    data class AdbEntry(
        val serial: String,
        val state: String,
        val model: String? = null,
        val product: String? = null,
    )

    data class UsbInfo(
        val id: String,
        val manufacturer: String,
        val product: String,
        val interfaces: List<String>,
    )

    fun parseAdbDevicesL(output: String): List<AdbEntry> {
        val states = setOf(
            "device", "recovery", "sideload", "offline", "unauthorized",
            "bootloader", "host", "connecting", "authorizing", "rescue", "unknown",
        )
        return output.lineSequence().mapNotNull { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("*") ||
                line.startsWith("List of devices attached") || line.startsWith("adb:")
            ) return@mapNotNull null

            val tokens = line.split(Regex("\\s+"))
            if (tokens.size < 2) return@mapNotNull null
            val state = if (tokens[1] == "no" && tokens.getOrNull(2) == "permissions") {
                "no permissions"
            } else {
                tokens[1].takeIf { it in states } ?: return@mapNotNull null
            }
            fun attribute(name: String): String? = tokens
                .firstOrNull { it.startsWith("$name:") }
                ?.substringAfter(':')?.replace('_', ' ')?.takeIf { it.isNotBlank() }

            AdbEntry(tokens[0], state, attribute("model"), attribute("product"))
        }.toList()
    }

    fun parseFastbootDevices(output: String): List<String> = output.lineSequence()
        .map { it.trim().split(Regex("\\s+")) }
        .filter { it.size == 2 && it[0].isNotEmpty() && it[1] == "fastboot" }
        .map { it[0] }
        .toList()

    fun parseUinfo(lines: List<String>): List<UsbInfo> {
        val devices = mutableListOf<UsbInfo>()
        var current: UsbInfo? = null
        for (raw in lines) {
            val line = raw.trim()
            when {
                line.startsWith("DEV|") -> {
                    current?.let { devices.add(it) }
                    val fields = line.split('|', limit = 5)
                    current = if (fields.size == 5 &&
                        Regex("[0-9a-fA-F]{4}:[0-9a-fA-F]{4}").matches(fields[2])
                    ) {
                        UsbInfo(fields[2].lowercase(), fields[3], fields[4], emptyList())
                    } else null
                }
                line.startsWith("IF|") -> {
                    val iface = line.substringAfter('|').trim().lowercase()
                    if (Regex("[0-9a-f]{2}/[0-9a-f]{2}/[0-9a-f]{2}").matches(iface)) {
                        current = current?.let { it.copy(interfaces = it.interfaces + iface) }
                    }
                }
            }
        }
        current?.let { devices.add(it) }
        return devices
    }

    fun classifyUsb(info: UsbInfo): DetectedState = when (info.id.lowercase()) {
        "0e8d:0003" -> DetectedState.BROM
        "05c6:9008" -> DetectedState.EDL
        // 18d1:4ee7 is recovery ADB sideload (minadbd), proven on tulip
        // in vc12. It must NEVER read as UNKNOWN just because one
        // `adb devices` probe came back empty (stale server on the port,
        // server still re-enumerating after a restart): that regression
        // made vc16 say "adb/fastboot is not answering" in sideload mode
        // and blocked the sideload flow.
        "18d1:4ee7" -> DetectedState.SIDELOAD
        "18d1:d001" -> DetectedState.FASTBOOT
        else -> DetectedState.UNKNOWN_USB
    }

    fun combine(
        adb: List<AdbEntry>,
        fastbootSerials: List<String>,
        fastbootd: Boolean?,
        usb: List<UsbInfo>,
    ): DetectedDevice {
        fastbootSerials.firstOrNull()?.let { serial ->
            return DetectedDevice(
                state = if (fastbootd == true) DetectedState.FASTBOOTD else DetectedState.FASTBOOT,
                serial = serial,
                headline = if (fastbootd == true) "Fastbootd" else "Fastboot device",
                hint = if (fastbootd == true) "Userspace fastboot is ready."
                else "The bootloader is ready for fastboot commands.",
            )
        }

        for (state in listOf("sideload", "recovery", "device", "unauthorized", "offline")) {
            val entry = adb.firstOrNull { it.state == state } ?: continue
            val detected = when (state) {
                "sideload" -> Triple(DetectedState.SIDELOAD, "Recovery sideload", "The device is ready to receive an update package.")
                "recovery" -> Triple(DetectedState.RECOVERY, "Recovery device", "The device is in recovery with ADB available.")
                "device" -> Triple(DetectedState.ADB_DEVICE, "ADB device", "USB debugging is connected and ready.")
                "unauthorized" -> Triple(DetectedState.UNAUTHORIZED, "Unauthorized device", "Unlock the device and allow the USB debugging prompt.")
                else -> Triple(DetectedState.OFFLINE, "Offline device", "Reconnect the USB cable and wait for the device to respond.")
            }
            return DetectedDevice(
                state = detected.first,
                serial = entry.serial,
                model = entry.model,
                product = entry.product,
                headline = detected.second,
                hint = detected.third,
            )
        }

        val info = usb.firstOrNull { classifyUsb(it) != DetectedState.UNKNOWN_USB }
        if (info != null) {
            val state = classifyUsb(info)
            val (headline, hint) = when (state) {
                DetectedState.BROM -> "MediaTek BROM" to "The device is in MediaTek boot ROM mode."
                DetectedState.EDL -> "Qualcomm EDL" to "The device is in emergency download mode."
                DetectedState.SIDELOAD -> "Recovery sideload" to
                    "The device is ready to receive an update package."
                DetectedState.FASTBOOT -> "Fastboot device" to
                    "The bootloader is ready for fastboot commands."
                else -> "Unknown USB device" to "Check the USB connection."
            }
            return DetectedDevice(
                state = state,
                product = info.product.takeIf { it.isNotBlank() },
                usbId = info.id,
                headline = headline,
                hint = hint,
            )
        }
        val unknown = usb.firstOrNull()
        val entry = adb.firstOrNull()
        if (unknown != null || entry != null) {
            return DetectedDevice(
                state = DetectedState.UNKNOWN_USB,
                serial = entry?.serial,
                model = entry?.model,
                product = entry?.product ?: unknown?.product?.takeIf { it.isNotBlank() },
                usbId = unknown?.id,
                headline = "Unknown USB device",
                hint = if (entry?.state == "no permissions") "Check USB access permissions and reconnect the device."
                else "Check the USB connection and select a supported device mode.",
            )
        }
        return DetectedDevice.NONE
    }

    fun parseProbeOutput(output: String): DetectedDevice {
        val sections = mutableMapOf<String, StringBuilder>()
        var section: String? = null
        for (line in output.lineSequence()) {
            val marker = line.trim()
            if (marker == "@@END") break
            if (marker in setOf("@@ADB", "@@FB", "@@FBU", "@@UINFO")) {
                section = marker
            } else {
                section?.let { sections.getOrPut(it) { StringBuilder() }.append(line).append('\n') }
            }
        }
        val userspace = Regex("\\bis-userspace\\s*:\\s*(yes|no)\\b", RegexOption.IGNORE_CASE)
            .find(sections["@@FBU"]?.toString().orEmpty())
            ?.groupValues?.get(1)?.equals("yes", ignoreCase = true)
        return combine(
            adb = parseAdbDevicesL(sections["@@ADB"]?.toString().orEmpty()),
            fastbootSerials = parseFastbootDevices(sections["@@FB"]?.toString().orEmpty()),
            fastbootd = userspace,
            usb = parseUinfo(sections["@@UINFO"]?.toString().orEmpty().lines()),
        )
    }
}

class DetectionDebouncer(private val required: Int = 2) {
    init {
        require(required > 0) { "required must be positive" }
    }

    var current: DetectedDevice = DetectedDevice.NONE
        private set
    private var pending: DetectedState = DetectedState.NONE
    private var count: Int = 0

    fun offer(next: DetectedDevice): DetectedDevice {
        if (next.state == current.state) {
            current = next
            pending = next.state
            count = 0
        } else {
            count = if (pending == next.state) count + 1 else 1
            pending = next.state
            // vc57: disappearing needs `required` polls (was required+1:
            // 3 polls x 3s = card showed connected ~5-9s after unplug,
            // user's report). Real unplug is instant via the USB detach
            // broadcast (forceNone); this is only the poll fallback, and
            // 2 consecutive empties still guards transient probe blanks.
            val needed = required
            if (count >= needed) {
                current = next
                count = 0
            }
        }
        return current
    }

    /** USB detach broadcast is authoritative: disconnect is instant. */
    fun forceNone(): DetectedDevice {
        current = DetectedDevice.NONE
        pending = DetectedState.NONE
        count = 0
        return current
    }
}

fun probeScript(adbPath: String, fastbootPath: String): String {
    fun quote(path: String): String = "'" + path.replace("'", "'\"'\"'") + "'"
    val adb = quote(adbPath)
    val fastboot = quote(fastbootPath)
    return """
        chmod 666 /dev/bus/usb/*/* 2>/dev/null
        echo @@ADB
        ADBOUT=${'$'}($adb devices -l 2>&1)
        echo "${'$'}ADBOUT"
        # Self-heal (vc17): recovery sideload USB (18d1:4ee7) present but
        # adb lists nothing = stale adb server on this port (e.g. left by
        # another uid/mode) or a server still re-enumerating after a
        # restart. Restart it once, exactly like the vc12-proven path,
        # and probe again. Only in this broken state, never mid-transfer
        # (polling pauses during jobs; the job thread owns the link).
        if ! printf '%s\n' "${'$'}ADBOUT" | grep -qE '[[:space:]](device|recovery|sideload|offline|unauthorized)([[:space:]]|${'$'})'; then
            for dev in /sys/bus/usb/devices/*; do
                [ "${'$'}(cat "${'$'}dev/idVendor" 2>/dev/null)" = 18d1 ] || continue
                [ "${'$'}(cat "${'$'}dev/idProduct" 2>/dev/null)" = 4ee7 ] || continue
                $adb kill-server 2>/dev/null
                sleep 1
                chmod 666 /dev/bus/usb/*/* 2>/dev/null
                $adb devices -l 2>&1
                break
            done
        fi
        echo @@FB
        FBOUT=${'$'}($fastboot devices 2>&1)
        echo "${'$'}FBOUT"
        if printf '%s\n' "${'$'}FBOUT" | grep -qE '[[:space:]]fastboot[[:space:]]*${'$'}'; then
            echo @@FBU
            timeout 8 $fastboot getvar is-userspace 2>&1
        fi
        echo @@UINFO
        for dev in /sys/bus/usb/devices/*; do
            [ -r "${'$'}dev/idVendor" ] && [ -r "${'$'}dev/idProduct" ] || continue
            vid=${'$'}(cat "${'$'}dev/idVendor" 2>/dev/null)
            pid=${'$'}(cat "${'$'}dev/idProduct" 2>/dev/null)
            [ "${'$'}vid" = 1d6b ] && continue
            bus=${'$'}(cat "${'$'}dev/busnum" 2>/dev/null)
            mfr=${'$'}(cat "${'$'}dev/manufacturer" 2>/dev/null)
            product=${'$'}(cat "${'$'}dev/product" 2>/dev/null)
            printf 'DEV|%s|%s:%s|%s|%s\n' "${'$'}bus" "${'$'}vid" "${'$'}pid" "${'$'}mfr" "${'$'}product"
            for iface in "${'$'}dev":*; do
                [ -r "${'$'}iface/bInterfaceClass" ] || continue
                cls=${'$'}(cat "${'$'}iface/bInterfaceClass" 2>/dev/null)
                sub=${'$'}(cat "${'$'}iface/bInterfaceSubClass" 2>/dev/null)
                proto=${'$'}(cat "${'$'}iface/bInterfaceProtocol" 2>/dev/null)
                printf 'IF|%s/%s/%s\n' "${'$'}cls" "${'$'}sub" "${'$'}proto"
            done
        done
        echo @@END
    """.trimIndent()
}
