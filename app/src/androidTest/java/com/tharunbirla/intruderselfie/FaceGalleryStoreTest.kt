package com.tharunbirla.intruderselfie

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class FaceGalleryStoreTest {
    @Test fun capturedRecognitionSurvivesRestartAndGalleryGrouping() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = Files.createTempDirectory(app.cacheDir.toPath(), "capture-cache").toFile()
        val image = Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888)
        val face = Candidate(floatArrayOf(1f, 0f), image)
        val profiles = mapOf("Alex" to listOf(face.vector))
        val version = profileVersion(profiles)
        val media = mapOf(1L to "one", 2L to "two")
        try {
            FaceGalleryStore(dir).use { store ->
                store.stage(1, "one", listOf(face))
                store.predict(1, version, profiles, listOf(face))
                store.stage(2, "two", emptyList())
                store.predict(2, version, profiles, emptyList())
            }
            FaceGalleryStore(dir).use { store ->
                assertEquals("Alex" to null, store.predictions(version)[1L to "one"])
                assertEquals(NOT_RECOGNIZED to "No face detected", store.predictions(version)[2L to "two"])
                assertTrue(store.predictions(version + 1).isEmpty())
                assertEquals(mapOf(1L to "one"), store.pending(media))
                assertTrue(requireNotNull(store.savedFaces(2, "two")).isEmpty())
                val cached = requireNotNull(store.savedFaces(1, "one"))
                assertArrayEquals(face.vector, cached.single().vector, 0f)
                store.group(1, cached, store.groups())
                assertTrue(store.pending(media).isEmpty())
                assertEquals(1, store.groups().size)
                assertEquals("Alex", store.predictions(version)[1L to "one"]?.first)
                assertNull(store.savedFaces(1, "edited"))
                assertEquals(mapOf(1L to "edited"), store.pending(mapOf(1L to "edited")))
                assertTrue(store.predictions(version).isEmpty())
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun legacyPredictionDoesNotPretendFaceCropsExist() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = Files.createTempDirectory(app.cacheDir.toPath(), "legacy-prediction").toFile()
        val photo = devicePhoto(1).copy(timestamp = 123, stamp = "one")
        try {
            FaceGalleryStore(dir).use { store ->
                store.importTags(listOf(photo), mapOf(photo.markKey to OWNER), emptyMap(), 1)
                assertEquals(OWNER to null, store.predictions(1)[1L to "one"])
                assertNull(store.savedFaces(1, "one"))
                assertTrue(store.filteredPhotos().isEmpty())
                assertEquals(mapOf(1L to "one"), store.pending(mapOf(1L to "one")))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun predictionsRefreshWhenSamplesChange() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = Files.createTempDirectory(app.cacheDir.toPath(), "tags-test").toFile()
        try {
            val profiles = mapOf("Alex" to listOf(floatArrayOf(1f, 0f)))
            val tags = mapOf("one" to "Alex", "two" to NOT_RECOGNIZED)
            UnlockTagCache(dir, profiles).save(tags)
            assertEquals(tags, UnlockTagCache(dir, profiles).read(tags.keys))
            assertEquals(mapOf("one" to "Alex"), UnlockTagCache(dir, profiles).read(setOf("one")))
            val added = profiles + (OWNER to listOf(floatArrayOf(0f, 1f)))
            assertTrue(UnlockTagCache(dir, added).read(tags.keys).isEmpty())
            assertEquals(OWNER, matchFaces(added, listOf(floatArrayOf(0f, 1f))).tag)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun detachOnePersonWithoutRemovingAnotherOrRejoiningOnRefresh() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = Files.createTempDirectory(app.cacheDir.toPath(), "detach-test").toFile()
        val image = Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888)
        val a = Candidate(floatArrayOf(1f, 0f), image)
        val b = Candidate(floatArrayOf(0f, 1f), image)
        val detected = listOf(DetectedFace(a, "Ana María"), DetectedFace(b, "Alex"))
        assertSame(b, coverFace(detected, "Alex"))
        assertSame(a, coverFace(detected, "ANAMARIA"))
        assertNull(coverFace(detected, "Other"))
        try {
            FaceGalleryStore(dir).use { store ->
                val groups = store.groups()
                store.save(1L, "1", listOf(a, b), groups)
                store.save(2L, "2", listOf(a, b), groups)
                store.save(3L, "3", listOf(a), groups)
                val first = groups.values.first()
                store.detach(first.groupId, setOf(1L, 3L))
            }
            FaceGalleryStore(dir).use { store ->
                assertTrue(store.pending(mapOf(1L to "1", 2L to "2", 3L to "3")).isEmpty())
                val groups = store.groups()
                assertEquals(2, groups.keys.count { it < 0L })
                assertEquals(setOf(1L, 2L), groups.values.single { it.vector.contentEquals(b.vector) }.photoIds)
                store.save(4L, "4", listOf(a), groups)
                assertEquals(setOf(2L, 4L), groups.values.single { it.groupId > 0L &&
                    it.vector.contentEquals(a.vector) }.photoIds)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun restartChangesAndRemoval() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = Files.createTempDirectory(app.cacheDir.toPath(), "gallery-test").toFile()
        val face = Candidate(floatArrayOf(1f, 0f), Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888))
        val library = mapOf(1L to "a", 2L to "b", 3L to "c")
        try {
            FaceGalleryStore(dir).use { store ->
                assertEquals(library, store.pending(library))
                val groups = store.groups()
                store.save(1, "a", listOf(face), groups)
                store.save(2, "b", emptyList(), groups)
                store.save(3, "c", listOf(face), groups)
            }
            FaceGalleryStore(dir).use { store ->
                assertTrue(store.pending(library).isEmpty())
                assertEquals(mapOf(2L to "No face detected"), store.filteredPhotos())
                val restored = store.groups().values.single()
                assertEquals(2, restored.count)
                assertArrayEquals(face.vector, restored.vector, 0f)
                val changed = mapOf(2L to "edited", 4L to "added")
                assertEquals(changed, store.pending(changed + (3L to "c")))
                assertEquals(1, store.groups().values.single().count)
                store.clear()
                assertTrue(store.groups().isEmpty())
                assertEquals(library, store.pending(library))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun similarFacesInOnePhotoKeepSeparateCrops() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = Files.createTempDirectory(app.cacheDir.toPath(), "multiple-test").toFile()
        val image = Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888)
        val a = Candidate(floatArrayOf(1f, 0f), image)
        val b = Candidate(floatArrayOf(.6f, .8f), image)
        try {
            FaceGalleryStore(dir).use { store ->
                val groups = store.groups()
                store.save(1, "a", listOf(a, b), groups)
                assertEquals(2, store.groups().values.count { it.count == 1 })
                store.save(2, "b", listOf(a), groups)
                val solo = store.groups().values.single { it.count == 1 }
                assertEquals(setOf(1L), solo.photoIds)
                assertArrayEquals(b.vector, solo.vector, 0f)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun namedGroupSurvivesFilteredCoverAndRestart() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = Files.createTempDirectory(app.cacheDir.toPath(), "saved-group").toFile()
        val image = Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888)
        val original = Candidate(floatArrayOf(1f, 0f), image, issue = "Blurry")
        val replacement = Candidate(floatArrayOf(.6f, .8f), image)
        try {
            FaceGalleryStore(dir).use { store ->
                val groups = store.groups()
                store.save(1, "a", listOf(original), groups)
                store.save(2, "b", listOf(replacement), groups)
            }
            FaceGalleryStore(dir).use { store ->
                val group = store.groups().values.single()
                assertArrayEquals(replacement.vector, group.vector, 0f)
                val selected = requireNotNull(indexedFace(dir, group.groupId, 1L))
                assertArrayEquals(original.vector, selected.vector, 0f)
                assertEquals(setOf(1L), selected.photoIds)
                assertNull(indexedFace(dir, group.groupId, 3L))
                val profiles = mapOf("Alex" to listOf(original.vector))
                assertEquals("Alex", store.enrolledGroups(profiles)[group.groupId])
                assertEquals(setOf(1L, 2L), group.photoIds)
                assertTrue(store.enrolledGroups(emptyMap()).isEmpty())
            }
        } finally { dir.deleteRecursively() }
    }
}
