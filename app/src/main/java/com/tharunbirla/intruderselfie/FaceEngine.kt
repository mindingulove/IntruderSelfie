package com.tharunbirla.intruderselfie

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import java.io.ByteArrayOutputStream
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.util.AtomicFile
import android.util.Log
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Scale
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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

internal data class Candidate(val vector: FloatArray, val image: Bitmap, val count: Int = 1,
    val issue: String? = null, val photoIds: Set<Long> = emptySet(), val groupId: Long = 0L,
    val poorIds: Set<Long> = emptySet())

internal fun similarity(a: FloatArray, b: FloatArray): Double =
    a.indices.sumOf { (a[it] * b[it]).toDouble() }

internal const val OWNER = "Me"
internal const val NOT_RECOGNIZED = "Not recognized"
internal data class FaceResult(val summary: String, val alertTitle: String? = null,
                               val tag: String = NOT_RECOGNIZED) {
    val alert get() = alertTitle != null
}

internal fun faceAlertTitle(matches: List<String?>): String? {
    val names = matches.filterNotNull().filterNot { it == OWNER }.distinctBy(::personKey)
    val unknown = matches.count { it == null }
    if (names.isEmpty()) return when (unknown) {
        0 -> null
        1 -> "Unrecognized face detected"
        else -> "$unknown unrecognized faces detected"
    }
    val subjects = names.toMutableList()
    if (unknown > 0) subjects.add(if (unknown == 1) "an unrecognized face" else "$unknown unrecognized faces")
    val text = if (subjects.size == 1) subjects.single()
        else subjects.dropLast(1).joinToString(", ") + " and " + subjects.last()
    return "$text detected"
}

internal typealias Profiles = Map<String, List<FloatArray>>

private fun Profiles.bestMatch(face: FloatArray): Map.Entry<String, Double>? =
    mapValues { (_, samples) -> samples.maxOf { similarity(face, it) } }
        .maxByOrNull { it.value }?.takeIf { it.value >= 0.40 }

internal fun Profiles.match(face: FloatArray): String? = bestMatch(face)?.key

internal fun matchFaces(profiles: Profiles, faces: List<FloatArray>): FaceResult {
    if (faces.isEmpty()) return FaceResult("No face detected")
    val matches = faces.map { profiles.bestMatch(it) }
    return FaceResult(matches.joinToString { it?.key ?: "Unknown" },
        if (OWNER in profiles) faceAlertTitle(matches.map { it?.key }) else null,
        matches.filterNotNull().maxByOrNull { it.value }?.key ?: NOT_RECOGNIZED)
}

// All calls run off the UI thread. The native networks share mutable inference buffers.
internal object FaceEngine {
    private val revisions = MutableStateFlow(0L)
    val revision = revisions.asStateFlow()
    private var detector: FaceDetectorYN? = null
    private var recognizer: FaceRecognizerSF? = null

    private fun store(context: Context) = AtomicFile(File(context.noBackupFilesDir, "faces.json"))

    private fun read(context: Context): JSONObject {
        val file = store(context)
        if (!file.baseFile.exists()) return JSONObject()
        val data = JSONObject(String(file.readFully()))
        // Resolve older duplicate profiles in memory. A later edit saves the combined samples.
        val titles = mutableMapOf<String, String>()
        for (name in data.keys().asSequence().toList()) {
            val title = titles.getOrPut(personKey(name)) { name }
            if (title == name) continue
            val entries = data.getJSONArray(title)
            val alias = data.getJSONArray(name)
            for (i in 0 until alias.length()) entries.put(alias.get(i))
            data.remove(name)
        }
        return data
    }

    private fun JSONObject.existing(name: String): String =
        keys().asSequence().firstOrNull { personKey(it) == personKey(name) } ?: name

    private fun JSONArray.vectorAt(index: Int): FloatArray {
        // Older installs saved bare arrays without thumbnails.
        val vector = optJSONObject(index)?.getJSONArray("vector") ?: getJSONArray(index)
        return FloatArray(vector.length()) { vector.getDouble(it).toFloat() }
    }

    @Synchronized fun thumbnails(context: Context): Map<String, List<Bitmap?>> {
        val data = read(context)
        return data.keys().asSequence().associateWith { name ->
            val samples = data.getJSONArray(name)
            List(samples.length()) { i ->
                val encoded = samples.optJSONObject(i)?.optString("thumbnail") ?: return@List null
                val bytes = Base64.decode(encoded, Base64.NO_WRAP)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
        }
    }

    @Synchronized fun removeSample(context: Context, name: String, index: Int, moveTo: String? = null) {
        val profiles = read(context)
        val samples = profiles.getJSONArray(name)
        require(index in 0 until samples.length())
        if (name == OWNER) {
            val prefs = context.getSharedPreferences(AppConstants.PREFS_NAME, Context.MODE_PRIVATE)
            val blocked = prefs.getStringSet("removedAutoSamples", emptySet()).orEmpty()
            prefs.edit().putStringSet("removedAutoSamples", blocked + samples.vectorAt(index).contentHashCode().toString()).apply()
        }
        val sample = samples.remove(index)
        if (moveTo != null) {
            require(moveTo != name && moveTo.isNotBlank())
            val destination = profiles.existing(moveTo)
            val target = profiles.optJSONArray(destination) ?: JSONArray()
            if (sample is JSONObject) {
                sample.remove("gallerySource")
                sample.remove("automatic")
            }
            target.put(sample)
            trimSamples(target, destination)
            profiles.put(destination, target)
        }
        if (samples.length() == 0) profiles.remove(name)
        write(context, profiles)
    }

    @Synchronized fun rename(context: Context, from: String, to: String) =
        assign(context, listOf(from), to, emptyList())

    @Synchronized fun assign(context: Context, sources: List<String>, target: String?, samples: List<Candidate>) {
        val profiles = read(context)
        val destination = target?.let { requested ->
            val existing = profiles.existing(requested)
            if (sources.any { personKey(it) == personKey(existing) }) requested else existing
        }
        val entries = destination?.let { profiles.optJSONArray(it) } ?: JSONArray()
        for (source in sources.map { profiles.existing(it) }.distinct()) {
            if (source == destination) continue
            val old = profiles.optJSONArray(source) ?: continue
            for (i in 0 until old.length()) entries.put(old.get(i))
            profiles.remove(source)
        }
        if (destination != null && entries.length() > 0) {
            trimSamples(entries, destination)
            profiles.put(destination, entries)
        }
        if (destination != null && samples.isNotEmpty()) addSamples(profiles, destination, samples)
        write(context, profiles)
    }

    @Synchronized fun enrollSample(context: Context, name: String, face: Candidate, source: String? = null): String {
        val data = read(context)
        val title = data.existing(name)
        val entries = data.optJSONArray(title)
        val duplicate = entries != null && (0 until entries.length()).any {
            entries.optJSONObject(it)?.optBoolean("automatic") != true && entries.vectorAt(it).contentEquals(face.vector)
        }
        if (!duplicate) {
            if (title == OWNER && source != null) removeLinked(data, setOf(source))
            addSamples(data, title, listOf(face), source)
            write(context, data)
        }
        val count = data.getJSONArray(title).length()
        val destination = if (title == OWNER) "Myself" else title
        val result = if (duplicate) "Already saved in" else "Sample saved in"
        return "$result $destination · $count ${if (count == 1) "sample" else "samples"}"
    }

    @Synchronized fun update(context: Context, name: String, uri: Uri?, samples: List<Candidate> = emptyList()) {
        val profiles = read(context)
        val title = profiles.existing(name)
        if (uri == null && samples.isEmpty()) profiles.remove(title) else {
            val candidates = if (uri != null) scan(context, uri).also { require(it.size == 1) } else samples
            addSamples(profiles, title, candidates)
        }
        write(context, profiles)
    }

    private fun removeLinked(data: JSONObject, keys: Set<String>): Boolean {
        val mine = data.optJSONArray(OWNER) ?: return false
        val before = mine.length()
        for (i in before - 1 downTo 0) {
            if (mine.optJSONObject(i)?.optString("gallerySource") in keys) mine.remove(i)
        }
        if (mine.length() == 0) data.remove(OWNER)
        return before != mine.length()
    }

    @Synchronized fun unlinkOwnerPhotos(context: Context, keys: Set<String>) {
        val data = read(context)
        if (removeLinked(data, keys)) write(context, data)
    }

    // Keep explicit Gallery links separate from the rolling set of scan and picker samples.
    private fun trimSamples(entries: JSONArray, title: String) {
        if (entries.length() <= 12) return
        val rolling = (0 until entries.length()).filter {
            title != OWNER || entries.optJSONObject(it)?.has("gallerySource") != true
        }
        rolling.dropLast(12).asReversed().forEach { entries.remove(it) }
    }

    private fun addSamples(profiles: JSONObject, name: String, candidates: List<Candidate>, source: String? = null) {
        for (candidate in candidates) {
            // Reassign this exact sample without merging similar-looking people.
            for (key in profiles.keys().asSequence().toList()) {
                val previous = profiles.getJSONArray(key)
                for (i in previous.length() - 1 downTo 0) {
                    if (previous.vectorAt(i).contentEquals(candidate.vector)) previous.remove(i)
                }
                if (previous.length() == 0) profiles.remove(key)
            }
            val entries = profiles.optJSONArray(name) ?: JSONArray()
            val array = JSONArray()
            candidate.vector.forEach { array.put(it.toDouble()) }
            val image = ByteArrayOutputStream()
            check(candidate.image.compress(Bitmap.CompressFormat.JPEG, 90, image))
            entries.put(JSONObject().put("vector", array).put("gallerySource", source).put("thumbnail",
                Base64.encodeToString(image.toByteArray(), Base64.NO_WRAP)))
            trimSamples(entries, name)
            profiles.put(name, entries)
        }
    }

    private fun write(context: Context, profiles: JSONObject) {
        val file = store(context)
        val stream = file.startWrite()
        try {
            stream.write(profiles.toString().toByteArray())
            file.finishWrite(stream)
            revisions.value++
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    @Synchronized fun profiles(context: Context, confirmedOnly: Boolean = false): Profiles {
        val data = read(context)
        return data.keys().asSequence().associateWith { name ->
            val values = data.getJSONArray(name)
            (0 until values.length()).mapNotNull { index ->
                if (confirmedOnly && values.optJSONObject(index)?.optBoolean("automatic") == true) null
                else values.vectorAt(index)
            }
        }.filterValues { it.isNotEmpty() }
    }

    @Synchronized fun automaticIndices(context: Context): Set<Int> {
        val mine = read(context).optJSONArray(OWNER) ?: return emptySet()
        return (0 until mine.length()).filterTo(mutableSetOf()) { mine.optJSONObject(it)?.optBoolean("automatic") == true }
    }

    @Synchronized fun replaceAutomatic(context: Context, expectedRevision: Long, samples: List<Candidate>) {
        if (expectedRevision != revision.value) return
        val data = read(context)
        val mine = data.optJSONArray(OWNER) ?: return
        val existing = (0 until mine.length()).filter { mine.optJSONObject(it)?.optBoolean("automatic") == true }
        if (existing.size == samples.size && existing.indices.all {
            mine.vectorAt(existing[it]).contentEquals(samples[it].vector)
        }) return
        for (i in existing.asReversed()) mine.remove(i)
        if (mine.length() == 0) data.remove(OWNER)
        else for (face in samples) {
            addSamples(data, OWNER, listOf(face), "auto:${face.photoIds.single()}")
            val entries = data.getJSONArray(OWNER)
            entries.getJSONObject(entries.length() - 1).put("automatic", true)
        }
        write(context, data)
    }

    @Synchronized fun matchPhoto(context: Context, uri: Uri, profiles: Profiles): Pair<String, String?> {
        val bitmap = decode(context, uri)
        val faces = mutableListOf<Candidate>()
        extract(context, bitmap, faces, true)
        val vectors = faces.filter { it.issue == null }.map { it.vector }
        val issue = if (faces.isEmpty()) {
            "No face detected"
        } else if (faces.all { it.issue != null }) faces.first().issue else null
        return matchFaces(profiles, vectors).tag to issue
    }

    @Synchronized fun analyze(context: Context, source: Any): FaceResult = runCatching {
        val profiles = profiles(context)
        if (profiles.isEmpty()) return FaceResult("Off")
        val vectors = extract(context, source)
        // Automatic samples may improve the gallery but cannot suppress security alerts.
        val result = matchFaces(profiles, vectors)
        result.copy(alertTitle = matchFaces(profiles(context, confirmedOnly = true), vectors).alertTitle)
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

    private fun decode(context: Context, source: Any): Bitmap {
        val request = ImageRequest.Builder(context).data(source).size(720, 720)
            .scale(Scale.FIT).allowHardware(false).bitmapConfig(Bitmap.Config.ARGB_8888)
            .memoryCachePolicy(coil.request.CachePolicy.DISABLED)
            .diskCachePolicy(coil.request.CachePolicy.DISABLED).build()
        return if (source is Bitmap) source else (runBlocking { context.imageLoader.execute(request) }.drawable as? BitmapDrawable)
            ?.bitmap ?: error("Cannot decode photo")
    }

    // Reuse detection and alignment but skip recognition and graphic classification
    // while the camera is still open. A stranger with a clear face is a good capture.
    @Synchronized fun selfieIssue(context: Context, bytes: ByteArray): String? {
        val checks = mutableListOf<String?>()
        extract(context, bytes, captureChecks = checks)
        return when {
            checks.isEmpty() -> "No face detected"
            checks.any { it == null } -> null
            else -> checks.first()
        }
    }

    @Synchronized fun galleryScan(context: Context, uri: Uri): List<Candidate> {
        val candidates = mutableListOf<Candidate>()
        extract(context, uri, candidates, true)
        return candidates
    }

    internal fun sourceIssue(context: Context, uri: Uri) = sourceQuality(decode(context, uri))

    private var qualityMesh: FaceMesh? = null
    @Synchronized internal fun cropIssue(context: Context, crop: Bitmap, side: Float = 112f): String? {
        faceIssue(crop, side)?.let { return it }
        val mesh = qualityMesh ?: FaceMesh(context.applicationContext).also { qualityMesh = it }
        if (mesh.landmarks(crop, minLogit = 3f) == null) return "Uncertain human face"
        return null
    }

    private fun extract(context: Context, source: Any, candidates: MutableList<Candidate>? = null,
                        checkQuality: Boolean = false, captureChecks: MutableList<String?>? = null): List<FloatArray> {
        check(OpenCVLoader.initLocal())
        val bitmap = decode(context, source)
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
            val graphic = if (checkQuality && faces.rows() > 0) sourceQuality(bitmap) else null
            return List(faces.rows()) { index ->
                val row = faces.row(index)
                try {
                    recognize.alignCrop(image, row, aligned)
                } finally {
                    row.release()
                }
                if (captureChecks != null) {
                    val crop = Bitmap.createBitmap(aligned.cols(), aligned.rows(), Bitmap.Config.ARGB_8888)
                    Utils.matToBitmap(aligned, crop)
                    val side = minOf(faces.get(index, 2)[0], faces.get(index, 3)[0]).toFloat()
                    captureChecks.add(faceIssue(crop, side))
                    return@List FloatArray(0)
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
                    val issue = if (checkQuality) graphic ?: cropIssue(context, crop,
                        minOf(faces.get(index, 2)[0], faces.get(index, 3)[0]).toFloat()) else null
                    candidates.add(Candidate(normalized, crop, issue = issue))
                }
                normalized
            }
        } finally {
            listOf(rgba, image, faces, aligned, features).forEach { it.release() }
        }
    }
}
