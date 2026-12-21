package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.core.ActionGate
import com.shivrajtode.superflasher.core.HostApp
import com.shivrajtode.superflasher.core.InstallCommands
import com.shivrajtode.superflasher.core.InstalledApps
import com.shivrajtode.superflasher.core.BackLogic
import com.shivrajtode.superflasher.core.ConsolePresets
import com.shivrajtode.superflasher.core.DevicePresence
import com.shivrajtode.superflasher.core.GateResult
import com.shivrajtode.superflasher.core.NavGeometry
import com.shivrajtode.superflasher.core.presenceOf
import com.shivrajtode.superflasher.core.EraseGate
import com.shivrajtode.superflasher.core.FilesState
import com.shivrajtode.superflasher.core.FilesStateLogic
import com.shivrajtode.superflasher.core.Partitions
import com.shivrajtode.superflasher.core.PickerLogic
import com.shivrajtode.superflasher.core.Payload
import com.shivrajtode.superflasher.core.PickerSort
import com.shivrajtode.superflasher.core.Rescue
import com.shivrajtode.superflasher.core.Safety
import com.shivrajtode.superflasher.core.CheckLevel
import com.shivrajtode.superflasher.core.ZipTools
import com.shivrajtode.superflasher.core.StorageLoader
import com.shivrajtode.superflasher.core.ToastText
import com.shivrajtode.superflasher.core.TextPreview
import com.shivrajtode.superflasher.core.ThemeMode
import com.shivrajtode.superflasher.core.isAmoled
import com.shivrajtode.superflasher.core.isDarkTheme
import com.shivrajtode.superflasher.engine.SparseImage
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {

    private fun sparseImage(blockSize: Int = 4096): File {
        // header 28 bytes: magic, major, minor, fileHdrSz, chunkHdrSz,
        // blockSize, totalBlocks, totalChunks, checksum
        val raw = ByteArray(blockSize) { 0x41 }
        val fillValue = 0x11223344
        val buf = ByteBuffer.allocate(28 + 12 + blockSize + 12 + 4 + 12)
            .order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0xED26FF3A.toInt())
        buf.putShort(1); buf.putShort(0)
        buf.putShort(28); buf.putShort(12)
        buf.putInt(blockSize)
        buf.putInt(3) // total blocks: raw + fill + dontcare
        buf.putInt(3) // chunks
        buf.putInt(0)
        // RAW chunk
        buf.putShort(0xCAC1.toShort()); buf.putShort(0)
        buf.putInt(1); buf.putInt(12 + blockSize)
        buf.put(raw)
        // FILL chunk
        buf.putShort(0xCAC2.toShort()); buf.putShort(0)
        buf.putInt(1); buf.putInt(16)
        buf.putInt(fillValue)
        // DONT_CARE chunk
        buf.putShort(0xCAC3.toShort()); buf.putShort(0)
        buf.putInt(1); buf.putInt(12)
        val f = File.createTempFile("sparse", ".img")
        f.writeBytes(buf.array())
        return f
    }

    @Test
    fun sparseDetectionAndExpansion() {
        val f = sparseImage()
        assertTrue(SparseImage.isSparse(f))
        assertEquals(3L * 4096, SparseImage.expandedSize(f))
        val expanded = SparseImage.openExpandedStream(f).readBytes()
        assertEquals(3 * 4096, expanded.size)
        assertArrayEquals(ByteArray(4096) { 0x41 }, expanded.copyOfRange(0, 4096))
        // fill value little-endian repeated
        assertEquals(0x44.toByte(), expanded[4096])
        assertEquals(0x33.toByte(), expanded[4097])
        assertEquals(0x22.toByte(), expanded[4098])
        assertEquals(0x11.toByte(), expanded[4099])
        // dontcare = zeros
        assertTrue(expanded.copyOfRange(8192, 12288).all { it == 0.toByte() })
        val plain = File.createTempFile("plain", ".img").apply { writeBytes(ByteArray(100)) }
        assertFalse(SparseImage.isSparse(plain))
        assertEquals(100L, SparseImage.expandedSize(plain))
    }

    @Test
    fun zipSlipBlockedAndExtractWorks() {
        val dir = java.nio.file.Files.createTempDirectory("ziptest").toFile()
        val zip = File(dir, "a.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("../evil.txt"))
            out.write("evil".toByteArray()); out.closeEntry()
            out.putNextEntry(ZipEntry("good/hello.txt"))
            out.write("hello".toByteArray()); out.closeEntry()
        }
        val dest = File(dir, "out")
        val n = ZipTools.extract(zip, dest)
        assertEquals(1, n)
        assertEquals("hello", File(dest, "good/hello.txt").readText())
        assertFalse(File(dir, "evil.txt").exists())
        val entries = ZipTools.listArchive(zip, "")
        assertTrue(entries.any { it.name == "good" && it.isDir })
        assertEquals("hello", ZipTools.previewEntry(zip, "good/hello.txt"))
    }

    @Test
    fun zipEditRenameDeleteAdd() {
        val dir = java.nio.file.Files.createTempDirectory("zipedit").toFile()
        val zip = File(dir, "b.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("a.txt")); out.write("a".toByteArray()); out.closeEntry()
            out.putNextEntry(ZipEntry("b.txt")); out.write("b".toByteArray()); out.closeEntry()
        }
        val add = File(dir, "c.txt").apply { writeText("c") }
        ZipTools.editZip(zip, delete = setOf("b.txt"), rename = mapOf("a.txt" to "x/a.txt"), add = listOf(add to "c.txt"))
        val names = ZipTools.listArchive(zip, "x/").map { it.name } +
            ZipTools.listArchive(zip, "").map { it.name }
        assertTrue("x/a.txt" in names)
        assertTrue("c.txt" in names)
        assertFalse("b.txt" in ZipTools.listArchive(zip, "").map { it.name })
    }

    @Test
    fun filesTabNeverLoadsWithoutDevice() {
        assertEquals(FilesState.NO_DEVICE, FilesStateLogic.initialState(null))
        assertFalse(FilesStateLogic.shouldLoad(null))
        assertEquals(FilesState.WRONG_MODE, FilesStateLogic.initialState("Fastboot device"))
        assertFalse(FilesStateLogic.shouldLoad("Fastboot device"))
        assertEquals(FilesState.LOADING, FilesStateLogic.initialState("ADB device"))
        assertTrue(FilesStateLogic.shouldLoad("ADB device"))
    }

    @Test
    fun pickerFilteringAndSorting() {
        val dir = java.nio.file.Files.createTempDirectory("picker").toFile()
        File(dir, "rom.zip").writeBytes(ByteArray(10))
        File(dir, "boot.img").writeBytes(ByteArray(5))
        File(dir, "notes.txt").writeText("hi")
        File(dir, "Download").mkdirs()
        assertTrue(PickerLogic.matches(File(dir, "rom.zip"), listOf(".zip")))
        assertFalse(PickerLogic.matches(File(dir, "boot.img"), listOf(".zip")))
        assertTrue(PickerLogic.matches(File(dir, "Download"), listOf(".zip")))
        val byName = PickerLogic.list(dir, "", PickerSort.NAME)
        assertTrue(byName.first().isDirectory)
        val searched = PickerLogic.list(dir, "rom", PickerSort.NAME)
        assertEquals(listOf("rom.zip"), searched.map { it.name })
        val bySize = PickerLogic.list(dir, "", PickerSort.SIZE)
        assertEquals("rom.zip", bySize.first { !it.isDirectory }.name)
    }

    @Test
    fun eraseNeedsTwoWarningsAndTypedName() {
        val gate = EraseGate("userdata")
        assertEquals(EraseGate.Stage.WARNING_1, gate.stage)
        assertFalse(gate.confirmTyped("userdata")) // cannot skip warning 1
        gate.confirmFirst()
        assertEquals(EraseGate.Stage.WARNING_2_TYPE, gate.stage)
        assertFalse(gate.confirmTyped("cache"))
        assertTrue(gate.confirmTyped("userdata"))
        assertEquals(EraseGate.Stage.APPROVED, gate.stage)
    }

    @Test
    fun partitionCatalogueAndDangerCommands() {
        for (p in listOf("boot", "vbmeta_system", "vendor_boot", "init_boot", "super",
            "odm", "persist", "abl", "xbl", "tz", "hyp", "keymaster", "devcfg",
            "bluetooth", "dsp", "logo", "splash")) {
            assertTrue(p, p in Partitions.ALL)
        }
        assertTrue(Partitions.isRisky("boot_a"))
        assertFalse(Partitions.isRisky("cache"))
        assertTrue(ConsolePresets.isDangerCommand("fastboot flashing unlock"))
        assertTrue(ConsolePresets.isDangerCommand("fastboot erase userdata"))
        assertFalse(ConsolePresets.isDangerCommand("fastboot getvar product"))
        assertTrue(ConsolePresets.ADB.size >= 15)
        assertTrue(ConsolePresets.FASTBOOT.size >= 15)
        assertTrue(ConsolePresets.FASTBOOT.any { it.danger })
    }

    // ---- synthetic payload fixture ----
    private fun varint(v: Long): ByteArray {
        val out = mutableListOf<Byte>()
        var x = v
        while (true) {
            if (x < 0x80) { out += x.toByte(); break }
            out += ((x and 0x7F) or 0x80).toByte()
            x = x ushr 7
        }
        return out.toByteArray()
    }
    private fun tag(field: Int, wire: Int) = varint(((field shl 3) or wire).toLong())
    private fun lenField(field: Int, bytes: ByteArray) = tag(field, 2) + varint(bytes.size.toLong()) + bytes
    private fun varField(field: Int, v: Long) = tag(field, 0) + varint(v)

    @Test
    fun payloadManifestParseAndExtract() {
        val blockSize = 4096L
        val bootData = ByteArray(4096) { 0x5A }
        // extent start=0 num=1
        val extent = varField(1, 0) + varField(2, 1)
        // operation REPLACE type=0 offset=0 length=4096 dst=extent
        val op = varField(1, 0) + varField(2, 0) + varField(3, 4096) + lenField(6, extent)
        // partition info size=4096
        val info = varField(1, 4096)
        val partition = lenField(1, "boot".toByteArray()) + lenField(7, info) + lenField(8, op)
        val zeroExtent = varField(1, 0) + varField(2, 2)
        val zeroOp = varField(1, 6) + lenField(6, zeroExtent)
        val dtbo = lenField(1, "dtbo".toByteArray()) + lenField(7, varField(1, 8192)) + lenField(8, zeroOp)
        val manifest = varField(3, blockSize) + varField(12, 0) +
            lenField(13, partition) + lenField(13, dtbo)
        val header = java.nio.ByteBuffer.allocate(24).order(java.nio.ByteOrder.BIG_ENDIAN)
        header.put("CrAU".toByteArray()); header.putLong(2); header.putLong(manifest.size.toLong()); header.putInt(0)
        val payload = File.createTempFile("payload", ".bin")
        payload.writeBytes(header.array() + manifest + bootData)

        val parsed = Payload.parse(payload)
        assertEquals(4096L, parsed.blockSize)
        assertEquals(listOf("boot", "dtbo"), parsed.partitions.map { it.name })
        assertEquals(4096L, parsed.partitions[0].sizeBytes)
        assertTrue(parsed.partitions.all { it.supported })

        val out = java.io.ByteArrayOutputStream()
        val size = Payload.extractPartition(payload, parsed, parsed.partitions[0], out)
        assertEquals(4096L, size)
        assertTrue(out.toByteArray().all { it == 0x5A.toByte() })

        val out2 = java.io.ByteArrayOutputStream()
        Payload.extractPartition(payload, parsed, parsed.partitions[1], out2)
        assertEquals(8192, out2.size())
        assertTrue(out2.toByteArray().all { it == 0.toByte() })
    }

    @Test
    fun safetyAndRescueLogic() {
        val f = File.createTempFile("boot", ".img").apply { writeBytes(ByteArray(100)) }
        val checks = Safety.evaluate(
            "Flash boot", f, "boot", partitionSizeBytes = 50,
            imageExpandedBytes = 100, currentSlot = "a",
            deviceKindLabel = "Fastboot device", batteryPercent = 80,
            sha256 = Safety.sha256(f),
        )
        assertTrue(Safety.blocked(checks)) // image bigger than partition
        assertTrue(checks.any { it.label == "File" && it.level == CheckLevel.PASS })
        assertEquals("No device connected", Rescue.verdict(null).state)
        assertEquals("MediaTek BROM", Rescue.verdict("MediaTek BROM mode").state)
        assertEquals("Fastbootd (userspace)", Rescue.verdict("Fastboot device", "fastbootd userspace").state)
        assertEquals("sideload", Rescue.verdict("ADB device").suggestedAction)
    }

    @Test
    fun deviceGating() {
        // No device: device options blocked with guidance, local tools allowed.
        for (id in listOf("sideload", "flash", "gsi", "erase", "install", "reboot",
            "recoveryfix", "tool:apps", "tool:logcat", "tool:partitions")) {
            assertTrue(id, ActionGate.check(id, DevicePresence.NONE) is GateResult.Blocked)
        }
        for (id in listOf("tool:rescue", "tool:wireless", "tool:payload", "tool:backups")) {
            assertEquals(id, GateResult.Allowed, ActionGate.check(id, DevicePresence.NONE))
        }
        // Wrong mode guidance.
        assertTrue(ActionGate.check("flash", DevicePresence.ADB) is GateResult.Blocked)
        assertTrue(ActionGate.check("sideload", DevicePresence.FASTBOOT) is GateResult.Blocked)
        assertTrue(ActionGate.check("sideload", DevicePresence.WIRELESS_ADB) is GateResult.Blocked)
        assertTrue(ActionGate.check("flash", DevicePresence.BROM) is GateResult.Blocked)
        // Right mode allowed.
        assertEquals(GateResult.Allowed, ActionGate.check("flash", DevicePresence.FASTBOOT))
        assertEquals(GateResult.Allowed, ActionGate.check("sideload", DevicePresence.ADB))
        assertEquals(GateResult.Allowed, ActionGate.check("install", DevicePresence.WIRELESS_ADB))
        assertEquals(GateResult.Allowed, ActionGate.check("reboot", DevicePresence.FASTBOOT))
        assertEquals(DevicePresence.NONE, presenceOf(null, false))
        assertEquals(DevicePresence.WIRELESS_ADB, presenceOf(null, true))
        assertEquals(DevicePresence.FASTBOOT, presenceOf("Fastboot device", false))
    }

    @Test
    fun backPressLogic() {
        assertEquals(BackLogic.Outcome.CLOSE_SUBSCREEN, BackLogic.decide(true, 0, 0, 1000))
        assertEquals(BackLogic.Outcome.GO_HOME_TAB, BackLogic.decide(false, 2, 0, 1000))
        assertEquals(BackLogic.Outcome.SHOW_EXIT_TOAST, BackLogic.decide(false, 0, 0, 1000))
        assertEquals(BackLogic.Outcome.EXIT, BackLogic.decide(false, 0, 1000, 2500))
        assertEquals(BackLogic.Outcome.SHOW_EXIT_TOAST, BackLogic.decide(false, 0, 1000, 4000))
    }

    @Test
    fun navGeometryNeverOverlaps() {
        val total = 1000f; val tabs = 5; val inset = 9f
        val seg = NavGeometry.segmentWidth(total, tabs)
        val pillW = NavGeometry.pillWidth(total, tabs, inset)
        assertTrue(pillW < seg)
        for (i in 0 until tabs) {
            val x = NavGeometry.pillX(i.toFloat(), total, tabs, inset)
            assertTrue(x >= i * seg)
            assertTrue(x + pillW <= (i + 1) * seg)
        }
        // Dragging past ends clamps inside the bar.
        assertTrue(NavGeometry.pillX(99f, total, tabs, inset) + pillW <= total)
        assertTrue(NavGeometry.pillX(-3f, total, tabs, inset) >= 0f)
        assertEquals(0, NavGeometry.indexAt(10f, total, tabs))
        assertEquals(4, NavGeometry.indexAt(990f, total, tabs))
    }

    @Test
    fun toastTextIsShortAndClean() {
        assertEquals("Root granted", ToastText.short("Root granted: uid=0(root) gid=0(root) context=u:r:magisk:s0"))
        assertEquals("Non-root mode", ToastText.short("Non-root mode"))
        assertTrue(ToastText.short("x".repeat(200)).length <= 64)
    }

    @Test
    fun storageLoaderPrecomputesRows() {
        val dir = java.nio.file.Files.createTempDirectory("storage-test").toFile()
        try {
            File(dir, "b.zip").writeBytes(ByteArray(2048))
            val sub = File(dir, "Afolder").apply { mkdirs() }
            File(sub, "inside.txt").writeText("hi")
            File(dir, ".hidden").writeText("x")
            val entries = StorageLoader.load(
                dir, "", PickerSort.NAME, false,
                { "$it B" }, { "date" },
            )
            assertEquals(2, entries.size)
            assertTrue(entries[0].isDir)
            assertTrue(entries[0].subtitle.startsWith("Folder")) // no per-folder item-count scan (stat storm removed)
            assertEquals("b.zip", entries[1].name)
            assertTrue(entries[1].subtitle.startsWith("2048 B"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun compressSingleFileIncludesOnlyThatFile() {
        val dir = java.nio.file.Files.createTempDirectory("zip-single").toFile()
        try {
            val target = File(dir, "dmesg.log").apply { writeText("hello log") }
            File(dir, "sibling.txt").writeText("must not be zipped")
            val sub = File(dir, "sub").apply { mkdirs() }
            File(sub, "nested.txt").writeText("must not be zipped either")
            val dest = File(dir, "dmesg.log.zip")
            val n = ZipTools.compress(listOf(target), dest)
            assertEquals(1, n)
            val names = java.util.zip.ZipFile(dest).use { z ->
                z.entries().toList().map { it.name }
            }
            assertEquals(listOf("dmesg.log"), names)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun textPreviewOpensLogAndNoExtensionCapped() {
        val dir = java.nio.file.Files.createTempDirectory("preview-test").toFile()
        try {
            val big = File(dir, "dmesg.log")
            big.writeText("line\n".repeat(200_000)) // ~1 MB log
            assertTrue(TextPreview.isTextLike("dmesg.log"))
            assertTrue(TextPreview.isTextLike("last_kmsg"))
            assertTrue(TextPreview.isTextLike("notes.txt"))
            val text = TextPreview.read(big)
            assertTrue(text.startsWith("line"))
            assertTrue(text.contains("preview truncated"))
            assertTrue(text.length <= TextPreview.MAX_BYTES + 200)
            val noExt = File(dir, "kmsg").apply { writeText("kernel msg") }
            assertEquals("kernel msg", TextPreview.read(noExt))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun systemThemeFollowsSystemDarkMode() {
        assertFalse(isDarkTheme(ThemeMode.SYSTEM, systemDark = false))
        assertTrue(isDarkTheme(ThemeMode.SYSTEM, systemDark = true))
    }

    @Test
    fun explicitThemesOverrideSystemDarkMode() {
        for (systemDark in listOf(false, true)) {
            assertFalse(isDarkTheme(ThemeMode.LIGHT, systemDark))
            assertTrue(isDarkTheme(ThemeMode.DARK, systemDark))
            assertTrue(isDarkTheme(ThemeMode.AMOLED, systemDark))
        }
    }

    @Test
    fun onlyAmoledUsesAmoledColors() {
        assertEquals(listOf(ThemeMode.AMOLED), ThemeMode.entries.filter(::isAmoled))
    }

    @Test
    fun splitInstallUsesSessionCommandsNotPmInstallMultiple() {
        // On-device pm has no install-multiple (vc30: Unknown command).
        assertEquals(
            "cmd package install-create -r -g -S 12345; echo EXIT:\$?",
            InstallCommands.installCreateCommand("-r -g --evil; rm -rf /", 12345),
        )
        assertEquals(
            "cmd package install-write -S 999 42 'superflasher-install-1.apk' " +
                "'/data/local/tmp/superflasher-install-1.apk'; echo EXIT:\$?",
            InstallCommands.installWriteCommand(42, 999, "superflasher-install-1.apk",
                "/data/local/tmp/superflasher-install-1.apk"),
        )
        assertEquals("cmd package install-commit 42; echo EXIT:\$?",
            InstallCommands.installCommitCommand(42))
        assertEquals("cmd package install-abandon 42", InstallCommands.installAbandonCommand(42))
        assertEquals(42L, InstallCommands.parseSessionId("Success: created install session [42]\nEXIT:0"))
        assertEquals(null, InstallCommands.parseSessionId("Failure [INSTALL_FAILED_INVALID_APK]"))
        assertEquals(
            "pm install -r '/data/local/tmp/a.apk'; echo EXIT:\$?",
            InstallCommands.installCommand("-r", "/data/local/tmp/a.apk"),
        )
        assertEquals(
            "stat -c '%s' '/data/local/tmp/a.apk' '/data/local/tmp/b.apk'",
            InstallCommands.statSizesCommand(listOf("/data/local/tmp/a.apk", "/data/local/tmp/b.apk")),
        )
        assertEquals(listOf(111L, 222L), InstallCommands.parseStatSizes("111\n222\n"))
        assertEquals(emptyList<Long>(), InstallCommands.parseStatSizes("stat: no such file\n"))
    }

    @Test
    fun installedAppsFilterUserFirstAndSearch() {
        val user = HostApp("WhatsApp", "com.whatsapp", "1.0", 1, 100, false, listOf("/a/base.apk", "/a/split.apk"))
        val system = HostApp("Settings", "com.android.settings", "14", 1, 50, true, listOf("/s/base.apk"))
        assertTrue(user.isSplit)
        assertFalse(system.isSplit)
        assertEquals(listOf(user), InstalledApps.filter(listOf(user, system), "", showSystem = false))
        assertEquals(listOf(user, system), InstalledApps.filter(listOf(user, system), "", showSystem = true))
        assertEquals(listOf(system), InstalledApps.filter(listOf(user, system), "android.settings", showSystem = true))
        assertEquals(emptyList<HostApp>(), InstalledApps.filter(listOf(user), "zzz", showSystem = true))
    }
}
