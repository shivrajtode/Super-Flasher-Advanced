package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.core.RootSolutions
import com.shivrajtode.superflasher.ui.SoftwareBlur
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RootSolutionsTest {
    @Test fun searchFindsManagers() {
        assertTrue(RootSolutions.search("kernelsu").any { it.name == "KernelSU" })
        assertTrue(RootSolutions.search("suki").any { it.name.contains("SukiSU") })
        assertTrue(RootSolutions.search("kitsune").isNotEmpty())
        assertTrue(RootSolutions.search("").size >= 10)
        assertTrue(RootSolutions.search("zzzz").isEmpty())
    }

    @Test fun kernelVersionParseAndRange() {
        assertEquals(
            4 to 4,
            RootSolutions.parseKernelVersion(
                "Linux version 4.4.281-SuperRyzen-V1 (gcc) #1 SMP",
            ),
        )
        assertTrue(RootSolutions.kernelPatchRangeOk(4 to 4))
        assertTrue(RootSolutions.kernelPatchRangeOk(3 to 18))
        assertTrue(RootSolutions.kernelPatchRangeOk(6 to 12))
        assertFalse(RootSolutions.kernelPatchRangeOk(3 to 10))
        assertFalse(RootSolutions.kernelPatchRangeOk(6 to 18))
    }

    @Test fun unsupportedMessageSuggestsMagisk() {
        val msg = RootSolutions.kernelPatchUnsupportedMessage("APatch", "Linux 4.4")
        assertTrue(msg.contains("Magisk"))
        assertTrue(msg.contains("CONFIG_KALLSYMS_ALL"))
    }

    @Test fun luminanceRejectsBlackFrame() {
        assertEquals(0, SoftwareBlur.averageLuminance(IntArray(100) { 0xFF000000.toInt() }))
        assertTrue(
            SoftwareBlur.averageLuminance(IntArray(100) { 0xFF888888.toInt() }) > 100,
        )
    }
}
