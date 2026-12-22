package com.tharunbirla.intruderselfie

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.util.AtomicFile
import android.util.Log
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Scale
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.FaceDetectorYN
import org.opencv.objdetect.FaceRecognizerSF
import java.io.File
import kotlin.math.sqrt

internal data class Candidate(val vector: FloatArray, val image: Bitmap, val count: Int = 1)

internal fun similarity(a: FloatArray, b: FloatArray): Double =
    a.indices.sumOf { (a[it] * b[it]).toDouble() }

internal const val OWNER = "Me"
internal data class FaceResult(val summary: String, val alert: Boolean = false)

internal fun matchFaces(profiles: Map<String, List<FloatArray>>, faces: List<FloatArray>): FaceResult {
    if (faces.isEmpty()) return FaceResult("No face detected")
    val names = faces.map { face ->
        val scores = profiles.mapValues { (_, samples) ->
            samples.maxOf { similarity(face, it) }
        }
        scores.maxByOrNull { it.value }?.takeIf { it.value >= 0.40 }?.key
    }
    return FaceResult(names.joinToString { it ?: "Unknown" },
        OWNER in profiles && names.any { it != OWNER })
}

// All calls run off the UI thread. The native networks share mutable inference buffers.
internal object FaceEngine {
    private var detector: FaceDetectorYN? = null
    private var recognizer: FaceRecognizerSF? = null

    private fun store(context: Context) = AtomicFile(File(context.noBackupFilesDir, "faces.json"))

    private fun read(context: Context): JSONObject {
        val file = store(context)
        return if (file.baseFile.exists()) JSONObject(String(file.readFully())) else JSONObject()
    }

    @Synchronized fun names(context: Context) = read(context).keys().asSequence().toList()

    @Synchronized fun update(context: Context, name: String, uri: Uri?, samples: List<Candidate> = emptyList()): List<String> {
        val profiles = read(context)
        if (uri == null && samples.isEmpty()) profiles.remove(name) else {
            val vectors = if (uri != null) {
                extract(context, uri).also { require(it.size == 1) }
            } else samples.map { it.vector }
            val entries = profiles.optJSONArray(name) ?: JSONArray()
            for (vector in vectors) {
                val array = JSONArray()
                vector.forEach { array.put(it.toDouble()) }
                entries.put(array)
                if (entries.length() > 12) entries.remove(0)
            }
            profiles.put(name, entries)
        }
        val file = store(context)
        val stream = file.startWrite()
        try {
            stream.write(profiles.toString().toByteArray())
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
        return names(context)
    }

    @Synchronized fun analyze(context: Context, bytes: ByteArray): FaceResult = runCatching {
        val data = read(context)
        if (data.length() == 0) return FaceResult("Off")
        val profiles = data.keys().asSequence().associateWith { name ->
            val values = data.getJSONArray(name)
            List(values.length()) { index ->
                val sample = values.getJSONArray(index)
                FloatArray(sample.length()) { sample.getDouble(it).toFloat() }
            }
        }
        matchFaces(profiles, extract(context, bytes))
    }.getOrElse {
        Log.w("FaceEngine", "Could not analyze photo", it)
        FaceResult("Analysis unavailable")
    }

    private fun model(context: Context, name: String): String {
        val file = File(context.cacheDir, name)
        if (!file.exists()) {
            val temp = File(context.cacheDir, "$name.tmp")
            context.assets.open("models/$name").use { input ->
                temp.outputStream().use { input.copyTo(it) }
            }
            check(temp.renameTo(file))
        }
        return file.absolutePath
    }

    @Synchronized fun scan(context: Context, source: Any): List<Candidate> {
        val candidates = mutableListOf<Candidate>()
        extract(context, source, candidates)
        return candidates
    }

    private fun extract(context: Context, source: Any, candidates: MutableList<Candidate>? = null): List<FloatArray> {
        check(OpenCVLoader.initLocal())
        val request = ImageRequest.Builder(context).data(source).size(720, 720)
            .scale(Scale.FIT).allowHardware(false).bitmapConfig(Bitmap.Config.ARGB_8888)
            .memoryCachePolicy(coil.request.CachePolicy.DISABLED)
            .diskCachePolicy(coil.request.CachePolicy.DISABLED).build()
        val bitmap = if (source is Bitmap) source else (runBlocking { context.imageLoader.execute(request) }.drawable as? BitmapDrawable)
            ?.bitmap ?: error("Cannot decode photo")
        val size = Size(bitmap.width.toDouble(), bitmap.height.toDouble())
        val detect = detector ?: FaceDetectorYN.create(model(context, "selfie-yunet.onnx"),
            "", size, 0.85f).also { detector = it }
        val recognize = recognizer ?: FaceRecognizerSF.create(model(context, "selfie-sface.onnx"),
            "").also { recognizer = it }
        val rgba = Mat()
        val image = Mat()
        val faces = Mat()
        val aligned = Mat()
        val features = Mat()
        try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, image, Imgproc.COLOR_RGBA2BGR)
            detect.setInputSize(size)
            detect.detect(image, faces)
            return List(faces.rows()) { index ->
                val row = faces.row(index)
                try {
                    recognize.alignCrop(image, row, aligned)
                } finally {
                    row.release()
                }
                recognize.feature(aligned, features)
                val vector = FloatArray(features.total().toInt())
                features.get(0, 0, vector)
                val norm = sqrt(vector.sumOf { it.toDouble() * it }).toFloat()
                check(norm > 0f)
                val normalized = FloatArray(vector.size) { vector[it] / norm }
                if (candidates != null) {
                    val crop = Bitmap.createBitmap(aligned.cols(), aligned.rows(), Bitmap.Config.ARGB_8888)
                    Utils.matToBitmap(aligned, crop)
                    candidates.add(Candidate(normalized, crop))
                }
                normalized
            }
        } finally {
            listOf(rgba, image, faces, aligned, features).forEach { it.release() }
        }
    }
}
