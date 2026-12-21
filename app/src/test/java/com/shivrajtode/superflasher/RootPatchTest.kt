package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.core.RootPatch
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RootPatchTest {

    @Test fun bundledVersionLabelsAreClean() {
        assertEquals("Magisk v31.1", RootPatch.Manager.MAGISK.versionLabel)
        assertEquals("APatch 11307", RootPatch.Manager.APATCH.versionLabel)
        assertEquals("FolkPatch 115478", RootPatch.Manager.FOLKPATCH.versionLabel)
    }

    @Test fun superKeyRules() {
        assertNull(RootPatch.superKeyError(""))
        assertNull(RootPatch.superKeyError("Abc12345"))
        assertTrue(RootPatch.superKeyError("short1") != null)
        assertTrue(RootPatch.superKeyError("has space123") != null)
        assertTrue(RootPatch.superKeyError("symbol!123") != null)
    }

    @Test fun bootImageMagic() {
        val boot = File.createTempFile("boot", ".img")
        val notBoot = File.createTempFile("nope", ".img")
        try {
            boot.writeBytes("ANDROID!".toByteArray() + ByteArray(100))
            notBoot.writeBytes("NOTABOOT".toByteArray() + ByteArray(100))
            assertTrue(RootPatch.isBootImage(boot))
            assertFalse(RootPatch.isBootImage(notBoot))
        } finally {
            boot.delete()
            notBoot.delete()
        }
    }

    @Test fun outputNames() {
        assertEquals("magisk_patched.img", RootPatch.Manager.MAGISK.outputName)
        assertEquals("apatch_patched.img", RootPatch.Manager.APATCH.outputName)
        assertEquals("folkpatch_patched.img", RootPatch.Manager.FOLKPATCH.outputName)
    }
}
