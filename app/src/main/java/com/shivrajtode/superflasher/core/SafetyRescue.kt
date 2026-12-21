package com.shivrajtode.superflasher.core

import java.io.File
import java.security.MessageDigest

enum class CheckLevel { PASS, WARN, BLOCK }
data class SafetyCheck(val label: String, val detail: String, val level: CheckLevel)

object Safety {
    fun sha256(file: File, cancelled: () -> Boolean = { false }): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                if (cancelled()) throw IllegalStateException("Cancelled")
                val r = input.read(buf)
                if (r < 0) break
                digest.update(buf, 0, r)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Pure checklist evaluation. Nulls mean "could not determine" and become
     * warnings, never silent passes.
     */
    fun evaluate(
        action: String,
        file: File?,
        partition: String?,
        partitionSizeBytes: Long?,
        imageExpandedBytes: Long?,
        currentSlot: String?,
        deviceKindLabel: String?,
        batteryPercent: Int?,
        sha256: String?,
    ): List<SafetyCheck> {
        val checks = mutableListOf<SafetyCheck>()
        if (file != null) {
            when {
                !file.exists() -> checks += SafetyCheck("File", "${file.name} does not exist", CheckLevel.BLOCK)
                file.length() == 0L -> checks += SafetyCheck("File", "${file.name} is empty", CheckLevel.BLOCK)
                else -> checks += SafetyCheck(
                    "File",
                    "${file.name} · ${file.length()} bytes" +
                        (sha256?.let { "\nSHA-256 $it" } ?: ""),
                    CheckLevel.PASS,
                )
            }
        }
        if (partition != null) {
            checks += if (Partitions.isRisky(partition)) {
                SafetyCheck(
                    "Partition",
                    "'$partition' is a critical partition. Wrong image can hard-brick.",
                    CheckLevel.WARN,
                )
            } else {
                SafetyCheck("Partition", "'$partition'", CheckLevel.PASS)
            }
            if (partition.startsWith("vbmeta")) {
                checks += SafetyCheck(
                    "Verified boot",
                    "Flashing vbmeta changes verification. Anti-rollback: never flash vbmeta/boot from an older build than the device already runs.",
                    CheckLevel.WARN,
                )
            }
            if (imageExpandedBytes != null && partitionSizeBytes != null && partitionSizeBytes > 0) {
                checks += if (imageExpandedBytes > partitionSizeBytes) {
                    SafetyCheck(
                        "Size fit",
                        "Image $imageExpandedBytes B is larger than partition $partitionSizeBytes B",
                        CheckLevel.BLOCK,
                    )
                } else {
                    SafetyCheck(
                        "Size fit",
                        "Image $imageExpandedBytes B fits partition $partitionSizeBytes B",
                        CheckLevel.PASS,
                    )
                }
            } else if (imageExpandedBytes != null) {
                checks += SafetyCheck(
                    "Size fit",
                    "Partition size unknown (device did not report it). Image is $imageExpandedBytes B.",
                    CheckLevel.WARN,
                )
            }
        }
        checks += when {
            currentSlot.isNullOrBlank() -> SafetyCheck(
                "Slot", "Active slot unknown. On A/B devices check _a/_b before flashing slot partitions.",
                CheckLevel.WARN,
            )
            else -> SafetyCheck("Slot", "Active slot: $currentSlot", CheckLevel.PASS)
        }
        checks += when (deviceKindLabel) {
            null -> SafetyCheck("Device", "No device seen yet. It must appear before $action starts.", CheckLevel.WARN)
            else -> SafetyCheck("Device", "Target seen as $deviceKindLabel", CheckLevel.PASS)
        }
        checks += when {
            batteryPercent == null -> SafetyCheck(
                "Battery / cable",
                "Battery unknown. Keep target above 40% and do not touch the OTG cable during writes.",
                CheckLevel.WARN,
            )
            batteryPercent < 25 -> SafetyCheck(
                "Battery / cable", "Target battery $batteryPercent% is low. Charge first.", CheckLevel.WARN,
            )
            else -> SafetyCheck("Battery / cable", "Target battery $batteryPercent%. Do not unplug during writes.", CheckLevel.PASS)
        }
        return checks
    }

    fun blocked(checks: List<SafetyCheck>): Boolean = checks.any { it.level == CheckLevel.BLOCK }
}

/** Rescue Doctor verdicts in plain language. */
data class RescueVerdict(
    val state: String,
    val explanation: String,
    val steps: List<String>,
    val suggestedAction: String?, // home action id or null
)

object Rescue {
    fun verdict(kindLabel: String?, detail: String = ""): RescueVerdict = when (kindLabel) {
        null -> RescueVerdict(
            "No device connected",
            "Nothing is answering on USB. This is usually cable, OTG direction, or the target being fully off.",
            listOf(
                "Use a data OTG cable (not charge-only), plugged the right way round.",
                "Turn the target on, or hold Power + Volume Down for fastboot, Power + Volume Up for recovery.",
                "Unlock the target and enable USB debugging for ADB features.",
                "Tap Refresh status in the device card.",
            ),
            null,
        )
        "ADB device" -> RescueVerdict(
            if (detail.contains("recovery", true) || detail.contains("sideload", true)) {
                "Recovery / sideload"
            } else {
                "Normal ADB"
            },
            "The target is answering ADB. " +
                if (detail.contains("sideload", true)) {
                    "It is waiting for a sideload zip."
                } else {
                    "Files, install, console, logcat and reboot should work."
                },
            listOf(
                "If a popup is on the target, tap Allow USB debugging.",
                "For a ROM zip: Sideload ROM from Home.",
                "For flashing images: Reboot target > Bootloader, then Flash image.",
                "Black screen in recovery? Try Recovery fix.",
            ),
            "sideload",
        )
        "Fastboot device" -> RescueVerdict(
            if (detail.contains("userspace", true) || detail.contains("fastbootd", true)) {
                "Fastbootd (userspace)"
            } else {
                "Fastboot (bootloader)"
            },
            "The bootloader is answering. Flash, erase and GSI stages run from here. " +
                "Logical partitions (system/product) need fastbootd.",
            listOf(
                "Check slot and product in Console > fastboot getvar all.",
                "Flash boot/dtbo/vbmeta from Flash image.",
                "For GSI: GSI flash handles vbmeta -> fastbootd -> system stages.",
                "Stuck? Reboot target > System, or hold Power 10s.",
            ),
            "flash",
        )
        "MediaTek BROM mode" -> RescueVerdict(
            "MediaTek BROM",
            "The chip is in boot-ROM download mode. ADB/fastboot cannot talk to it and this app cannot flash BROM.",
            listOf(
                "Disconnect, then hold Power + Volume Up/Down to reach recovery or fastboot.",
                "If it only shows BROM, it needs a MediaTek BROM tool on a computer.",
                "Do not keep retrying flash/sideload here — they cannot work in BROM.",
            ),
            null,
        )
        "Qualcomm EDL mode" -> RescueVerdict(
            "Qualcomm EDL",
            "The chip is in emergency download mode. It needs a firehose programmer file; ADB/fastboot cannot talk to it.",
            listOf(
                "Try holding Power 10-15s to force reboot, then boot recovery/fastboot with keys.",
                "If it stays in EDL, it needs a Qualcomm EDL tool + correct firehose on a computer.",
                "Do not flash random images hoping EDL will accept them.",
            ),
            null,
        )
        else -> RescueVerdict(
            "Unknown / unauthorized USB device",
            "Something is on USB but it is not answering as ADB or fastboot. Often the RSA prompt was not accepted, or the target is in a vendor mode.",
            listOf(
                "Unlock the target and accept Allow USB debugging, then Refresh.",
                "Revoke USB debugging authorizations on the target and reconnect to get a fresh prompt.",
                "Try another cable/port and check the target screen for a mode menu.",
                "Boot fastboot (Power + Volume Down) if the system will not start.",
            ),
            null,
        )
    }
}
