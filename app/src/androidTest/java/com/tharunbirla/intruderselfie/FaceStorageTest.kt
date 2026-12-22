package com.tharunbirla.intruderselfie

import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class FaceStorageTest {
    @Test fun gallerySamplesSurviveScanLimitAndUnlinkIndividually() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = Files.createTempDirectory(app.cacheDir.toPath(), "linked-test").toFile()
        val context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir(): File = dir
        }
        val image = Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888)
        fun sample(i: Int) = Candidate(floatArrayOf(i.toFloat(), 1f), image)
        try {
            FaceEngine.enrollSample(context, OWNER, sample(1), "one")
            FaceEngine.enrollSample(context, OWNER, sample(1), "one")
            FaceEngine.enrollSample(context, OWNER, sample(2), "two")
            FaceEngine.update(context, OWNER, null, (3..15).map(::sample))
            val saved = FaceEngine.profiles(context).getValue(OWNER)
            assertEquals(14, saved.size)
            assertEquals(14, FaceEngine.thumbnails(context).getValue(OWNER).size)
            assertTrue(saved.any { it.contentEquals(sample(1).vector) })
            FaceEngine.unlinkOwnerPhotos(context, setOf("one"))
            val remaining = FaceEngine.profiles(context).getValue(OWNER)
            assertEquals(13, remaining.size)
            assertFalse(remaining.any { it.contentEquals(sample(1).vector) })
            assertTrue(remaining.any { it.contentEquals(sample(2).vector) })
        } finally { dir.deleteRecursively() }
    }

    @Test fun combineExistingAliasesAndNewSamples() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = Files.createTempDirectory(app.cacheDir.toPath(), "alias-test").toFile()
        val context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir(): File = dir
        }
        try {
            File(dir, "faces.json").writeText("""{"Ana María":[[1,0]],"ANAMARIA":[[0,1]]}""")
            assertEquals(2, FaceEngine.profiles(context).values.single().size)
            val face = Candidate(floatArrayOf(0.6f, 0.8f), Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888))
            FaceEngine.update(context, "ana   MARIA", null, listOf(face))
            assertEquals(3, FaceEngine.profiles(context).values.single().size)
            assertEquals(3, FaceEngine.thumbnails(context).values.single().size)
            FaceEngine.rename(context, "ANAMARIA", "Ana Maria")
            assertEquals(setOf("Ana Maria"), FaceEngine.profiles(context).keys)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun legacyProfilesAndSampleReassignment() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = Files.createTempDirectory(app.cacheDir.toPath(), "face-test").toFile()
        val context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir(): File = dir
        }
        try {
            File(dir, "faces.json").writeText("""{"Me":[[1,0]]}""")
            val face = Candidate(floatArrayOf(0f, 1f), Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888))
            FaceEngine.update(context, "Alex", null, listOf(face))
            assertEquals("Alex", FaceEngine.profiles(context).match(face.vector))
            assertNotNull(FaceEngine.thumbnails(context)["Alex"]!!.single())
            FaceEngine.rename(context, "Alex", OWNER)
            assertEquals(setOf(OWNER), FaceEngine.profiles(context).keys)
            assertEquals(2, FaceEngine.profiles(context)[OWNER]!!.size)
            FaceEngine.removeSample(context, OWNER, 1, "Chris")
            assertEquals("Chris", FaceEngine.profiles(context).match(face.vector))
            FaceEngine.removeSample(context, "Chris", 0)
            assertEquals(1, FaceEngine.profiles(context)[OWNER]!!.size)
            assertNull(FaceEngine.profiles(context).match(face.vector))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun bundledModelsHandleBlankFrames() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val bitmap = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888)
        assertTrue(FaceEngine.scan(app, bitmap).isEmpty())
        FaceMesh(app).use { assertNull(it.landmarks(bitmap)) }
    }
}
