package com.tharunbirla.intruderselfie

import org.junit.Assert.*
import org.junit.Test

class FaceEngineTest {
    private val me = floatArrayOf(1f, 0f, 0f, 0f)
    private val glasses = floatArrayOf(0f, 1f, 0f, 0f)
    private val friend = floatArrayOf(0f, 0f, 1f, 0f)
    private val unknown = floatArrayOf(0f, 0f, 0f, 1f)
    private val people = mapOf(OWNER to listOf(me, glasses), "Alex" to listOf(friend))

    @Test fun ownerSamplesSuppressAlerts() {
        for (sample in listOf(me, glasses)) {
            assertEquals(FaceResult(OWNER), matchFaces(people, listOf(sample)))
        }
    }

    @Test fun otherFacesTriggerEvenBesideOwner() {
        assertEquals(FaceResult("Alex", true), matchFaces(people, listOf(friend)))
        assertEquals(FaceResult("Me, Unknown", true), matchFaces(people, listOf(me, unknown)))
    }

    @Test fun noAlertWithoutFaceOrOwnerProfile() {
        assertFalse(matchFaces(people, emptyList()).alert)
        assertFalse(matchFaces(people - OWNER, listOf(unknown)).alert)
    }

    @Test fun scanRequiresDifferentViews() {
        assertTrue(poseMatches(0, 0.02f))
        assertFalse(poseMatches(1, 0.02f))
        assertTrue(poseMatches(1, 0.3f))
        assertFalse(poseMatches(2, 0.3f))
        assertTrue(poseMatches(2, -0.3f))
    }
}
