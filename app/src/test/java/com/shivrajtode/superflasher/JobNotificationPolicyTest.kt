package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.core.JobChipPolicy
import com.shivrajtode.superflasher.core.JobNotificationPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** the user's rule: wavy notification ONLY for sideload + push/install APK. */
class JobNotificationPolicyTest {
    @Test fun wavyOnlySideloadPushInstall() {
        assertTrue(JobNotificationPolicy.isWavyTitle("Sideload OXYGEN_OS_11.zip"))
        assertTrue(JobNotificationPolicy.isWavyTitle("Sideload"))
        assertTrue(JobNotificationPolicy.isWavyTitle("Install AppBackup.apk"))
        assertTrue(JobNotificationPolicy.isWavyTitle("Install WhatsApp"))
        assertTrue(JobNotificationPolicy.isWavyTitle("Push rom.zip"))
        assertFalse(JobNotificationPolicy.isWavyTitle("Fix connection"))
        assertFalse(JobNotificationPolicy.isWavyTitle("Flash boot"))
        assertFalse(JobNotificationPolicy.isWavyTitle("GSI flash (dirty)"))
        assertFalse(JobNotificationPolicy.isWavyTitle("Erase userdata"))
        assertFalse(JobNotificationPolicy.isWavyTitle("Reboot to recovery"))
        assertFalse(JobNotificationPolicy.isWavyTitle("Copy boot.img to this device"))
        assertFalse(JobNotificationPolicy.isWavyTitle("Doctor"))
        assertFalse(JobNotificationPolicy.isWavyTitle("Console: adb devices"))
        assertFalse(JobNotificationPolicy.isWavyTitle("Permissions x → 755"))
    }

    @Test fun deviceChipOnlyForDeviceJobs() {
        // Device jobs: chip shows.
        for (title in listOf(
            "Sideload OXYGEN_OS_11.zip", "Flash boot", "GSI flash (dirty)",
            "Erase userdata", "Install AppBackup.apk", "Reboot to recovery",
            "Recovery fix", "Fix connection", "Push rom.zip",
            "Copy boot.img to this device", "Permissions x \u2192 755",
            "Console: adb devices", "Doctor", "Wireless ADB connect",
            "Extract APK com.example.app", "Uninstall com.example.app",
            "Target screenshot", "Backup boot/dtbo/vbmeta", "Restore boot",
            "Delete old.zip on target", "Rename old.zip",
        )) assertTrue(title, JobChipPolicy.showsDeviceChip(title))
        // Local jobs: no chip (payload extract hardware-pass screenshot
        // showed "No device detected" over the extract popup).
        for (title in listOf(
            "Extract 3 partition(s)", "Extract payload.bin",
            "Extract archive.zip", "Compress 4 items", "Compress a.zip",
            "Add to a.zip", "Rename in zip", "Delete from zip",
            "Copy files", "Move files",
        )) assertFalse(title, JobChipPolicy.showsDeviceChip(title))
    }
}
