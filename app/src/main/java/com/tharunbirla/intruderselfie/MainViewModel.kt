package com.tharunbirla.intruderselfie

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal class OwnerChoice(val faces: List<Candidate>) {
    val answer = kotlinx.coroutines.CompletableDeferred<Candidate?>()
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val context: Context
        get() = getApplication<Application>().applicationContext

    private val prefs = context.getSharedPreferences(AppConstants.PREFS_NAME, Context.MODE_PRIVATE)

    // StateFlow to observe the app's enabled/disabled status
    private val _appEnabled = MutableStateFlow(prefs.getBoolean(AppConstants.KEY_APP_ENABLED, true))
    val appEnabled: StateFlow<Boolean> = _appEnabled.asStateFlow()

    private val _networkEnabled = MutableStateFlow(prefs.getBoolean(AppConstants.KEY_NETWORK, false))
    val networkEnabled = _networkEnabled.asStateFlow()

    fun setNetworkEnabled(enabled: Boolean) {
        _networkEnabled.value = enabled
        prefs.edit().putBoolean(AppConstants.KEY_NETWORK, enabled).apply()
        checkServiceState()
    }

    private val _locationEnabled = MutableStateFlow(prefs.getBoolean(AppConstants.KEY_LOCATION, false))
    val locationEnabled = _locationEnabled.asStateFlow()

    fun setLocationEnabled(enabled: Boolean) {
        _locationEnabled.value = enabled
        prefs.edit().putBoolean(AppConstants.KEY_LOCATION, enabled).apply()
        checkServiceState()
    }

    private val _flashEnabled = MutableStateFlow(prefs.getBoolean(AppConstants.KEY_FLASH, false))
    val flashEnabled = _flashEnabled.asStateFlow()

    fun setFlashEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(AppConstants.KEY_FLASH, enabled).apply()
        _flashEnabled.value = enabled
    }

    // StateFlow to track if setup is completed
    private val _isSetupCompleted = MutableStateFlow(prefs.getBoolean("setup_completed", false))
    val isSetupCompleted: StateFlow<Boolean> = _isSetupCompleted.asStateFlow()

    // StateFlow to hold the list of captured photos
    private val _capturedPhotos = MutableStateFlow<List<CapturedPhoto>>(emptyList())
    val capturedPhotos: StateFlow<List<CapturedPhoto>> = _capturedPhotos.asStateFlow()

    val qualityIssues = MutableStateFlow<Map<String, String>>(emptyMap())
    private val _automaticTags = MutableStateFlow<Map<String, String>>(emptyMap())
    val automaticTags = _automaticTags.asStateFlow()

    // Re-evaluate the entire unlock gallery, including off-screen tiles, after enrollment changes.
    suspend fun observeRecognition() = withContext(Dispatchers.IO) {
        combine(capturedPhotos, FaceEngine.revision) { photos, revision -> photos to revision }
            .collectLatest { (photos, revision) ->
                if (photos.isEmpty()) {
                    _automaticTags.value = emptyMap()
                    qualityIssues.value = emptyMap()
                    return@collectLatest
                }
                try {
                    val profiles = FaceEngine.profiles(context)
                    val version = profileVersion(profiles)
                    val store = PhotoRecognition.store(context)
                    val legacy = UnlockTagCache(context.noBackupFilesDir, profiles)
                    if (legacy.exists) synchronized(PhotoRecognition) {
                        val old = legacy.read(photos.mapTo(hashSetOf()) { it.markKey })
                        store.importTags(photos, old, legacy.issues, version)
                        legacy.delete()
                    }
                    val saved = store.predictions(version)
                    val tags = mutableMapOf<String, String>()
                    val issues = mutableMapOf<String, String>()
                    for (photo in photos) {
                        val result = saved[photo.uri.lastPathSegment!!.toLong() to photo.stamp] ?: continue
                        tags[photo.markKey] = result.first
                        result.second?.let { issues[photo.markKey] = it }
                    }
                    qualityIssues.value = issues.toMap()
                    _automaticTags.value = tags.toMap()
                    val failed = mutableMapOf<String, String>()
                    var added = 0
                    for (photo in photos) {
                        currentCoroutineContext().ensureActive()
                        if (revision != FaceEngine.revision.value) return@collectLatest
                        if (photo.markKey in tags) continue
                        val (result, issue) = try {
                            PhotoRecognition.prediction(context, photo, profiles, version)
                        } catch (e: Exception) {
                            failed[photo.markKey] = NOT_RECOGNIZED
                            continue
                        }
                        if (issue != null) issues[photo.markKey] = issue
                        tags[photo.markKey] = result
                        added++
                        if (added <= 6 || added % 20 == 0) {
                            qualityIssues.value = issues.toMap()
                            _automaticTags.value = tags.toMap()
                        }
                    }
                    qualityIssues.value = issues.toMap()
                    _automaticTags.value = tags + failed
                    // Camera captures remain accessible without full photo-library permission.
                    if (!faceGallery.allowed.value && !faceGallery.paused.value) {
                        val confirmed = FaceEngine.profiles(context, confirmedOnly = true)
                        val learning = GalleryLearning(confirmed, prefs)
                        if (OWNER in confirmed) {
                            val eligible = photos.asSequence()
                                .filter { tags[it.markKey] == OWNER && it.markKey !in issues }
                                .mapTo(hashSetOf()) { it.uri.lastPathSegment!!.toLong() }
                            store.collectHighMatches(learning, eligible)
                        }
                        FaceEngine.replaceAutomatic(context, revision, learning.samples)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("Recognition", "Unable to refresh photo labels", e)
                } catch (e: LinkageError) {
                    Log.w("Recognition", "Recognition unavailable", e)
                }
            }
    }

    private val _rejected = MutableStateFlow(prefs.getStringSet("rejectedMatches", emptySet()).orEmpty().toSet())
    val rejected = _rejected.asStateFlow()

    fun rejectGroup(photos: List<CapturedPhoto>, title: String) {
        val updated = _rejected.value + photos.map { rejectionKey(it, title) }
        prefs.edit().putStringSet("rejectedMatches", updated).apply()
        _rejected.value = updated
        faceGallery.refreshLearning()
        labelPhotos(photos.filter { photo ->
            _labels.value[photo.markKey]?.let { personKey(it) == personKey(title) } == true
        }, null)
        _previewPhotoUri.value = null
    }

    fun detachFaces(groupId: Long, ids: Set<Long>) {
        viewModelScope.launch {
            try {
                faceGallery.detach(groupId, ids)
            } catch (e: Exception) {
                android.widget.Toast.makeText(context, "Could not remove photo from group",
                    android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val _labels = MutableStateFlow(prefs.all.entries
        .filter { it.key.startsWith("label:") && it.value is String }
        .associate { it.key.removePrefix("label:") to it.value as String })
    val labels = _labels.asStateFlow()
    private val _hidden = MutableStateFlow(prefs.getStringSet("hiddenPhotos", emptySet()).orEmpty().toSet())
    val hidden = _hidden.asStateFlow()

    internal fun restoreSavedFaces(samples: List<Candidate>, name: String) {
        if (_rejected.value.isEmpty() || samples.isEmpty()) return
        val captures = capturedPhotos.value.associateBy { it.uri.lastPathSegment?.toLongOrNull() }
        val ids = samples.flatMapTo(mutableSetOf()) { it.photoIds }
        restorePhotos(ids.map { captures[it] ?: devicePhoto(it) }, name)
    }

    fun restorePhotos(photos: List<CapturedPhoto>, name: String) {
        val restored = restoreMatches(_rejected.value, photos, name)
        if (restored == _rejected.value) return
        _rejected.value = restored
        prefs.edit().putStringSet("rejectedMatches", restored).apply()
    }

    internal val ownerChoice = MutableStateFlow<OwnerChoice?>(null)
    private val ownerJobs = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val pendingOwner = mutableSetOf<String>()

    private fun learnOwner(photos: List<CapturedPhoto>, picked: Candidate? = null, backfill: Boolean = false) {
        val queue = photos.filter { pendingOwner.add(it.markKey) }
        if (queue.isEmpty()) return
        ownerJobs.trySend {
            var saved = 0
            var skipped = 0
            for (photo in queue) {
                val key = photo.markKey
                try {
                    if (_labels.value[key] != OWNER) continue
                    val faces = if (picked != null) listOf(picked) else withContext(Dispatchers.IO) {
                        PhotoRecognition.faces(context, photo.uri)
                    }
                    if (_labels.value[key] != OWNER) continue
                    val selected = when (faces.size) {
                        0 -> null
                        1 -> faces.single()
                        else -> {
                            val request = OwnerChoice(faces)
                            ownerChoice.value = request
                            try { request.answer.await() } finally { ownerChoice.value = null }
                        }
                    }
                    if (_labels.value[key] != OWNER) continue
                    val qualified = selected != null && withContext(Dispatchers.IO) {
                        val confirmed = FaceEngine.profiles(context, confirmedOnly = true)
                        if (confirmed.sampleScore(selected.vector) == null) false
                        else {
                            FaceEngine.enrollSample(context, OWNER, selected, key)
                            true
                        }
                    }
                    if (qualified) saved++ else skipped++
                    if (_labels.value[key] == OWNER) prefs.edit().putBoolean("ownerChecked:$key", true).apply()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    skipped++
                } catch (e: LinkageError) {
                    skipped++
                } finally {
                    pendingOwner.remove(key)
                }
            }
            if (!backfill || skipped > 0) {
                val message = if (skipped == 0) "Saved to Myself · $saved" else
                    "Saved to Myself · $saved. Label only · $skipped. A strong match to a confirmed sample is required."
                android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    internal fun labelPhotos(photos: List<CapturedPhoto>, label: String?, picked: Candidate? = null) {
        val removed = photos.filter { label != OWNER && _labels.value[it.markKey] == OWNER }
            .mapTo(mutableSetOf()) { it.markKey }
        if (!label.isNullOrBlank()) restorePhotos(photos, label)
        val updated = _labels.value.toMutableMap()
        val editor = prefs.edit()
        for (photo in photos) {
            val key = photo.markKey
            if (label.isNullOrBlank()) updated.remove(key) else updated[key] = label
            editor.putString("label:$key", label)
            if (label != OWNER) editor.remove("ownerChecked:$key")
        }
        editor.apply()
        _labels.value = updated
        if (photos.isNotEmpty()) faceGallery.refreshLearning()
        if (removed.isNotEmpty()) ownerJobs.trySend {
            withContext(Dispatchers.IO) {
                runCatching { FaceEngine.unlinkOwnerPhotos(context, removed) }
                    .onFailure { Log.w("Recognition", "Could not unlink gallery samples", it) }
            }
        }
        if (label == OWNER) learnOwner(photos, picked)
        clearSelection()
    }

    fun hidePhotos(photos: List<CapturedPhoto>, hide: Boolean) {
        val keys = photos.map { it.markKey }.toSet()
        val updated = if (hide) _hidden.value + keys else _hidden.value - keys
        prefs.edit().putStringSet("hiddenPhotos", updated).apply()
        _hidden.value = updated
        faceGallery.refreshLearning()
        clearSelection()
    }

    // StateFlow to hold the URIs of currently selected photos for deletion
    private val _selectedPhotos = MutableStateFlow<Set<Uri>>(emptySet())
    val selectedPhotos: StateFlow<Set<Uri>> = _selectedPhotos.asStateFlow()

    // StateFlow to hold the URI of the photo currently being previewed in full screen
    private val _previewPhotoUri = MutableStateFlow<Uri?>(null)
    val previewPhotoUri: StateFlow<Uri?> = _previewPhotoUri.asStateFlow()

    internal val faceGallery = FaceGalleryIndex(context)
    private val photoChanges = Channel<Unit>(Channel.CONFLATED)

    init {
        viewModelScope.launch { for (job in ownerJobs) job() }
        checkServiceState()
    }

    suspend fun observeGallery() {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                photoChanges.trySend(Unit)
            }
        }
        context.contentResolver.registerContentObserver(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer
        )
        try {
            photoChanges.trySend(Unit)
            for (change in photoChanges) {
                faceGallery.refresh()
                loadCapturedPhotos()
            }
        } finally {
            context.contentResolver.unregisterContentObserver(observer)
        }
    }

    fun completeSetup() {
        _isSetupCompleted.value = true
        prefs.edit().putBoolean("setup_completed", true).apply()
        // Try starting service now that setup is done (likely permissions granted)
        checkServiceState()
    }

    /**
     * Checks if the service should be running based on 'enabled' state AND permissions.
     */
    fun checkServiceState() {
        // Only start if setup is completed OR if we just want to enforce logic
        // But strictly, we need permissions.
        if (_appEnabled.value) {
            val cameraPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
            if (cameraPermission == PackageManager.PERMISSION_GRANTED) {
                Log.d("MainViewModel", "App enabled and permissions granted. Starting service.")
                IntruderDetection.start(context)
            } else {
                Log.d("MainViewModel", "App enabled but Camera permission missing. Not starting service.")
                IntruderDetection.stop(context)
            }
        } else {
            Log.d("MainViewModel", "App disabled. Stopping service.")
            IntruderDetection.stop(context)
        }
    }

    fun toggleAppEnabled(enabled: Boolean) {
        _appEnabled.value = enabled
        prefs.edit().putBoolean(AppConstants.KEY_APP_ENABLED, enabled).apply()
        checkServiceState()
    }

    private suspend fun loadCapturedPhotos() {
        val photoList = withContext(Dispatchers.IO) {
            val images = mutableListOf<CapturedPhoto>()

            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }

            val projection = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.DATE_TAKEN
            ) + stampColumns

            // For Android 10+, use RELATIVE_PATH
            val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
            } else {
                "${MediaStore.Images.Media.DATA} LIKE ?"
            }

            // Important: Ensure trailing slash for RELATIVE_PATH matching to be safe
            val targetDir = Environment.DIRECTORY_PICTURES + File.separator + "IntruderSelfie"
            val selectionArgs = arrayOf("$targetDir%")

            val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"

            try {
                context.contentResolver.query(
                    collection,
                    projection,
                    selection,
                    selectionArgs,
                    sortOrder
                )?.use { cursor ->
                    val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                    val dateAddedColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                    val dateTakenColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)

                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idColumn)
                        val contentUri = Uri.withAppendedPath(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            id.toString()
                        )
                        val dateAdded = cursor.getLong(dateAddedColumn) * 1000
                        val dateTaken = cursor.getLong(dateTakenColumn)
                        val finalTimestamp = if (dateTaken > 0) dateTaken else dateAdded

                        images.add(CapturedPhoto(uri = contentUri, timestamp = finalTimestamp, stamp = cursor.photoStamp(3)))
                    }
                }
            } catch (e: Exception) {
                Log.e("MainViewModel", "Error loading photos", e)
            }
            images
        }
        _capturedPhotos.value = photoList
        // Only explicit Me labels qualify. Never train on automatic predictions.
        learnOwner(photoList.asReversed().filter {
            _labels.value[it.markKey] == OWNER && !prefs.getBoolean("ownerChecked:${it.markKey}", false)
        }, backfill = true)
        val selected = _selectedPhotos.value
        if (selected.isNotEmpty()) {
            _selectedPhotos.value = photoList.asSequence()
                .map { it.uri }
                .filter { it in selected }
                .toSet()
        }
    }

    fun togglePhotoSelection(uri: Uri) {
        _selectedPhotos.value = if (_selectedPhotos.value.contains(uri)) {
            _selectedPhotos.value - uri
        } else {
            _selectedPhotos.value + uri
        }
    }

    fun clearSelection() {
        _selectedPhotos.value = emptySet()
    }

    fun deleteSelectedPhotos() {
        viewModelScope.launch {
            if (_selectedPhotos.value.isEmpty()) return@launch
            deletePhotos(_selectedPhotos.value.toList())
            _selectedPhotos.value = emptySet()
        }
    }

    fun deleteSinglePhoto(uri: Uri) {
        viewModelScope.launch {
            deletePhotos(listOf(uri))
            // If the deleted photo was the one being previewed, close the preview
            if (_previewPhotoUri.value == uri) {
                _previewPhotoUri.value = null
            }
        }
    }

    private suspend fun deletePhotos(uris: List<Uri>) {
        val deleted = mutableListOf<CapturedPhoto>()
        val photos = _capturedPhotos.value.associateBy { it.uri }
        withContext(Dispatchers.IO) {
            uris.forEach { uri ->
                try {
                    if (context.contentResolver.delete(uri, null, null) > 0) {
                        photos[uri]?.let { deleted.add(it) }
                        ActivityMonitor.delete(context, uri)
                    }
                } catch (e: Exception) {
                    Log.e("MainViewModel", "Error deleting photo: $uri", e)
                }
            }
        }
        if (deleted.isNotEmpty()) {
            labelPhotos(deleted, null)
            hidePhotos(deleted, false)
        }
        photoChanges.trySend(Unit)
    }

    fun setPreviewPhoto(uri: Uri?) {
        _previewPhotoUri.value = uri
    }
}
