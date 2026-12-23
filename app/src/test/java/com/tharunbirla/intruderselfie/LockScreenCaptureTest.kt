package com.tharunbirla.intruderselfie

import org.junit.Assert.*
import org.junit.Test

class LockScreenCaptureTest {
    @Test fun clearFaceNeedsNoRetry() {
        val shots = SelfieSelection<String>()
        assertEquals("first", shots.choose("first", null, true))
        assertNull(shots.original)
    }

    @Test fun betterSecondShotReplacesFirst() {
        val shots = SelfieSelection<String>()
        assertNull(shots.choose("first", "Blurry", true))
        assertEquals("Blurry", shots.reason)
        assertEquals("second", shots.choose("second", null, true))
    }

    @Test fun threeFailedRetriesRetainOriginal() {
        val shots = SelfieSelection<String>()
        assertNull(shots.choose("first", "No face detected", true))
        assertEquals("first", shots.original)
        assertNull(shots.choose("second", "Blurry", true))
        assertNull(shots.choose("third", "Poor lighting", true))
        assertEquals("first", shots.choose("fourth", "Blurry", true))
        assertEquals(4, shots.count)
    }

    @Test fun usableThirdOrFourthShotStopsRetries() {
        for (last in 3..4) {
            val shots = SelfieSelection<Int>()
            for (i in 1 until last) assertNull(shots.choose(i, "Blurry", true))
            assertEquals(last, shots.choose(last, null, true))
            assertEquals(last, shots.count)
        }
    }

    @Test fun interruptedRetryKeepsFirst() {
        val shots = SelfieSelection<String>()
        assertNull(shots.choose("first", "Blurry", true))
        assertEquals("first", shots.choose("second", "No face detected", false))
    }

    @Test fun noRetryOnceScreenTurnsOff() {
        assertEquals("first", SelfieSelection<String>().choose("first", "Blurry", false))
    }

    @Test fun wakingWithoutUnlockIsNotAFailedPassword() {
        val cycle = LockScreenCapture<String>(100)
        cycle.accept("jpeg")
        assertNull(cycle.take())
        assertFalse(cycle.needsFrame())
        cycle.resolve(200, false)
        assertEquals(UnlockEvent(200, UnlockStatus.NOT_UNLOCKED) to "jpeg", cycle.take())
        assertNull(cycle.take())
    }

    @Test fun failedThenUnlockedKeepsBothFailuresAndOnlyOneFrame() {
        val cycle = LockScreenCapture<String>(100)
        cycle.failed(110)
        cycle.failed(115)
        cycle.resolve(120, true)
        cycle.resolve(130, false)
        cycle.accept("jpeg")
        assertEquals(UnlockEvent(120, UnlockStatus.UNLOCKED) to "jpeg", cycle.take())
        assertEquals(listOf(110L, 115L), cycle.failures)
        assertFalse(cycle.needsFrame())
    }

    @Test fun failureFollowedByScreenOffKeepsFailureTime() {
        val cycle = LockScreenCapture<String>(100)
        cycle.failed(150)
        cycle.resolve(200, false)
        assertEquals(UnlockEvent(150, UnlockStatus.FAILED), cycle.outcome)
        assertFalse(cycle.needsFrame())
    }

    @Test fun blockedCameraCanRetryOnceAfterUnlock() {
        val cycle = LockScreenCapture<String>(100)
        cycle.inFlight = true
        cycle.resolve(110, true)
        assertFalse(cycle.needsFrame())
        cycle.inFlight = false
        assertTrue(cycle.needsFrame())
        cycle.triedAfterUnlock = true
        assertFalse(cycle.needsFrame())
    }
}
