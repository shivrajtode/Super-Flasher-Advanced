package com.shivrajtode.superflasher.core

/** What the target device currently looks like to the app. */
enum class DevicePresence { NONE, ADB, FASTBOOT, SIDELOAD, BROM, EDL, UNKNOWN, WIRELESS_ADB }

/** Presence from the rebuilt detector state (binary probe in Root/Shizuku). */
fun presenceOfDetected(stateName: String, wirelessConnected: Boolean): DevicePresence = when (stateName) {
    "ADB_DEVICE", "RECOVERY" -> DevicePresence.ADB
    "FASTBOOT", "FASTBOOTD" -> DevicePresence.FASTBOOT
    "SIDELOAD" -> DevicePresence.SIDELOAD
    "BROM" -> DevicePresence.BROM
    "EDL" -> DevicePresence.EDL
    "NONE" -> if (wirelessConnected) DevicePresence.WIRELESS_ADB else DevicePresence.NONE
    else -> DevicePresence.UNKNOWN
}

fun presenceOf(kindLabel: String?, wirelessConnected: Boolean): DevicePresence = when {
    kindLabel == "ADB device" -> DevicePresence.ADB
    kindLabel == "Fastboot device" -> DevicePresence.FASTBOOT
    kindLabel == "Recovery sideload" -> DevicePresence.SIDELOAD
    kindLabel == "MediaTek BROM mode" -> DevicePresence.BROM
    kindLabel == "Qualcomm EDL mode" -> DevicePresence.EDL
    kindLabel != null -> DevicePresence.UNKNOWN
    wirelessConnected -> DevicePresence.WIRELESS_ADB
    else -> DevicePresence.NONE
}

sealed interface GateResult {
    data object Allowed : GateResult
    data class Blocked(val title: String, val guidance: String) : GateResult
}

/**
 * Device gating for Home actions. A new user tapping an option with no
 * target connected (or the wrong mode) gets plain guidance, never the
 * full dialog and never a crash. Local-file tools always work.
 */
object ActionGate {
    /** Actions that work with no device at all (local files / diagnosis). */
    val LOCAL = setOf("rescue", "wireless", "payload", "backups", "storage", "remote", "patch")

    private fun needsAdb(id: String) = id in setOf(
        "sideload", "install", "recoveryfix", "apps", "logcat",
    )

    private fun needsFastboot(id: String) = id in setOf("flash", "gsi", "erase")

    fun check(actionId: String, presence: DevicePresence): GateResult {
        val id = actionId.removePrefix("tool:")
        if (id in LOCAL) return GateResult.Allowed

        if (presence == DevicePresence.NONE || presence == DevicePresence.UNKNOWN) {
            return GateResult.Blocked(
                "Connect the target phone first",
                "Plug the target phone into this phone with an OTG cable.\n\n" +
                    "• For Sideload / Install / Apps / Logcat: turn on USB debugging " +
                    "on the target (or open Recovery > Apply update > ADB sideload).\n" +
                    "• For Flash / GSI / Erase: boot the target into fastboot " +
                    "(usually Power + Volume Down).\n\n" +
                    "Then tap Refresh status on the device card above.",
            )
        }
        if (presence == DevicePresence.BROM || presence == DevicePresence.EDL) {
            return GateResult.Blocked(
                "This mode needs a different tool",
                "The target is in ${if (presence == DevicePresence.BROM) "MediaTek BROM" else "Qualcomm EDL"} mode. " +
                    "Super Flasher Advanced cannot flash in this mode. " +
                    "Boot the target normally, into Recovery, or into fastboot, then try again. " +
                    "Rescue Doctor can explain the state.",
            )
        }

        if (presence == DevicePresence.SIDELOAD && id != "sideload") {
            return GateResult.Blocked(
                "Target is in recovery sideload mode",
                "In sideload mode the target only accepts a ROM zip. " +
                    "Use Sideload ROM, or reboot the target normally / into fastboot for other options.",
            )
        }
        return when {
            needsFastboot(id) && presence != DevicePresence.FASTBOOT -> GateResult.Blocked(
                "Target must be in fastboot mode",
                "This option flashes partitions, so the target must be in fastboot " +
                    "(bootloader) mode.\n\nReboot the target with Power + Volume Down, " +
                    "or use Reboot target > Bootloader while it is connected, then tap Refresh status.",
            )
            id == "sideload" && presence == DevicePresence.WIRELESS_ADB -> GateResult.Blocked(
                "Sideload needs a USB cable",
                "Wireless connection cannot sideload a ROM. Connect the target with an " +
                    "OTG cable, open Recovery > Apply update > ADB sideload on it, then try again.",
            )
            needsAdb(id) && presence == DevicePresence.FASTBOOT -> GateResult.Blocked(
                "Target is in fastboot mode",
                "This option needs the target booted normally with USB debugging on " +
                    "(for Sideload: Recovery > Apply update > ADB sideload).\n\n" +
                    "Reboot the target to system or recovery, then tap Refresh status.",
            )
            id == "reboot" -> GateResult.Allowed // works from ADB, fastboot, wireless
            id == "partitions" -> GateResult.Allowed // ADB, fastboot or wireless
            else -> GateResult.Allowed
        }
    }
}

/** Back-press behaviour: never close the app on a single back. */
object BackLogic {
    enum class Outcome { CLOSE_SUBSCREEN, GO_HOME_TAB, SHOW_EXIT_TOAST, EXIT }

    /**
     * @param subScreenOpen a tool/about/setup screen is open
     * @param tab current bottom tab (0 = Home)
     * @param lastBackAtMs previous back press on Home, 0 if none
     * @param nowMs current time
     */
    fun decide(subScreenOpen: Boolean, tab: Int, lastBackAtMs: Long, nowMs: Long): Outcome = when {
        subScreenOpen -> Outcome.CLOSE_SUBSCREEN
        tab != 0 -> Outcome.GO_HOME_TAB
        lastBackAtMs > 0 && nowMs - lastBackAtMs in 1..2000 -> Outcome.EXIT
        else -> Outcome.SHOW_EXIT_TOAST
    }
}

/** Bottom-bar lens geometry (pure, unit-tested). */
object NavGeometry {
    fun segmentWidth(totalWidthPx: Float, tabCount: Int): Float =
        if (tabCount <= 0) 0f else totalWidthPx / tabCount

    /** Pill is inset inside its segment so it never overlaps neighbours. */
    fun pillWidth(totalWidthPx: Float, tabCount: Int, insetPx: Float): Float =
        (segmentWidth(totalWidthPx, tabCount) - insetPx * 2).coerceAtLeast(0f)

    fun pillX(index: Float, totalWidthPx: Float, tabCount: Int, insetPx: Float): Float {
        val seg = segmentWidth(totalWidthPx, tabCount)
        val maxIndex = (tabCount - 1).coerceAtLeast(0).toFloat()
        return index.coerceIn(0f, maxIndex) * seg + insetPx
    }

    fun indexAt(xPx: Float, totalWidthPx: Float, tabCount: Int): Int {
        val seg = segmentWidth(totalWidthPx, tabCount)
        if (seg <= 0f) return 0
        return (xPx / seg).toInt().coerceIn(0, (tabCount - 1).coerceAtLeast(0))
    }
}

/**
 * vc34: target screens (App Manager / Partitions) must not spin a
 * loader or attempt a listing when no usable device is connected —
 * the underlying calls wait ~30s for a device that is not there.
 * They show a plain "No device connected" state instead and only
 * load once the detector (or wireless ADB) says a device is usable.
 */
object TargetScreenGate {
    const val DETECT_TIMEOUT_MS = 15_000L
    const val LOAD_TIMEOUT_MS = 90_000L

    /** App Manager needs a booted ADB target (USB or wireless). */
    fun canListApps(stateName: String?, wirelessConnected: Boolean): Boolean =
        stateName == "ADB_DEVICE" || wirelessConnected

    /** Partitions read over ADB (booted/recovery) or fastboot. */
    fun canReadPartitions(stateName: String?, wirelessConnected: Boolean): Boolean =
        stateName in setOf("ADB_DEVICE", "RECOVERY", "FASTBOOT", "FASTBOOTD") ||
            wirelessConnected

    fun isNoDevice(stateName: String?, wirelessConnected: Boolean): Boolean =
        !wirelessConnected && (stateName == null || stateName == "NONE")
}
