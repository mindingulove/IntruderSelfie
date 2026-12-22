package com.tharunbirla.intruderselfie

import org.junit.Assert.*
import org.junit.Test

class FaceEngineTest {
    private val me = floatArrayOf(1f, 0f, 0f, 0f)
    private val glasses = floatArrayOf(0f, 1f, 0f, 0f)
    private val friend = floatArrayOf(0f, 0f, 1f, 0f)
    private val unknown = floatArrayOf(0f, 0f, 0f, 1f)
    private val people = mapOf(OWNER to listOf(me, glasses), "Alex" to listOf(friend))

    @Test fun onlyStrongUnambiguousMatchesCanBecomeSamples() {
        assertNull(people.sampleScore(floatArrayOf(.64f, 0f, 0f, .768f)))
        assertNotNull(people.sampleScore(floatArrayOf(.8f, 0f, 0f, .6f)))
        assertNull(people.sampleScore(floatArrayOf(.72f, 0f, .694f, 0f)))
        assertNull(emptyMap<String, List<FloatArray>>().sampleScore(me))
    }

    @Test fun ownerSamplesSuppressAlerts() {
        for (sample in listOf(me, glasses)) {
            assertEquals(FaceResult(OWNER, tag = OWNER), matchFaces(people, listOf(sample)))
        }
    }

    @Test fun otherFacesTriggerEvenBesideOwner() {
        assertEquals(FaceResult("Alex", "Alex detected", "Alex"), matchFaces(people, listOf(friend)))
        assertEquals(FaceResult("Me, Unknown", "Unrecognized face detected", OWNER), matchFaces(people, listOf(me, unknown)))
    }

    @Test fun notificationsNameOtherPeopleAndCountUnknowns() {
        assertEquals("Alex and an unrecognized face detected",
            matchFaces(people, listOf(me, friend, unknown)).alertTitle)
        assertEquals("Alex and Jo detected", faceAlertTitle(listOf(OWNER, "Alex", "Jo", "ALEX")))
        assertEquals("2 unrecognized faces detected", faceAlertTitle(listOf(null, null)))
        assertNull(faceAlertTitle(listOf(OWNER)))
    }

    @Test fun noAlertWithoutFaceOrOwnerProfile() {
        assertFalse(matchFaces(people, emptyList()).alert)
        assertFalse(matchFaces(people - OWNER, listOf(unknown)).alert)
    }

    @Test fun galleryShowsBestMatchOrFallback() {
        val weak = floatArrayOf(0.5f, 0f, 0f, 0.866f)
        assertEquals("Alex", matchFaces(people, listOf(weak, friend)).tag)
        assertEquals(NOT_RECOGNIZED, matchFaces(people, listOf(unknown)).tag)
        assertEquals(NOT_RECOGNIZED, matchFaces(people, emptyList()).tag)
    }

    @Test fun scanRequiresDifferentViews() {
        assertTrue(poseMatches(0, 0.02f))
        assertFalse(poseMatches(1, 0.02f))
        assertTrue(poseMatches(1, 0.3f))
        assertFalse(poseMatches(2, 0.3f))
        assertTrue(poseMatches(2, -0.3f))
    }
}
