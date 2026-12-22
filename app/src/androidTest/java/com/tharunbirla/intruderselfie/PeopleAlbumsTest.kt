package com.tharunbirla.intruderselfie

import android.net.Uri
import org.junit.Assert.*
import org.junit.Test

class PeopleAlbumsTest {
    @Test fun allShowsPendingAndUnmatchedAlongsideGroupedWithoutDuplicates() {
        val photos = (1..5).map { devicePhoto(it.toLong()) }
        val hidden = setOf(photos.last().markKey)
        val albums = peopleAlbums(photos, mapOf(photos[0].markKey to "Alex"),
            mapOf(photos[2].markKey to OWNER, photos[3].markKey to NOT_RECOGNIZED), hidden)
        val (loose, grouped) = gallerySections(photos.dropLast(1), albums)
        assertEquals(listOf(photos[1], photos[3]), loose)
        assertEquals(ungroupedPhotos(photos, albums, hidden), loose)
        assertEquals(listOf(photos[0], photos[2]), grouped)
        assertEquals(4, (loose + grouped).distinct().size)
    }

    @Test fun savingOneFaceOnlyReversesItsOwnRejection() {
        val a = devicePhoto(1)
        val b = devicePhoto(2)
        val rejected = setOf(rejectionKey(a, "Renée"), rejectionKey(b, "Renée"), rejectionKey(a, "Jo"))
        val left = restoreMatches(rejected, listOf(a), " RENEE ")
        assertEquals(setOf(rejectionKey(b, "Renée"), rejectionKey(a, "Jo")), left)
        assertEquals(left, restoreMatches(left, listOf(a), "Renée"))
    }

    @Test fun ungroupedIncludesPendingAndUnmatchedButNotHiddenOrNamed() {
        val photos = (1..5).map { CapturedPhoto(Uri.parse("content://test/$it"), it.toLong()) }
        val labels = mapOf(photos[0].markKey to "Alex")
        val matches = mapOf(photos[1].markKey to OWNER, photos[2].markKey to NOT_RECOGNIZED)
        val hidden = setOf(photos[3].markKey)
        val albums = peopleAlbums(photos, labels, matches, hidden)
        assertEquals(listOf(photos[2], photos[4]), ungroupedPhotos(photos, albums, hidden))
    }

    @Test fun singleFacesAndPhotosWithoutAFaceAppearOnlyOnce() {
        val ids = ungroupedIds((1L..9L).toList(), listOf(setOf(1L, 2L)),
            listOf(setOf(3L, 4L), setOf(5L), setOf(5L), setOf(1L)), setOf(6L, 7L))
        assertEquals(listOf(5L, 8L, 9L), ids)
    }

    @Test fun namesIgnoreSpacesCaseAndAccentsAcrossRecognizedAndLabeledPhotos() {
        val photos = (1..4).map { CapturedPhoto(Uri.parse("content://test/$it"), it.toLong()) }
        val labels = mapOf(photos[1].markKey to "José Silva", photos[2].markKey to "josesilva")
        val matches = mapOf(photos[0].markKey to "JOSÉ  SILVA", photos[3].markKey to "Jose Silvia")
        val albums = peopleAlbums(photos, labels, matches, emptySet())
        assertEquals(photos.take(3), albums["José Silva"])
        assertEquals(2, albums.size)
    }

    @Test fun manualLabelsOverrideRecognitionAndMergeByName() {
        val photos = (1..6).map { CapturedPhoto(Uri.parse("content://test/$it"), it.toLong()) }
        val names = listOf("Sam", "Other", "JOSE", NOT_RECOGNIZED, OWNER, "Alec")
        val automatic = photos.mapIndexed { i, photo -> photo.markKey to names[i] }.toMap()
        val manual = mapOf(photos[0].markKey to "José", photos[1].markKey to " jose ")
        val albums = peopleAlbums(photos, manual, automatic, setOf(photos[4].markKey))
        assertEquals(setOf("José", "Alec"), albums.keys)
        assertEquals(photos.take(3), albums["José"])
    }
}
