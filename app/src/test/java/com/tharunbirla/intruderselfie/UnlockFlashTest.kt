package com.tharunbirla.intruderselfie

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnlockFlashTest {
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
