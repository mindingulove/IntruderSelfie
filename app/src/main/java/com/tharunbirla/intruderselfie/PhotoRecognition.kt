package com.tharunbirla.intruderselfie

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.util.Log

// Capture, indexing and gallery readers share the same per-image completion marker.
// Serialize cache misses so a MediaStore notification cannot start a second detection.
internal object PhotoRecognition {
    private var database: FaceGalleryStore? = null

    @Synchronized fun store(context: Context): FaceGalleryStore =
        database ?: FaceGalleryStore(context.noBackupFilesDir).also { database = it }

    private fun currentStamp(context: Context, uri: Uri): String =
        context.contentResolver.query(uri, stampColumns.toTypedArray(), null, null, null)?.use {
            check(it.moveToFirst()) { "Photo unavailable" }
            it.photoStamp(0)
        } ?: error("Photo unavailable")

    @Synchronized fun faces(context: Context, uri: Uri, stamp: String = currentStamp(context, uri)): List<Candidate> {
        val store = store(context)
        val id = ContentUris.parseId(uri)
        return store.savedFaces(id, stamp) ?: FaceEngine.galleryScan(context, uri).also {
            check(currentStamp(context, uri) == stamp) { "Photo changed during recognition" }
            store.stage(id, stamp, it)
        }
    }

    @Synchronized fun prediction(
        context: Context, photo: CapturedPhoto, profiles: Profiles, version: Long
    ): Pair<String, String?> {
        val faces = faces(context, photo.uri, photo.stamp)
        return store(context).predict(ContentUris.parseId(photo.uri), version, profiles, faces)
    }

    @Synchronized fun capture(context: Context, uri: Uri, bytes: ByteArray): FaceResult = try {
        val faces = faces(context, uri)
        val profiles = FaceEngine.profiles(context)
        val result = FaceEngine.matchCapture(context, profiles, faces.map { it.vector })
        store(context).predict(ContentUris.parseId(uri), profileVersion(profiles), profiles, faces)
        result
    } catch (e: Exception) {
        // An unavailable cache or quality model must not prevent capture alerts.
        Log.w("Recognition", "Could not cache captured faces", e)
        FaceEngine.analyze(context, bytes)
    } catch (e: LinkageError) {
        FaceEngine.analyze(context, bytes)
    }
}
