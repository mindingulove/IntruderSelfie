package com.tharunbirla.intruderselfie

import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AddSampleTest {
    @get:Rule val compose = createComposeRule()

    @Test fun galleryButtonPersistsOnlyTheChosenFaceAndReportsDuplicates() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = Files.createTempDirectory(app.cacheDir.toPath(), "sample-ui").toFile()
        val context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir(): File = dir
        }
        val image = Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888)
        val a = Candidate(floatArrayOf(.6f, .8f), image)
        val b = Candidate(floatArrayOf(0f, 1f), image)
        var faces = emptyList<Candidate>()
        fun awaitText(text: String) {
            compose.waitUntil(5000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        }
        try {
            FaceEngine.update(context, OWNER, null, listOf(Candidate(floatArrayOf(.28f, .96f), image)))
            compose.setContent {
                CompositionLocalProvider(LocalContext provides context) {
                    AddMySample(devicePhoto(3), onSaved = {}, scan = { _, _ -> faces })
                }
            }
            val action = compose.onNodeWithText("Me · Add sample")
            action.performClick()
            awaitText("No face detected. Try a clearer photo.")
            faces = listOf(a, b)
            action.performClick()
            awaitText("Which face is yours?")
            assertEquals(1, FaceEngine.profiles(context).getValue(OWNER).size)
            compose.onAllNodesWithContentDescription("Choose this face")[1].performClick()
            awaitText("Sample saved in Myself · 2 samples")
            assertArrayEquals(b.vector, FaceEngine.profiles(context).getValue(OWNER).last(), 0f)
            faces = listOf(b)
            action.performClick()
            awaitText("Already saved in Myself · 2 samples")
            faces = listOf(Candidate(floatArrayOf(1f, 0f), image))
            action.performClick()
            awaitText("Match too low. Sample not added.")
            assertEquals(2, FaceEngine.profiles(context).getValue(OWNER).size)
            faces = listOf(a)
            action.performClick()
            awaitText("Sample saved in Myself · 2 samples")
            assertArrayEquals(a.vector, FaceEngine.profiles(context).getValue(OWNER).last(), 0f)
        } finally { dir.deleteRecursively() }
    }
}
