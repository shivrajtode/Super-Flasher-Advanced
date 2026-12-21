package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.engine.PushProgress
import com.shivrajtode.superflasher.engine.TargetFilesLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderNavPushTest {

    // ---- Device-back / previous-folder logic ----

    @Test
    fun targetParentStopsAtRoots() {
        assertNull(TargetFilesLogic.parentPath("/", "/"))
        assertNull(TargetFilesLogic.parentPath("/sdcard", "/sdcard"))
        assertEquals("/sdcard", TargetFilesLogic.parentPath("/sdcard/Download", "/sdcard"))
        assertEquals("/sdcard/Download", TargetFilesLogic.parentPath("/sdcard/Download/1dmp", "/sdcard"))
        assertEquals("/", TargetFilesLogic.parentPath("/system", "/"))
        assertEquals("/system", TargetFilesLogic.parentPath("/system/app", "/"))
    }

    @Test
    fun targetParentHandlesFallbackAliases() {
        // SD card listed via recovery alias while floor is the volume path.
        assertEquals("/external_sd", TargetFilesLogic.parentPath("/external_sd/Alarms", "/storage/1234-ABCD"))
        assertNull(TargetFilesLogic.parentPath("/external_sd", "/storage/1234-ABCD"))
        assertEquals("/storage/1234-ABCD", TargetFilesLogic.parentPath("/storage/1234-ABCD/Download", "/storage/1234-ABCD"))
        assertNull(TargetFilesLogic.parentPath("/storage/1234-ABCD", "/storage/1234-ABCD"))
        // Internal storage listed via fallback path.
        assertEquals("/data/media/0", TargetFilesLogic.parentPath("/data/media/0/Download", "/sdcard"))
        assertNull(TargetFilesLogic.parentPath("/data/media/0", "/sdcard"))
        assertEquals("/storage/emulated/0", TargetFilesLogic.parentPath("/storage/emulated/0/DCIM", "/sdcard"))
        assertNull(TargetFilesLogic.parentPath("/storage/emulated/0", "/sdcard"))
    }

    @Test
    fun localParentStopsAtStorageRoot() {
        val root = "/storage/emulated/0"
        assertNull(TargetFilesLogic.localParent(root, root))
        assertEquals(root, TargetFilesLogic.localParent("$root/Download", root))
        assertEquals("$root/Download", TargetFilesLogic.localParent("$root/Download/1dmp/Compressed", root)
            ?.substringBeforeLast('/'))
        assertNull(TargetFilesLogic.localParent("/storage", root))
    }

    @Test
    fun archiveParentWalksUp() {
        assertNull(TargetFilesLogic.archiveParent(""))
        assertEquals("", TargetFilesLogic.archiveParent("META-INF/"))
        assertEquals("a/", TargetFilesLogic.archiveParent("a/b/"))
        assertEquals("a/b/", TargetFilesLogic.archiveParent("a/b/c/"))
    }

    // ---- Push progress ----

    @Test
    fun chunkPlanSumsToTotal() {
        val total = 1925617505L // ~1.9 GB ROM zip from the user's screenshot
        val chunks = PushProgress.chunkSizes(total)
        assertEquals(total, chunks.sum())
        assertTrue(chunks.size in 50..150)
        assertTrue(chunks.all { it in 1..(64L * 1024 * 1024) })
        assertEquals(listOf(1000L), PushProgress.chunkSizes(1000L))
        assertTrue(PushProgress.chunkSizes(0L).isEmpty())
        val exact = 16L * 1024 * 1024
        assertEquals(listOf(exact), PushProgress.chunkSizes(exact))
    }

    @Test
    fun pushPercentAndLabel() {
        assertEquals(0, PushProgress.percent(0, 1000))
        assertEquals(45, PushProgress.percent(450, 1000))
        assertEquals(100, PushProgress.percent(1000, 1000))
        assertEquals(100, PushProgress.percent(2000, 1000))
        assertEquals("Pushing · 0 B / 1.79 GB", PushProgress.label(0, 1925617505L))
        assertTrue(PushProgress.label(500L * 1024 * 1024, 1925617505L).contains("500.0 MB"))
    }

    @Test
    fun parsePushPercentLines() {
        assertEquals(45, PushProgress.parsePushPercent("[ 45%] /sdcard/OXYGEN.zip"))
        assertEquals(7, PushProgress.parsePushPercent("[7%] /external_sd/a.zip"))
        assertNull(PushProgress.parsePushPercent("file pushed, 12.3 MB/s"))
    }

    @Test
    fun parseRemoteSizeOutput() {
        assertEquals(1925617505L, PushProgress.parseRemoteSize("1925617505\n"))
        assertEquals(123L, PushProgress.parseRemoteSize("\n123\n"))
        assertNull(PushProgress.parseRemoteSize("stat: cannot stat: No such file"))
        assertNull(PushProgress.parseRemoteSize(""))
    }
}
