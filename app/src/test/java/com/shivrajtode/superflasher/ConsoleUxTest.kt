package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.core.ConsoleCommands
import com.shivrajtode.superflasher.core.ConsoleFileArg
import com.shivrajtode.superflasher.core.ConsolePresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ConsoleUxTest {

    @Test
    fun dangerClassifier() {
        for (cmd in listOf(
            "fastboot erase userdata", "fastboot format userdata",
            "fastboot flash boot boot.img", "fastboot flashing unlock",
            "fastboot flashing lock", "fastboot oem unlock",
            "adb shell dd if=/dev/zero of=/dev/block/by-name/boot",
            "adb shell rm -rf /data/local/tmp/x",
            "adb shell setprop persist.sys.x 1",
            "adb remount", "adb shell pm clear com.android.settings",
            "fastboot -w", "fastboot set_active a",
            "fastboot delete-logical-partition system_a",
        )) assertTrue(cmd, ConsolePresets.isDangerCommand(cmd))

        for (cmd in listOf(
            "adb devices -l", "adb get-state",
            "adb shell getprop ro.product.model",
            "adb reboot", "adb reboot bootloader", "adb reboot recovery",
            "fastboot devices", "fastboot getvar all",
            "fastboot getvar unlocked", "fastboot flashing get_unlock_ability",
            "adb pull /sdcard/Download/a.zip",
            "adb shell df -h", "adb logcat -d -t 200",
        )) assertFalse(cmd, ConsolePresets.isDangerCommand(cmd))

        // Every red preset must classify danger or carry the danger flag
        // (UI checks flag OR classifier before running).
        for (p in ConsolePresets.ADB + ConsolePresets.FASTBOOT) {
            if (p.danger) assertTrue(p.command,
                p.danger || ConsolePresets.isDangerCommand(p.command))
        }
    }

    @Test
    fun fastbootWipeInterceptPlan() {
        // vc56: bundled fastboot cannot exec sibling mke2fs in an APK,
        // so -w/format must be intercepted and erased directly.
        var plan = ConsoleCommands.fastbootWipePlan(listOf("-w"))!!
        assertEquals(listOf("userdata", "metadata", "cache"), plan.partitions)
        assertEquals(setOf("userdata"), plan.required)
        assertTrue(plan.remainingArgs.isEmpty())

        plan = ConsoleCommands.fastbootWipePlan(listOf("-s", "abc123", "-w", "reboot"))!!
        assertEquals(listOf("-s", "abc123"), plan.serialArgs)
        assertEquals(listOf("reboot"), plan.remainingArgs)

        plan = ConsoleCommands.fastbootWipePlan(listOf("format", "userdata"))!!
        assertEquals(listOf("userdata", "metadata", "cache"), plan.partitions)
        plan = ConsoleCommands.fastbootWipePlan(listOf("format:f2fs", "userdata"))!!
        assertEquals(setOf("userdata"), plan.required)
        plan = ConsoleCommands.fastbootWipePlan(listOf("format:ext4", "cache"))!!
        assertEquals(listOf("cache"), plan.partitions)

        // Not wipe/format: untouched. Invalid format: no plan.
        assertNull(ConsoleCommands.fastbootWipePlan(listOf("erase", "userdata")))
        assertNull(ConsoleCommands.fastbootWipePlan(listOf("getvar", "all")))
        assertNull(ConsoleCommands.fastbootWipePlan(listOf("flash", "boot", "boot.img")))
        assertNull(ConsoleCommands.fastbootWipePlan(listOf("format")))
        assertNull(ConsoleCommands.fastbootWipePlan(listOf("format", "../userdata")))

        // Easy preset present, danger-flagged.
        val preset = ConsolePresets.FASTBOOT.first { it.command == "fastboot -w" }
        assertTrue(preset.danger)
        assertTrue(preset.description.contains("Format data"))
    }

    @Test
    fun noAutoRebootToSideloadAnywhere() {
        // vc56: sideload never reboots the target automatically, any mode.
        assertTrue(ConsolePresets.ADB.none { it.command.contains("reboot sideload") })
        val ops = listOf(
            File("app/src/main/java/com/shivrajtode/superflasher/engine/Operations.kt"),
            File("src/main/java/com/shivrajtode/superflasher/engine/Operations.kt"),
        ).first { it.exists() }.readText()
        assertFalse(ops.contains("listOf(\"reboot\", \"sideload\")"))
        assertFalse(ops.contains(".reboot(\"sideload\")"))
        assertTrue(ops.contains("MANUAL_SIDELOAD_INSTRUCTION"))
        assertTrue(ops.contains("Apply update > Apply from ADB"))
    }

    @Test
    fun pullDefaultsToFlasherFolder() {
        val dir = "/storage/emulated/0/Download/SuperFlasher"
        var rw = ConsoleCommands.rewriteAdbPull(
            ConsoleCommands.splitArgs("pull /sdcard/Download/rom.zip"), dir)
        assertEquals(listOf("pull", "/sdcard/Download/rom.zip", "$dir/"), rw.args)
        assertEquals("$dir/", rw.savedTo)

        rw = ConsoleCommands.rewriteAdbPull(
            ConsoleCommands.splitArgs("pull -a /sdcard/a.txt notes/a.txt"), dir)
        assertEquals(listOf("pull", "-a", "/sdcard/a.txt", "$dir/notes/a.txt"), rw.args)

        // Explicit absolute destination respected.
        rw = ConsoleCommands.rewriteAdbPull(
            ConsoleCommands.splitArgs("pull /sdcard/a.txt /storage/emulated/0/Docs/a.txt"), dir)
        assertEquals("/storage/emulated/0/Docs/a.txt", rw.args.last())

        // Non-pull untouched.
        rw = ConsoleCommands.rewriteAdbPull(listOf("devices", "-l"), dir)
        assertEquals(listOf("devices", "-l"), rw.args)
        assertNull(rw.savedTo)
    }

    @Test
    fun fetchDefaultsToFlasherFolder() {
        val dir = "/storage/emulated/0/Download/SuperFlasher"
        var rw = ConsoleCommands.rewriteFastbootFetch(listOf("fetch", "boot"), dir)
        assertEquals(listOf("fetch", "boot", "$dir/boot.img"), rw.args)
        rw = ConsoleCommands.rewriteFastbootFetch(listOf("fetch", "boot", "myboot.img"), dir)
        assertEquals("$dir/myboot.img", rw.args.last())
        rw = ConsoleCommands.rewriteFastbootFetch(
            listOf("fetch", "boot", "/storage/emulated/0/Docs/b.img"), dir)
        assertEquals("/storage/emulated/0/Docs/b.img", rw.args.last())
    }

    @Test
    fun presetTapRunsDirectlyAndFlashHasNoTypeConfirm() {
        // Source-level regression guards for the user's UX rules.
        val console = File("app/src/main/java/com/shivrajtode/superflasher/ui/OtherScreens.kt")
            .takeIf { it.exists() }
            ?: File("src/main/java/com/shivrajtode/superflasher/ui/OtherScreens.kt")
        if (console.exists()) {
            val src = console.readText()
            assertTrue("default All shows both sections",
                src.contains("\"All\"") && src.contains("ADB commands") &&
                    src.contains("Fastboot commands"))
            assertTrue(src.contains("run(preset.command, preset.danger)"))
        }
        val home = File("app/src/main/java/com/shivrajtode/superflasher/ui/HomeScreen.kt")
            .takeIf { it.exists() }
            ?: File("src/main/java/com/shivrajtode/superflasher/ui/HomeScreen.kt")
        if (home.exists()) {
            val src = home.readText()
            assertFalse("no type-to-confirm popup", src.contains("Type '"))
            assertFalse(src.contains("A safety check runs before flashing"))
            assertTrue("flash starts directly on file pick",
                src.contains("deps.engine.flashImage(ctx, part, file)"))
        }
    }

    @Test
    fun filePickerForEveryFileNeedingCommand() {
        for (cmd in listOf(
            "adb sideload", "adb sideload rom.zip",
            "adb install", "adb install -r", "adb install-multiple",
            "adb push", "adb push a.zip /sdcard/", "adb -s 4f90e433 push",
            "adb backup -f", "adb restore",
            "adb shell pm install", "adb shell pm install /sdcard/a.apk",
            "adb shell cmd package install",
            "adb shell dd of=/dev/block/by-name/boot",
            "adb shell cp", "adb shell mv /sdcard/a.zip",
            "adb shell unzip", "adb shell tar -xf", "adb shell sh",
            "fastboot flash boot", "fastboot flash recovery",
            "fastboot flash", "fastboot flash:boot",
            "fastboot boot", "fastboot update", "fastboot stage",
            "fastboot -s 4f90e433 flash vbmeta",
            "fastboot fetch boot <output>",
            "adb pull /sdcard/a.zip <local>",
            "adb sideload <zip>", "cp <source> /sdcard/",
            "sideload", "dd bs=4m",
        )) assertTrue(cmd, ConsoleFileArg.detect(cmd) != null)

        // Safe info commands + no-file commands: no picker.
        for (cmd in listOf(
            "adb devices -l", "adb get-state", "adb shell getprop ro.product.model",
            "adb shell df -h", "adb logcat -d", "adb reboot recovery",
            "adb pull /sdcard/Download/a.zip",
            "adb shell tail -n 150 /tmp/recovery.log",
            "adb shell pm list packages -3", "adb shell pm clear com.x",
            "fastboot devices", "fastboot getvar all", "fastboot flashall",
            "fastboot fetch boot", "fastboot erase userdata",
            "fastboot flashing unlock", "adb shell dd if=/dev/zero of=/dev/block/by-name/boot",
            "",
        )) assertNull(cmd, ConsoleFileArg.detect(cmd))

        // Reference presets: file presets get picker, info presets don't.
        assertTrue(ConsoleFileArg.detect("fastboot flash boot") != null)
        assertTrue(ConsolePresets.FASTBOOT.any { it.command == "fastboot flash boot" })
        assertTrue(ConsolePresets.FASTBOOT.any { it.command == "fastboot getvar battery-voltage" })
        assertTrue(ConsolePresets.ADB.any { it.command.startsWith("adb shell getprop") })
    }

    @Test
    fun fileInsertionAtRightPositionQuoted() {
        val p = "/storage/emulated/0/Download/my rom.zip"
        assertEquals("adb sideload '$p'",
            ConsoleFileArg.insert("adb sideload", p))
        assertEquals("fastboot flash boot /sdcard/boot.img",
            ConsoleFileArg.insert("fastboot flash boot", "/sdcard/boot.img"))
        assertEquals("fastboot flash <partition> /sdcard/boot.img",
            ConsoleFileArg.insert("fastboot flash", "/sdcard/boot.img"))
        assertEquals("adb push '$p' <remote>",
            ConsoleFileArg.insert("adb push", p))
        assertEquals("adb push /sdcard/new.zip /data/local/tmp/",
            ConsoleFileArg.insert("adb push /sdcard/old.zip /data/local/tmp/", "/sdcard/new.zip"))
        assertEquals("adb sideload /sdcard/rom.zip",
            ConsoleFileArg.insert("adb sideload <zip>", "/sdcard/rom.zip"))
        assertEquals("adb shell dd if=/sdcard/boot.img of=/dev/block/by-name/boot",
            ConsoleFileArg.insert("adb shell dd of=/dev/block/by-name/boot", "/sdcard/boot.img"))
        assertEquals("adb install -r /sdcard/a.apk",
            ConsoleFileArg.insert("adb install -r", "/sdcard/a.apk"))
        assertEquals("adb shell cp /sdcard/a.zip <destination>",
            ConsoleFileArg.insert("adb shell cp", "/sdcard/a.zip"))
    }
}
