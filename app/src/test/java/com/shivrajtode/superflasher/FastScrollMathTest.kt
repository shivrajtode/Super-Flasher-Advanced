package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.ui.FastScrollMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** vc53: thumb must sit at the very bottom when scrolled to the end. */
class FastScrollMathTest {
    @Test fun bottomIsExactlyOne() {
        // user's case: 20 files, 8 visible, scrolled to the last page.
        // Old math gave 12/19 = 0.63 (thumb stuck in the middle).
        val f = FastScrollMath.lazyFraction(
            firstVisibleIndex = 12, firstVisibleOffsetPx = 0,
            avgItemPx = 100f, total = 20, viewportPx = 800,
            canScrollBackward = true, canScrollForward = false,
        )
        assertEquals(1f, f, 0.0001f)
    }

    @Test fun topIsExactlyZero() {
        val f = FastScrollMath.lazyFraction(
            firstVisibleIndex = 0, firstVisibleOffsetPx = 0,
            avgItemPx = 100f, total = 20, viewportPx = 800,
            canScrollBackward = false, canScrollForward = true,
        )
        assertEquals(0f, f, 0.0001f)
    }

    @Test fun middleIsProportional() {
        // Half the scrollable distance: content 2000, viewport 800,
        // maxScroll 1200, scrolled 600 -> 0.5.
        val f = FastScrollMath.lazyFraction(
            firstVisibleIndex = 6, firstVisibleOffsetPx = 0,
            avgItemPx = 100f, total = 20, viewportPx = 800,
            canScrollBackward = true, canScrollForward = true,
        )
        assertEquals(0.5f, f, 0.0001f)
        assertEquals(0.5f, FastScrollMath.fractionFromPixels(600f, 1200f), 0.0001f)
        assertEquals(1f, FastScrollMath.fractionFromPixels(9999f, 1200f), 0.0001f)
    }

    @Test fun thumbFlushAtBothEnds() {
        val track = 1000
        val thumb = FastScrollMath.thumbHeightPx(track, 0.4f, 48f)
        assertEquals(400f, thumb, 0.01f)
        assertEquals(0f, FastScrollMath.thumbOffsetPx(0f, track, thumb), 0.01f)
        // Bottom: thumb bottom edge == track bottom.
        assertEquals(
            track.toFloat(),
            FastScrollMath.thumbOffsetPx(1f, track, thumb) + thumb, 0.01f,
        )
        // Minimum thumb still flush at the bottom.
        val minThumb = FastScrollMath.thumbHeightPx(track, 0.01f, 144f)
        assertEquals(144f, minThumb, 0.01f)
        assertEquals(
            track.toFloat(),
            FastScrollMath.thumbOffsetPx(1f, track, minThumb) + minThumb, 0.01f,
        )
    }

    @Test fun dragMappingMatchesThumb() {
        val track = 1000
        val thumb = 400f
        // Pointer at thumb centre when thumb is at top/bottom.
        assertEquals(0f, FastScrollMath.dragFraction(200f, track, thumb), 0.0001f)
        assertEquals(1f, FastScrollMath.dragFraction(800f, track, thumb), 0.0001f)
        assertEquals(0.5f, FastScrollMath.dragFraction(500f, track, thumb), 0.0001f)
        // Round trip: offset -> centre -> fraction.
        for (f in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            val centre = FastScrollMath.thumbOffsetPx(f, track, thumb) + thumb / 2f
            assertEquals(f, FastScrollMath.dragFraction(centre, track, thumb), 0.0001f)
        }
    }

    @Test fun dragToBottomLandsOnLastPage() {
        assertEquals(12, FastScrollMath.indexForFraction(1f, total = 20, visible = 8))
        assertEquals(0, FastScrollMath.indexForFraction(0f, total = 20, visible = 8))
        assertEquals(6, FastScrollMath.indexForFraction(0.5f, total = 20, visible = 8))
        assertEquals(0, FastScrollMath.indexForFraction(1f, total = 0, visible = 8))
    }

    @Test fun thumbHeightProportional() {
        assertEquals(0.4f, FastScrollMath.thumbHeightFraction(800f, 2000f), 0.0001f)
        assertTrue(FastScrollMath.thumbHeightFraction(800f, 100000f) >= 0.08f)
        assertEquals(1f, FastScrollMath.thumbHeightFraction(800f, 800f), 0.0001f)
    }
}
