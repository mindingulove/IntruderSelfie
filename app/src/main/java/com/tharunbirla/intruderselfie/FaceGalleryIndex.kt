package com.tharunbirla.intruderselfie

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer

internal val galleryPermissions get() = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

internal fun Context.galleryAllowed() = galleryPermissions.any {
    checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
}

// A group cover can belong to a different photo. Always fetch the selected member.
internal fun indexedFace(directory: File, groupId: Long, photoId: Long): Candidate? {
    val file = File(directory, "gallery-faces.db")
    if (!file.exists() || groupId == 0L) return null
    SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
        db.rawQuery("SELECT vector,image FROM faces WHERE photo=? AND person=?",
            arrayOf(photoId.toString(), groupId.toString())).use { row ->
            if (!row.moveToFirst()) return null
            val values = ByteBuffer.wrap(row.getBlob(0)).asFloatBuffer()
            val vector = FloatArray(values.remaining())
            values.get(vector)
            val bytes = row.getBlob(1)
            val crop = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            return Candidate(vector, crop, photoIds = setOf(photoId), groupId = groupId)
        }
    }
}

// One completed marker per image, including images without faces. Group IDs survive
// restarts and each group can fall back to another member if its first photo disappears.
internal class FaceGalleryStore(directory: File) : AutoCloseable {
    private val db = SQLiteDatabase.openOrCreateDatabase(File(directory, "gallery-faces.db"), null)
    init {
        db.execSQL("CREATE TABLE IF NOT EXISTS photos(id INTEGER PRIMARY KEY, stamp TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS faces(id INTEGER PRIMARY KEY AUTOINCREMENT, photo INTEGER NOT NULL REFERENCES photos(id) ON DELETE CASCADE, person INTEGER, vector BLOB, image BLOB)")
        db.execSQL("CREATE INDEX IF NOT EXISTS by_photo ON faces(photo)")
        db.setForeignKeyConstraintsEnabled(true)
        if (db.version < 1) transaction {
            db.execSQL("ALTER TABLE faces ADD COLUMN issue TEXT")
            db.version = 1
        }
        if (db.version < 2) transaction {
            // Refresh sharpness from cached crops without repeating detection or grouping.
            db.execSQL("UPDATE faces SET issue='recheck' WHERE issue=''")
            db.version = 2
        }
        if (db.version < 3) transaction {
            db.execSQL("UPDATE faces SET issue=NULL WHERE issue IN ('', 'recheck')")
            // Split detections that older versions merged within one photograph.
            db.execSQL("""UPDATE faces SET person=id WHERE id NOT IN
                (SELECT MIN(id) FROM faces GROUP BY person,photo) AND person > 0""")
            db.version = 3
        }
    }

    fun pending(media: Map<Long, String>): Map<Long, String> {
        val remaining = media.toMutableMap()
        val expired = mutableListOf<Long>()
        db.rawQuery("SELECT id, stamp FROM photos", null).use {
            while (it.moveToNext()) {
                val id = it.getLong(0)
                if (media[id] == it.getString(1)) remaining.remove(id) else expired.add(id)
            }
        }
        transaction { expired.forEach { db.delete("photos", "id=?", arrayOf(it.toString())) } }
        return remaining
    }

    suspend fun checkLegacyCrops(context: Context, progress: (Long, Long) -> Unit = { _, _ -> }) {
        val total = db.compileStatement("SELECT COUNT(*) FROM faces WHERE issue IS NULL").use {
            it.simpleQueryForLong()
        }
        var checked = 0L
        data class Crop(val id: Long, val photo: Long, val bytes: ByteArray)
        while (checked < total) {
            currentCoroutineContext().ensureActive()
            val rows = mutableListOf<Crop>()
            db.rawQuery("SELECT id, photo, image FROM faces WHERE issue IS NULL LIMIT 64", null).use {
                while (it.moveToNext()) rows.add(Crop(it.getLong(0), it.getLong(1), it.getBlob(2)))
            }
            if (rows.isEmpty()) return
            val sources = mutableMapOf<Long, String>()
            for ((id, photo, bytes) in rows) {
                currentCoroutineContext().ensureActive()
                if (checked % 16 == 0L) progress(checked, total)
                val crop = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                val issue = if (crop == null) "Unreadable crop" else FaceEngine.cropIssue(context, crop)
                    ?: sources.getOrPut(photo) {
                        runCatching { FaceEngine.sourceIssue(context, devicePhoto(photo).uri).orEmpty() }
                            .getOrElse { "Unavailable source" }
                    }
                db.execSQL("UPDATE faces SET issue=? WHERE id=?", arrayOf(issue, id))
                checked++
            }
        }
    }

    fun filteredPhotos(): MutableMap<Long, String> {
        val issues = mutableMapOf<Long, String>()
        db.rawQuery("SELECT id FROM photos WHERE NOT EXISTS (SELECT 1 FROM faces WHERE photo=photos.id)", null).use {
            while (it.moveToNext()) issues[it.getLong(0)] = "No face detected"
        }
        db.rawQuery("""SELECT photo, MIN(issue) FROM faces GROUP BY photo
            HAVING MIN(COALESCE(issue,'')) <> ''""", null).use {
            while (it.moveToNext()) issues[it.getLong(0)] = it.getString(1)
        }
        return issues
    }

    // Match every stored member, including a previous cover replaced by a quality pass.
    // Comparing the entire embedding avoids treating a similar face as a manual edit.
    fun enrolledGroups(profiles: Profiles): Map<Long, String> {
        if (profiles.isEmpty()) return emptyMap()
        val samples = mutableMapOf<ByteBuffer, String>()
        for ((name, vectors) in profiles) for (vector in vectors) {
            val key = ByteBuffer.allocate(vector.size * 4)
            key.asFloatBuffer().put(vector)
            samples[key] = name
        }
        val names = mutableMapOf<Long, String>()
        val conflicts = mutableSetOf<Long>()
        db.rawQuery("SELECT person, vector FROM faces", null).use {
            while (it.moveToNext()) {
                val name = samples[ByteBuffer.wrap(it.getBlob(1))] ?: continue
                val id = it.getLong(0)
                if (names.getOrPut(id) { name } != name) conflicts.add(id)
            }
        }
        return names - conflicts
    }

    fun collectHighMatches(learning: GalleryLearning) {
        db.rawQuery("""SELECT photo,vector,image FROM faces
            WHERE issue='' AND person>0 AND photo IN
            (SELECT photo FROM faces GROUP BY photo HAVING COUNT(*)=1)
            ORDER BY photo DESC""", null).use { row ->
            while (row.moveToNext()) {
                val values = ByteBuffer.wrap(row.getBlob(1)).asFloatBuffer()
                val vector = FloatArray(values.remaining())
                values.get(vector)
                learning.consider(row.getLong(0), vector) {
                    val bytes = row.getBlob(2)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { Candidate(vector, it) }
                }
            }
        }
    }

    fun groups(): MutableMap<Long, Candidate> {
        val result = linkedMapOf<Long, Candidate>()
        val members = mutableMapOf<Long, MutableSet<Long>>()
        val poor = mutableMapOf<Long, MutableSet<Long>>()
        db.rawQuery("SELECT person,photo,MIN(COALESCE(issue,'')) FROM faces GROUP BY person,photo", null).use {
            while (it.moveToNext()) {
                val person = it.getLong(0)
                val photo = it.getLong(1)
                members.getOrPut(person) { linkedSetOf() }.add(photo)
                if (it.getString(2).isNotBlank()) poor.getOrPut(person) { mutableSetOf() }.add(photo)
            }
        }
        db.rawQuery("""SELECT f.person,f.vector,f.image,f.issue FROM faces f JOIN
            (SELECT COALESCE(MIN(CASE WHEN issue='' THEN id END),MIN(id)) first_id
             FROM faces GROUP BY person) g ON f.id=g.first_id ORDER BY f.id""", null).use {
            while (it.moveToNext()) {
                val values = ByteBuffer.wrap(it.getBlob(1)).asFloatBuffer()
                val vector = FloatArray(values.remaining())
                values.get(vector)
                val jpeg = it.getBlob(2)
                val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: continue
                val key = it.getLong(0)
                val ids = members.getValue(key)
                result[key] = Candidate(vector, bitmap, ids.size, it.getString(3)?.ifBlank { null }, ids, key, poor[key].orEmpty())
            }
        }
        return result
    }

    private fun transaction(block: () -> Unit) {
        db.beginTransaction()
        try {
            block()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun save(id: Long, stamp: String, faces: List<Candidate>, groups: MutableMap<Long, Candidate>) {
        transaction {
            db.execSQL("INSERT INTO photos VALUES(?,?)", arrayOf(id, stamp))
            for (face in faces) {
                val match = groups.entries.asSequence().filter { it.key > 0 && id !in it.value.photoIds }.maxByOrNull { similarity(it.value.vector, face.vector) }
                    ?.takeIf { similarity(it.value.vector, face.vector) >= 0.45 }
                val vector = ByteBuffer.allocate(face.vector.size * 4)
                vector.asFloatBuffer().put(face.vector)
                val image = ByteArrayOutputStream()
                check(face.image.compress(Bitmap.CompressFormat.JPEG, 85, image))
                val row = db.compileStatement("INSERT INTO faces(photo,vector,image,issue) VALUES(?,?,?,?)").use {
                    it.bindLong(1, id)
                    it.bindBlob(2, vector.array())
                    it.bindBlob(3, image.toByteArray())
                    it.bindString(4, face.issue.orEmpty())
                    it.executeInsert()
                }
                val key = match?.key ?: row
                db.execSQL("UPDATE faces SET person=? WHERE id=?", arrayOf(key, row))
                val previous = match?.value
                val ids = previous?.photoIds.orEmpty() + id
                val cover = if (previous == null || (previous.issue != null && face.issue == null)) face else previous
                val flagged = previous?.poorIds.orEmpty()
                val poor = when {
                    face.issue == null -> flagged - id
                    previous == null || id !in previous.photoIds -> flagged + id
                    else -> flagged
                }
                groups[key] = cover.copy(count = ids.size, photoIds = ids, groupId = key, poorIds = poor)
            }
        }
    }

    // A negative group ID isolates just this face. Keep the processed-photo marker
    // so a refresh cannot place it back into the rejected cluster.
    fun detach(groupId: Long, ids: Set<Long>) = transaction {
        require(groupId > 0)
        for (photo in ids) {
            db.execSQL("UPDATE faces SET person=-id WHERE person=? AND photo=?", arrayOf(groupId, photo))
        }
    }

    fun clear() { db.delete("photos", null, null) }
    override fun close() = db.close()
}

internal class FaceGalleryIndex(private val context: Context) {
    private val prefs = context.getSharedPreferences(AppConstants.PREFS_NAME, Context.MODE_PRIVATE)
    private val corrections = MutableStateFlow(0L)

    suspend fun detach(groupId: Long, ids: Set<Long>) = withContext(Dispatchers.IO) {
        FaceGalleryStore(context.noBackupFilesDir).use { it.detach(groupId, ids) }
        corrections.value++
    }

    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val pausedState = MutableStateFlow(prefs.getBoolean("pauseGallery", false))
    val paused = pausedState.asStateFlow()
    private val results = MutableStateFlow<List<Candidate>>(emptyList())
    val groups = results.asStateFlow()
    val loaded = MutableStateFlow(false)
    val enrolled = MutableStateFlow<Map<Long, String>>(emptyMap())
    private val library = MutableStateFlow<List<Long>>(emptyList())
    val photoIds = library.asStateFlow()
    val status = MutableStateFlow("")
    val filtered = MutableStateFlow<Map<Long, String>>(emptyMap())
    val showFiltered = MutableStateFlow(false)
    fun toggleFiltered() {
        showFiltered.value = !showFiltered.value
    }
    val allowed = MutableStateFlow(context.galleryAllowed())

    fun refresh() {
        allowed.value = context.galleryAllowed()
        changes.trySend(Unit)
    }

    fun refreshLearning() { corrections.value++ }

    fun pause(value: Boolean) {
        prefs.edit().putBoolean("pauseGallery", value).apply()
        pausedState.value = value
        refresh()
    }

    fun clear() {
        prefs.edit().putBoolean("clearGallery", true).apply()
        pause(true)
    }

    suspend fun observe() = withContext(Dispatchers.IO) {
        FaceGalleryStore(context.noBackupFilesDir).use { store ->
            combine(pausedState, corrections, FaceEngine.revision) { paused, _, revision -> paused to revision }
                .collectLatest { (paused, revision) ->
                var previous: Map<Long, String>? = null
                refresh()
                updates@ for (change in changes) {
                    try {
                        if (prefs.getBoolean("clearGallery", false) || !allowed.value) {
                            store.clear()
                            previous = null
                            library.value = emptyList()
                            results.value = emptyList()
                            enrolled.value = emptyMap()
                            loaded.value = true
                            filtered.value = emptyMap()
                            prefs.edit().remove("clearGallery").apply()
                            status.value = ""
                            continue
                        }
                        val media = photos()
                        library.value = media.keys.toList()
                        if (media == previous) {
                            status.value = if (paused) "Automatic scan paused"
                                else "${media.size} photos checked · ${results.value.size} groups"
                            continue
                        }
                        previous = null
                        val pending = store.pending(media)
                        // Publish cached groups before the one-time quality pass. Pending crops
                        // previously passed the old filter and keep their memberships until checked.
                        val profiles = FaceEngine.profiles(context, confirmedOnly = true)
                        enrolled.value = store.enrolledGroups(profiles)
                        fun publishSaved() {
                            filtered.value = store.filteredPhotos()
                            results.value = store.groups().values.toList()
                            loaded.value = true
                        }
                        publishSaved()
                        var rechecked = false
                        if (!paused) {
                            store.checkLegacyCrops(context) { done, total ->
                                rechecked = true
                                status.value = "Checking saved faces · $done of $total"
                                if (done > 0 && done % 128 == 0L) publishSaved()
                            }
                        }
                        if (rechecked) publishSaved()
                        val issues = filtered.value.toMutableMap()
                        val known = results.value.associateByTo(linkedMapOf()) { it.groupId }
                        if (paused) {
                            status.value = "Automatic scan paused"
                            continue
                        }
                        var skipped = 0
                        for ((index, entry) in pending.entries.withIndex()) {
                            val (id, stamp) = entry
                            currentCoroutineContext().ensureActive()
                            if (!context.galleryAllowed()) {
                                refresh()
                                continue@updates
                            }
                            status.value = "Checking ${index + 1} of ${pending.size} new or changed photos"
                            val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                            val faces = try { FaceEngine.galleryScan(context, uri) }
                                catch (e: Exception) { skipped++; continue }
                            currentCoroutineContext().ensureActive()
                            store.save(id, stamp, faces, known)
                            if (faces.isEmpty()) {
                                issues[id] = "No face detected"
                            } else if (faces.all { it.issue != null }) {
                                issues[id] = requireNotNull(faces.first().issue)
                            }
                            if (index % 10 == 0 || index < 5) {
                                results.value = known.values.toList()
                                filtered.value = issues.toMap()
                            }
                        }
                        results.value = known.values.toList()
                        filtered.value = issues.toMap()
                        if (pending.isNotEmpty()) enrolled.value = store.enrolledGroups(profiles)
                        val learning = GalleryLearning(profiles, prefs)
                        if (OWNER in profiles) store.collectHighMatches(learning)
                        currentCoroutineContext().ensureActive()
                        FaceEngine.replaceAutomatic(context, revision, learning.samples)
                        if (skipped == 0 && !paused) previous = media
                        status.value = "${media.size - skipped} photos checked · ${known.size} groups" +
                            if (skipped > 0) " · $skipped unavailable" else ""
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("FaceGallery", "Gallery update failed", e)
                        status.value = "Could not update gallery"
                    } catch (e: LinkageError) {
                        status.value = "Face recognition unavailable"
                    }
                }
            }
        }
    }

    private fun photos(): Map<Long, String> {
        val columns = mutableListOf("_id", "date_modified", "_size")
        if (Build.VERSION.SDK_INT >= 30) columns.add(MediaStore.MediaColumns.GENERATION_MODIFIED)
        val media = linkedMapOf<Long, String>()
        val cursor = context.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            columns.toTypedArray(), null, null, "date_added DESC, _id DESC") ?: error("Gallery unavailable")
        cursor.use {
            while (it.moveToNext()) {
                media[it.getLong(0)] = (1 until columns.size).joinToString("-") { i -> it.getString(i).orEmpty() }
            }
        }
        return media
    }
}
