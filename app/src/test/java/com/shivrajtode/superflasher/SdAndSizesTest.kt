package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.engine.FilesRoot
import com.shivrajtode.superflasher.engine.TargetFilesLogic
import com.shivrajtode.superflasher.ui.FastScrollMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SdAndSizesTest {
    @Test
    fun statBatchSpacesLargeSymlink() {
        val out = """
            5368709120|/sdcard/my rom file.zip
            2157535905|/sdcard/OXYGEN OS v16.zip
            21|/sdcard/link name
            4096|/sdcard/Download
            stat: cannot stat '/sdcard/.[!.]*': No such file or directory
        """.trimIndent()
        val sizes = TargetFilesLogic.parseStatBatch(out, "/sdcard")
        assertEquals(5368709120L, sizes["my rom file.zip"]) // >4GB, no wrap
        assertEquals(2157535905L, sizes["OXYGEN OS v16.zip"]) // >2GB
        assertEquals(21L, sizes["link name"])
    }

    @Test
    fun mergeStatSizesOverridesLsDeviceAndDirKept() {
        val entries = TargetFilesLogic.parseLsLa(
            """
            drwxrwx--- 4 root sdcard_rw 4096 2026-12-17 10:38 Download
            crw-rw-rw- 1 root usb 189, 0 2026-12-17 10:38 node
            -rw-rw---- 1 u0_a1 media_rw 100 2026-12-17 10:39 big.zip
            """.trimIndent(),
        )
        val merged = TargetFilesLogic.mergeStatSizes(
            entries, mapOf("Download" to 999L, "big.zip" to 5368709120L))
        assertEquals(4096L, merged[0].size)
        assertEquals(5368709120L, merged[2].size)
    }

    @Test
    fun sdCandidatesIncludeMediaRwFallback() {
        val c = TargetFilesLogic.candidatesFor(
            FilesRoot.SD_CARD, "/storage/1234-ABCD", "/storage/1234-ABCD", false)
        assertEquals("/storage/1234-ABCD", c.first())
        assertTrue(c.contains("/mnt/media_rw/1234-ABCD"))
        val rec = TargetFilesLogic.candidatesFor(
            FilesRoot.SD_CARD, "/external_sd", null, true)
        assertEquals("/external_sd", rec.first())
    }

    @Test
    fun sdParseMediaRwAndMountedRw() {
        assertEquals("/storage/9ABC-DEF0",
            TargetFilesLogic.parseStorageListing("9ABC-DEF0", ""))
        assertEquals("/storage/1234-ABCD",
            TargetFilesLogic.parseStorageListing("", "public:179,1 mounted_rw 1234-ABCD"))
    }

    @Test
    fun fastScrollMath() {
        assertEquals(0f, FastScrollMath.fractionFromPixels(0f, 100f))
        assertEquals(1f, FastScrollMath.fractionFromPixels(100f, 100f))
        assertEquals(50, FastScrollMath.indexForFraction(0.5f, 101, 1))
        assertEquals(0, FastScrollMath.indexForFraction(0f, 0, 1))
        assertTrue(FastScrollMath.thumbHeightFraction(100f, 1000f) >= 0.08f)
    }
}
