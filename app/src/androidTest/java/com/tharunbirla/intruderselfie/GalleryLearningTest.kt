package com.tharunbirla.intruderselfie

import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class GalleryLearningTest {
    @Test fun strongMatchesAreSeparateAndDeletionSticks() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = Files.createTempDirectory(app.cacheDir.toPath(), "automatic").toFile()
        val context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir(): File = dir
            override fun getSharedPreferences(name: String, mode: Int) =
                app.getSharedPreferences(dir.name, mode)
        }
        val prefs = context.getSharedPreferences(AppConstants.PREFS_NAME, 0)
        val image = Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888)
        val seed = Candidate(floatArrayOf(1f, 0f), image)
        val high = Candidate(floatArrayOf(.8f, .6f), image)
        val low = Candidate(floatArrayOf(.6f, .8f), image)
        try {
            FaceEngine.update(context, OWNER, null, listOf(seed))
            prefs.edit().putString("label:${devicePhoto(1).markKey}", OWNER)
                .putString("label:${devicePhoto(2).markKey}", OWNER)
                .putString("label:${devicePhoto(3).markKey}", "Other").apply()
            FaceGalleryStore(dir).use { store ->
                val groups = store.groups()
                store.save(1L, "a", listOf(high), groups)
                store.save(2L, "b", listOf(low), groups)
                store.save(3L, "c", listOf(high.copy(vector = floatArrayOf(.8f, -.6f))), groups)
                store.save(4L, "d", listOf(high.copy(issue = "Blurry")), groups)
                fun learn(): List<Candidate> {
                    val learning = GalleryLearning(FaceEngine.profiles(context, true), prefs)
                    store.collectHighMatches(learning)
                    return learning.samples
                }
                val additions = learn()
                assertEquals(setOf(1L), additions.single().photoIds)
                FaceEngine.replaceAutomatic(context, FaceEngine.revision.value, additions)
                assertEquals(2, FaceEngine.profiles(context).getValue(OWNER).size)
                assertEquals(1, FaceEngine.profiles(context, true).getValue(OWNER).size)
                assertEquals(setOf(1), FaceEngine.automaticIndices(context))
                val revision = FaceEngine.revision.value
                FaceEngine.replaceAutomatic(context, revision, learn())
                assertEquals(revision, FaceEngine.revision.value)
                FaceEngine.removeSample(context, OWNER, 1)
                assertTrue(learn().isEmpty())
            }
        } finally {
            app.deleteSharedPreferences(dir.name)
            dir.deleteRecursively()
        }
    }
}
