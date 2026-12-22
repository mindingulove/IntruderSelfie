package com.tharunbirla.intruderselfie

import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import kotlin.math.abs
import kotlin.math.min

// Visual heuristics for gallery suggestions only. Never discard captures or change alerts.
internal fun faceIssue(face: Bitmap, side: Float = 112f): String? {
    if (side < 64f) return "Small face"
    val pixels = IntArray(face.width * face.height)
    face.getPixels(pixels, 0, face.width, 0, 0, face.width, face.height)
    val gray = pixels.mapToGray()
    var total = 0L
    var laplacian = 0L
    var clipped = 0
    var detailedEdges = 0
    var eyeEdges = 0
    var count = 0
    val w = face.width
    for (y in face.height / 4 until face.height * 3 / 4) {
        for (x in w / 4 until w * 3 / 4) {
            val i = y * w + x
            val value = gray[i]
            total += value
            if (value < 10 || value > 245) clipped++
            val lap = 4 * value - gray[i - 1] - gray[i + 1] - gray[i - w] - gray[i + w]
            // Limit the influence of isolated noise and JPEG block boundaries.
            laplacian += min(lap * lap, 4096)
            val edge = maxOf(abs(gray[i - 1] - gray[i + 1]), abs(gray[i - w] - gray[i + w]))
            if (edge >= 25 && abs(lap) >= 10) {
                detailedEdges++
                if (y in face.height / 3..face.height / 2) eyeEdges++
            }
            count++
        }
    }
    return when {
        total < 23L * count || total > 237L * count || clipped > count * .65 -> "Poor lighting"
        laplacian < 105L * count || detailedEdges < count * .04 ||
            eyeEdges < count * .008 -> "Blurry"
        else -> null
    }
}

private fun IntArray.mapToGray() = IntArray(size) { i ->
    val c = this[i]
    ((c shr 16 and 255) * 77 + (c shr 8 and 255) * 150 + (c and 255) * 29) shr 8
}

// Look for flat-color shapes with hard outlines, or repeated high contrast
// lettering in caption bands. A photo-based meme without captions may pass.
internal fun graphicIssue(source: Bitmap): String? {
    val scale = min(1f, 360f / maxOf(source.width, source.height))
    val w = (source.width * scale).toInt()
    val h = (source.height * scale).toInt()
    if (w < 60 || h < 60) return null
    val pixels = IntArray(w * h)
    Bitmap.createScaledBitmap(source, w, h, true).getPixels(pixels, 0, w, 0, 0, w, h)
    val gray = pixels.mapToGray()
    var flat = 0
    var outlines = 0
    var captionRows = 0
    var textRows = 0
    for (y in 1 until h) {
        var transitions = 0
        var extremes = 0
        for (x in 1 until w) {
            val i = y * w + x
            val diff = abs(gray[i] - gray[i - 1])
            if (diff <= 2 && abs(gray[i] - gray[i - w]) <= 2) flat++
            if (diff > 75) outlines++
            if (diff > 105) transitions++
            if (gray[i] < 40 || gray[i] > 215) extremes++
        }
        if (transitions >= maxOf(10, w / 16) && extremes > w * .25) textRows++
        if ((y < h * .32 || y > h * .68) && transitions >= w / 14 && extremes > w * .42) captionRows++
    }
    return when {
        captionRows >= maxOf(4, h / 50) || textRows >= maxOf(8, h / 22) -> "Possible meme"
        flat > w * h * .57 && outlines > w * h * .009 -> "Possible drawing"
        else -> null
    }
}

private val animals = setOf("Animal", "Pet", "Dog", "Cat", "Bird", "Horse", "Monkey", "Primate",
    "Bear", "Cattle", "Duck", "Penguin", "Gerbil", "Insect", "Turtle", "Waterfowl")
private val graphics = setOf("Comics", "Watercolor paint", "Screenshot", "Web page", "Poster",
    "Icon", "Doll", "Stuffed toy", "Mascot", "Statue", "Plush", "Toy")

internal fun labelIssue(labels: Map<String, Float>): String? {
    if (labels.any { (name, score) -> name in graphics && score >= .65f }) return "Possible graphic"
    val human = labels.any { (name, score) -> name in setOf("Person", "Human", "Selfie") && score >= .60f }
    if (!human && labels.any { (name, score) -> name in animals && score >= .65f }) return "Possible animal"
    return null
}

// The bundled model runs locally. Only run it for images with a candidate face.
private val labeler by lazy {
    ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(.55f).build())
}

internal fun sourceQuality(bitmap: Bitmap): String? = graphicIssue(bitmap) ?: runCatching {
    labelIssue(Tasks.await(labeler.process(InputImage.fromBitmap(bitmap, 0))).associate { it.text to it.confidence })
}.getOrElse {
    android.util.Log.w("GalleryQuality", "Image classification unavailable", it)
    null
}
