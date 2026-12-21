package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.ui.SoftwareBlur
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoftwareBlurTest {
    @Test fun blurSmoothsSharpEdge() {
        val w = 32; val h = 8
        val px = IntArray(w * h) { i ->
            if ((i % w) < w / 2) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        val out = SoftwareBlur.boxBlur(px, w, h, 4)
        // Edge pixels become grey (neither pure black nor white).
        val edge = out[4 * w + w / 2]
        val r = (edge shr 16) and 0xFF
        assertTrue("edge grey expected, r=$r", r in 40..215)
        // Far from edge stays near original.
        assertTrue(((out[4 * w + 1] shr 16) and 0xFF) < 30)
        assertTrue(((out[4 * w + w - 2] shr 16) and 0xFF) > 225)
    }

    @Test fun uniformImageUnchanged() {
        val px = IntArray(100) { 0xFF336699.toInt() }
        val out = SoftwareBlur.boxBlur(px, 10, 10, 3)
        out.forEach { assertEquals(0xFF336699.toInt(), it) }
    }
}
