package com.tharunbirla.intruderselfie

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnlockFlashTest {
    @Test fun brightnessFallsAsAmbientLightRises() {
        assertTrue(flashStrength(0f) == 1f)
        assertTrue(flashStrength(1f) == 1f)
        assertTrue(flashStrength(1f) > flashStrength(5f))
        assertTrue(flashStrength(5f) > flashStrength(9f))
        assertTrue(flashStrength(9.9f) > 0f)
        assertTrue(flashStrength(10f) == 0f)
        assertTrue(flashStrength(null) == 0f)
        assertTrue(flashStrength(Float.NaN) == 0f)
    }

    @Test fun shortWarmupKeepsTimeForLowLightExposure() {
        assertTrue(selfieWarmupMs(2f, true) == 120L)
        assertTrue(selfieWarmupMs(null, true) == 120L)
        assertTrue(selfieWarmupMs(12f, true) == 65L)
        assertTrue(selfieWarmupMs(2f, false) == 65L)
    }

    @Test fun onlyFlashBelowTenLux() {
        assertTrue(isLowLight(0f))
        assertTrue(isLowLight(9.99f))
        assertFalse(isLowLight(10f))
        assertFalse(isLowLight(100f))
    }

    @Test fun skipMissingOrInvalidReadings() {
        assertFalse(isLowLight(null))
        assertFalse(isLowLight(-1f))
        assertFalse(isLowLight(Float.NaN))
    }
}
