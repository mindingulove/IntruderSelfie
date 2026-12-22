package com.tharunbirla.intruderselfie

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.*
import org.junit.Test

class GalleryQualityTest {
    private fun picture(pixel: (Int, Int) -> Int) = Bitmap.createBitmap(
        IntArray(112 * 112) { pixel(it % 112, it / 112) }, 112, 112, Bitmap.Config.ARGB_8888)

    @Test fun flatAndSmallFaces() {
        val flat = picture { _, _ -> Color.GRAY }
        assertEquals("Blurry", faceIssue(flat))
        assertEquals("Small face", faceIssue(flat, 21f))
        assertEquals("Poor lighting", faceIssue(picture { _, _ -> Color.BLACK }))
    }

    @Test fun softEdgesWithNoiseAreNotSharpDetails() {
        val soft = picture { x, y ->
            val value = (60 + x + ((x + y) % 2) * 6)
            Color.rgb(value, value, value)
        }
        val detailed = picture { x, y -> if ((x / 5 + y / 6) % 2 == 0) Color.DKGRAY else Color.LTGRAY }
        assertEquals("Blurry", faceIssue(soft))
        assertNull(faceIssue(detailed))
    }

    @Test fun captionAndDrawingPatterns() {
        val caption = picture { x, y -> if (y < 16 && x % 6 < 3) Color.WHITE else Color.BLACK }
        assertEquals("Possible meme", graphicIssue(caption))
        val drawing = picture { x, _ -> if (x % 28 < 14) Color.LTGRAY else Color.BLUE }
        assertEquals("Possible drawing", graphicIssue(drawing))
    }

    @Test fun animalAndGraphicLabels() {
        assertEquals("Possible animal", labelIssue(mapOf("Dog" to .95f)))
        assertNull(labelIssue(mapOf("Dog" to .95f, "Person" to .90f)))
        assertEquals("Possible graphic", labelIssue(mapOf("Comics" to .75f, "Person" to .90f)))
        assertEquals("Possible graphic", labelIssue(mapOf("Screenshot" to .95f)))
    }

    @Test fun nonFaceWithSharpEdgesFailsLandmarkCheck() {
        val app = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val pattern = picture { x, y -> if ((x / 5 + y / 6) % 2 == 0) Color.DKGRAY else Color.LTGRAY }
        assertEquals("Uncertain human face", FaceEngine.cropIssue(app, pattern))
        sourceQuality(picture { x, y -> Color.rgb(x * 2, y * 2, 128) })
    }
}
