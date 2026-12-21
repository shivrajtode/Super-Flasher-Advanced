package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.core.HostApp
import com.shivrajtode.superflasher.core.MultiInstall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiInstallTest {
    private fun app(name: String, size: Long) = HostApp(
        name, "com.example.$name", "1.0", 1, size, false, listOf("/x/base.apk"),
    )

    @Test fun toggleSelectsAndDeselects() {
        var s = emptySet<String>()
        s = MultiInstall.toggle(s, "com.example.a")
        s = MultiInstall.toggle(s, "com.example.b")
        assertEquals(setOf("com.example.a", "com.example.b"), s)
        s = MultiInstall.toggle(s, "com.example.a")
        assertEquals(setOf("com.example.b"), s)
    }

    @Test fun selectAllShownKeepsHiddenSelection() {
        // App ticked, then search hides it: select-all must not drop it.
        val s = MultiInstall.selectShown(setOf("com.example.hidden"), listOf(app("a", 10), app("b", 20)))
        assertEquals(setOf("com.example.hidden", "com.example.a", "com.example.b"), s)
    }

    @Test fun selectionSurvivesFilteringByPackage() {
        val apps = listOf(app("a", 10), app("b", 20), app("c", 30))
        val picked = MultiInstall.selectedApps(apps, setOf("com.example.c", "com.example.a"))
        assertEquals(listOf("a", "c"), picked.map { it.name })
        assertEquals(40L, MultiInstall.totalBytes(picked))
    }

    @Test fun pillLabelCountAndSize() {
        val fmt = { b: Long -> "${b / 1024} KB" }
        assertEquals("Install 1 app · 10 KB", MultiInstall.pillLabel(listOf(app("a", 10240)), fmt))
        assertEquals(
            "Install 3 apps · 60 KB",
            MultiInstall.pillLabel(listOf(app("a", 10240), app("b", 20480), app("c", 30720)), fmt),
        )
    }

    @Test fun overallProgressMapsAppSlice() {
        // Second app (base 100, weight 300): half done -> 250 of overall.
        assertEquals(100L, MultiInstall.overallDone(100, 300, 0, 1000))
        assertEquals(250L, MultiInstall.overallDone(100, 300, 500, 1000))
        assertEquals(400L, MultiInstall.overallDone(100, 300, 1000, 1000))
        // Over-report clamps inside the slice, never into the next app.
        assertEquals(400L, MultiInstall.overallDone(100, 300, 5000, 1000))
        assertEquals(100L, MultiInstall.overallDone(100, 300, 5, 0))
    }

    @Test fun summaryReportsInstalledAndFailed() {
        val s = MultiInstall.summary(listOf("A", "B"), listOf("C" to "INSTALL_FAILED_X"))
        assertTrue(s.startsWith("Installed 2 of 3 app(s): A, B"))
        assertTrue(s.contains("Failed: C (INSTALL_FAILED_X)"))
        assertEquals("Installed 1 of 1 app(s): A.", MultiInstall.summary(listOf("A"), emptyList()))
    }
}
