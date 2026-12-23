package com.shivrajtode.superflasher

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.shivrajtode.superflasher.ui.recognizableScheme
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

/** vc51: cards/sections must be recognizable fast in white, dark, AMOLED. */
class ThemeContrastTest {
    private fun contrast(a: Color, b: Color): Float {
        val la = a.luminance() + 0.05f
        val lb = b.luminance() + 0.05f
        return max(la, lb) / min(la, lb)
    }

    @Test fun whiteCardsSeparateFromPage() {
        val s = recognizableScheme(lightColorScheme(), dark = false, amoled = false)
        // Page is visibly darker than the white card surface.
        assertTrue(s.background.luminance() < s.surfaceContainerLow.luminance() - 0.03f)
        assertTrue(contrast(s.onSurface, s.surfaceContainerLow) > 7f)
        assertTrue(contrast(s.onSurfaceVariant, s.surfaceContainerLow) > 4.5f)
        // vc55: white theme reverted to clean neutral white/grey —
        // user's recognizability complaint was black + AMOLED only.
        // No warm peach/cream tint: channels stay near-equal.
        listOf(s.background, s.surface, s.surfaceContainerLowest, s.surfaceContainerLow,
            s.surfaceContainer, s.surfaceContainerHigh, s.surfaceContainerHighest,
            s.surfaceVariant).forEach {
            assertTrue(kotlin.math.abs(it.red - it.blue) < 0.03f)
            assertTrue(it.blue > 0.90f)
        }
        assertTrue(s.surface == Color.White)
        assertTrue(s.surfaceContainerLow == Color.White)
        // Border token is clearly darker than the card it outlines.
        assertTrue(s.outlineVariant.luminance() < s.surfaceContainerLow.luminance() - 0.15f)
    }

    @Test fun darkCardsSeparateFromPage() {
        val s = recognizableScheme(darkColorScheme(), dark = true, amoled = false)
        // vc55: proper DARK tonal cards, never light grey-white blocks.
        listOf(s.background, s.surface, s.surfaceContainerLow, s.surfaceContainer,
            s.surfaceContainerHigh, s.surfaceContainerHighest).forEach {
            assertTrue(it.luminance() < 0.05f)
        }
        assertTrue(s.surfaceContainerLow.luminance() > s.background.luminance() + 0.003f)
        assertTrue(s.surfaceContainerHigh.luminance() > s.surfaceContainerLow.luminance())
        assertTrue(contrast(s.onSurface, s.surfaceContainerLow) > 7f)
        assertTrue(contrast(s.onSurfaceVariant, s.surfaceContainerLow) > 4.5f)
        assertTrue(s.outlineVariant.luminance() > s.surfaceContainerLow.luminance() + 0.03f)
    }

    @Test fun amoledCardsAreNotPureBlack() {
        val s = recognizableScheme(darkColorScheme(), dark = true, amoled = true)
        assertTrue(s.background == Color.Black)
        // vc55: AMOLED cards dark tonal, not light grey-white.
        listOf(s.surfaceContainerLow, s.surfaceContainer, s.surfaceContainerHigh,
            s.surfaceContainerHighest).forEach { assertTrue(it.luminance() < 0.03f) }
        assertTrue(s.surfaceContainerLow.luminance() > 0.003f)
        assertTrue(s.surfaceContainerHigh.luminance() > s.surfaceContainerLow.luminance())
        assertTrue(contrast(s.onSurfaceVariant, s.surfaceContainerLow) > 4.5f)
        assertTrue(s.outlineVariant.luminance() > s.surfaceContainerLow.luminance() + 0.03f)
    }
}
