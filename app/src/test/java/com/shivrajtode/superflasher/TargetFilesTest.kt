package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.core.PermissionsLogic
import com.shivrajtode.superflasher.engine.BinaryOutputParser
import com.shivrajtode.superflasher.engine.FilesRoot
import com.shivrajtode.superflasher.engine.TargetFilesLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetFilesTest {
    @Test
    fun parseLsLaHiddenSymlinkSpaces() {
        val out = """
            total 24
            drwxrwx--- 4 root sdcard_rw 4096 2026-12-17 10:38 Download
            -rw-rw---- 1 u0_a123 media_rw 12345 2026-12-17 10:39 my rom file.zip
            drwxr-xr-x 2 root root 4096 2026-12-01 09:00 .hiddenDir
            lrwxrwxrwx 1 root root 21 2026-12-01 09:00 sdcard -> /storage/self/primary
            -rw-r--r-- 1 root root 512 Dec  1  2025 old.txt
        """.trimIndent()
        val entries = TargetFilesLogic.parseLsLa(out)
        assertEquals(5, entries.size)
        assertTrue(entries[0].isDir)
        assertEquals("my rom file.zip", entries[1].name)
        assertEquals(12345L, entries[1].size)
        assertEquals(".hiddenDir", entries[2].name)
        assertTrue(entries[3].isSymlink)
        assertEquals("/storage/self/primary", entries[3].linkTarget)
        assertEquals("old.txt", entries[4].name)
    }

    @Test
    fun pathLogic() {
        assertEquals("/file.zip", TargetFilesLogic.joinPath("/", "file.zip"))
        assertEquals("/sdcard/a b.zip", TargetFilesLogic.joinPath("/sdcard/", "a b.zip"))
        assertNull(TargetFilesLogic.parentPath("/", "/"))
        assertNull(TargetFilesLogic.parentPath("/sdcard", "/sdcard"))
        assertEquals("/sdcard", TargetFilesLogic.parentPath("/sdcard/Download", "/sdcard"))
        assertEquals("/", TargetFilesLogic.parentPath("/system", "/"))
        assertEquals(
            listOf("/" to "/", "sdcard" to "/sdcard", "Download" to "/sdcard/Download"),
            TargetFilesLogic.breadcrumb("/sdcard/Download"),
        )
    }

    @Test
    fun filterHiddenAndSearch() {
        val entries = TargetFilesLogic.parseLsLa(
            """
            drwxr-xr-x 2 root root 4096 2026-12-01 09:00 .secret
            -rw-r--r-- 1 root root 10 2026-12-01 09:00 visible.txt
            """.trimIndent(),
        )
        assertEquals(2, TargetFilesLogic.filterEntries(entries, "", true).size)
        assertEquals(1, TargetFilesLogic.filterEntries(entries, "", false).size)
        assertEquals(1, TargetFilesLogic.filterEntries(entries, "secret", true).size)
    }

    @Test
    fun recoveryFallbacks() {
        assertEquals(listOf("/sdcard"), TargetFilesLogic.internalCandidates(false))
        assertEquals(
            listOf("/sdcard", "/storage/emulated/0", "/data/media/0"),
            TargetFilesLogic.internalCandidates(true),
        )
        assertTrue(TargetFilesLogic.sdCandidates(true).contains("/external_sd"))
        assertEquals("/external_sd", TargetFilesLogic.recoverySdPathFromLsRoot(setOf("system", "external_sd")))
        assertNull(TargetFilesLogic.recoverySdPathFromLsRoot(setOf("system", "data")))
    }

    @Test
    fun sdDetection() {
        assertEquals(
            "/storage/1234-ABCD",
            TargetFilesLogic.parseStorageListing(
                "emulated\nself\n1234-ABCD",
                "private mounted null\npublic:179,1 mounted 1234-ABCD",
            ),
        )
        assertEquals(
            "/storage/9ABC-DEF0",
            TargetFilesLogic.parseStorageListing("emulated self 9ABC-DEF0", ""),
        )
        assertNull(TargetFilesLogic.parseStorageListing("emulated\nself", "private mounted null"))
    }

    @Test
    fun rootsAndQuoting() {
        assertEquals("/sdcard", FilesRoot.INTERNAL.path)
        assertEquals("/", FilesRoot.ROOT.path)
        assertNull(FilesRoot.SD_CARD.path)
        assertEquals("'/sdcard/a'\\''b.zip'", BinaryOutputParser.shellQuote("/sdcard/a'b.zip"))
    }

    @Test
    fun permissionsLogic() {
        assertEquals("755", PermissionsLogic.octalFromPermissions("drwxr-xr-x"))
        assertEquals("644", PermissionsLogic.octalFromPermissions("-rw-r--r--"))
        assertEquals("777", PermissionsLogic.bitsToOctal(List(9) { true }))
        assertEquals("600", PermissionsLogic.bitsToOctal(PermissionsLogic.octalToBits("600")))
        assertEquals("rwxr-xr-x", PermissionsLogic.rwxString("755"))
        assertTrue(PermissionsLogic.isValidOctal("0755"))
        assertFalse(PermissionsLogic.isValidOctal("789"))
        assertFalse(PermissionsLogic.isValidOctal("75"))
    }
}
