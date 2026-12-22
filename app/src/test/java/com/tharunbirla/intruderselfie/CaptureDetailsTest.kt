package com.tharunbirla.intruderselfie

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureDetailsTest {
    @Test fun acceptOnlyRecentFixes() {
        assertFalse(recentFix(-1))
        assertTrue(recentFix(0))
        assertTrue(recentFix(120_000))
        assertFalse(recentFix(120_001))
    }
}
