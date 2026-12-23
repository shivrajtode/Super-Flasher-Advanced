package com.shivrajtode.superflasher

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * vc52: no AI-slop look, no transparent-rectangle touch box, Search
 * never auto-opens, opening anything animates.
 */
class DesignPolishTest {

    private fun uiDir(): File {
        val a = File("app/src/main/java/com/shivrajtode/superflasher/ui")
        if (a.isDirectory) return a
        return File("src/main/java/com/shivrajtode/superflasher/ui")
    }

    private fun allUi(): String =
        uiDir().listFiles { f -> f.extension == "kt" }!!
            .joinToString("\n") { it.readText() }

    @Test
    fun noBareClickableRectangleRipple() {
        // Bare .clickable draws a rectangular ripple; rows must use the
        // clipped appClickable. Theme.kt defines it, App.kt has one
        // indication=null scrim tap.
        val offenders = uiDir().listFiles { f -> f.extension == "kt" }!!
            .filter { it.name !in setOf("Theme.kt", "App.kt") }
            .filter { f ->
                f.readText().lines().any { line ->
                    val code = line.trim()
                    !code.startsWith("*") && !code.startsWith("//") &&
                        code.contains(".clickable")
                }
            }
            .map { it.name }
        assertTrue("bare clickable rectangle: $offenders", offenders.isEmpty())
        val theme = File(uiDir(), "Theme.kt").readText()
        assertTrue(theme.contains("clip(RoundedCornerShape(14.dp)).clickable"))
    }

    @Test
    fun searchSectionNeverAutoOpens() {
        val all = allUi()
        assertTrue(all.contains("var wirelessOpenSection: String? = null"))
        assertFalse(all.contains("wirelessOpenSection: String? = \"search\""))
        assertTrue(all.contains(
            "var openSection by remember { mutableStateOf<String?>(null) }"))
    }

    @Test
    fun openingsAnimate() {
        val all = allUi()
        // Section expand/collapse + rotating chevron.
        assertTrue(all.contains("expandVertically"))
        assertTrue(all.contains("shrinkVertically"))
        assertTrue(all.contains("animateContentSize"))
        assertTrue(all.contains("Modifier.rotate(chevron)"))
        // Every screen opening animates, not only tab switches.
        val app = File(uiDir(), "App.kt").readText()
        assertTrue(app.contains("val progress = remember { Animatable(0f) }"))
        assertFalse(app.contains("if (tab != previousTab) Animatable"))
    }
}
