package com.shivrajtode.superflasher

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * vc46: every tab/screen/picker must open at the TOP, never in the
 * middle. rememberScrollState()/rememberLazyListState() are saveable,
 * so inside key(screenKey) tab switching the old offset was restored
 * on re-entry (Storage, APK install, Sideload picker, ...).
 */
class ScrollTopTest {

    private fun uiDir(): File {
        val a = File("app/src/main/java/com/shivrajtode/superflasher/ui")
        if (a.isDirectory) return a
        return File("src/main/java/com/shivrajtode/superflasher/ui")
    }

    @Test
    fun noSaveableScrollStateAnywhere() {
        val offenders = uiDir().listFiles { f -> f.extension == "kt" }!!
            .filter { f ->
                f.readText().lines().any { line ->
                    val code = line.trim()
                    !code.startsWith("*") && !code.startsWith("//") &&
                        (code.contains("rememberScrollState(") ||
                            code.contains("rememberLazyListState("))
                }
            }
            .map { it.name }
        assertTrue("saveable scroll state restores middle: $offenders", offenders.isEmpty())
    }

    @Test
    fun folderAndSearchListsResetToTop() {
        val all = uiDir().listFiles { f -> f.extension == "kt" }!!
            .joinToString("\n") { it.readText() }
        // Folder change / search / filter = new content = top.
        listOf(
            "resetKey = dir.absolutePath",          // picker + storage
            "resetKey = root.name",                 // target Files
            "resetKey = archive.absolutePath",      // archive viewer
            "resetKey = query",                     // installed apps / app manager
            "resetKey = section",                   // console
        ).forEach { needle ->
            assertTrue("missing $needle", all.contains(needle))
        }
        // Fresh Tools tab tap = top; back from a tool keeps position.
        assertTrue(all.contains("UiMemory.scroll.remove(\"tools\")"))
        assertFalse(all.contains("initial = UiMemory.scroll[\"wireless\"]"))
    }
}
