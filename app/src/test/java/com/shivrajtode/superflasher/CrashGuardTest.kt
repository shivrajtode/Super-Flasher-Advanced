package com.shivrajtode.superflasher

import com.shivrajtode.superflasher.core.CrashGuard
import org.junit.Assert.assertEquals
import org.junit.Test

class CrashGuardTest {
    @Test fun noSuggestionBelowTwoCrashes() {
        assertEquals(CrashGuard.Decision.NONE, CrashGuard.decision(0, 0, true))
        assertEquals(CrashGuard.Decision.NONE, CrashGuard.decision(1, 0, true))
    }
    @Test fun suggestsAtTwoAutoOffAtThree() {
        assertEquals(CrashGuard.Decision.SUGGEST_TURN_OFF, CrashGuard.decision(2, 0, true))
        assertEquals(CrashGuard.Decision.AUTO_TURN_OFF, CrashGuard.decision(3, 0, true))
        assertEquals(CrashGuard.Decision.AUTO_TURN_OFF, CrashGuard.decision(5, 2, true))
    }
    @Test fun dismissedOrBlurAlreadyOffStaysQuiet() {
        assertEquals(CrashGuard.Decision.NONE, CrashGuard.decision(2, 2, true))
        assertEquals(CrashGuard.Decision.NONE, CrashGuard.decision(9, 0, false))
    }
}
