package com.tharunbirla.intruderselfie

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.FaceRetouchingNatural
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FacesScreen(viewModel: MainViewModel, modifier: Modifier, albums: Map<String, List<CapturedPhoto>>,
                         openAlbum: (String) -> Unit, suggestions: List<String>,
                         captured: List<CapturedPhoto>, hiddenPhotos: Set<String>, labels: Map<String, String>) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(AppConstants.PREFS_NAME, Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    var profiles by remember { mutableStateOf<Profiles>(emptyMap()) }
    var thumbnails by remember { mutableStateOf(emptyMap<String, List<android.graphics.Bitmap?>>()) }
    var automatic by remember { mutableStateOf(emptySet<Int>()) }
    val names = profiles.keys.toList()
    var busy by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf("") }
    var silent by remember { mutableStateOf(prefs.getBoolean(AppConstants.KEY_SILENT, true)) }
    var alerts by remember { mutableStateOf(prefs.getBoolean(AppConstants.KEY_ALERT, true)) }
    var allowed by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
    }
    LifecycleResumeEffect(Unit) {
        allowed = NotificationManagerCompat.from(context).areNotificationsEnabled()
        onPauseOrDispose { }
    }
    suspend fun reload() {
        val data = withContext(Dispatchers.IO) {
            Triple(FaceEngine.profiles(context), FaceEngine.thumbnails(context), FaceEngine.automaticIndices(context))
        }
        profiles = data.first
        thumbnails = data.second
        automatic = data.third
    }
    val revision by FaceEngine.revision.collectAsState()
    LaunchedEffect(revision) {
        runCatching { reload() }
            .onFailure { message = "Could not load profiles." }
        busy = false
    }
    fun update(label: String, uri: Uri?, samples: List<Candidate> = emptyList(), from: String? = null, removeIndex: Int? = null) {
        busy = true
        message = ""
        scope.launch {
            try {
                val enrollment = withContext(Dispatchers.IO) {
                    if (samples.size == 1 && uri == null && from == null && removeIndex == null) {
                        return@withContext FaceEngine.enrollSample(context, label, samples.single())
                    }
                    if (removeIndex != null) FaceEngine.removeSample(context, OWNER, removeIndex,
                        label.takeUnless { it == OWNER })
                    else if (from != null) FaceEngine.rename(context, from, label)
                    else FaceEngine.update(context, label, uri, samples)
                    null
                }
                viewModel.restoreSavedFaces(samples, label)
                reload()
                message = enrollment ?: when {
                    removeIndex != null && label == OWNER -> "Sample removed."
                    from == null && uri == null && samples.isEmpty() -> "Profile removed."
                    label == OWNER -> "Saved. ${profiles[OWNER]?.size ?: 0} samples in Myself."
                    else -> "Saved profile for $label."
                }
                if (label == OWNER && (uri != null || samples.isNotEmpty()) && alerts && !allowed && Build.VERSION.SDK_INT >= 33) {
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            } catch (e: IllegalArgumentException) {
                message = "Choose a clear photo with exactly one face."
            } catch (e: Exception) {
                message = "Could not update profile. Try another photo."
            } catch (e: LinkageError) {
                message = "Face recognition unavailable on this device."
            } finally {
                if (samples.size == 1 && message.isNotEmpty()) {
                    android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
                }
                busy = false
            }
        }
    }
    var choices by remember { mutableStateOf(emptyList<Candidate>()) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            val faces = withContext(Dispatchers.IO) {
                runCatching { FaceEngine.scan(context, uri) }.getOrDefault(emptyList())
            }
            busy = false
            when (faces.size) {
                0 -> message = "No face detected. Try another photo."
                1 -> update(OWNER, null, faces)
                else -> choices = faces
            }
        }
    }
    if (choices.isNotEmpty()) PickMyFace(choices, { choices = emptyList() }) {
        choices = emptyList()
        update(OWNER, null, listOf(it))
    }

    var scanning by remember { mutableStateOf(false) }
    if (scanning) {
        FaceScan(onDismiss = { scanning = false }, onSave = {
            scanning = false
            update(OWNER, null, it)
        })
    }
    val mine = thumbnails[OWNER].orEmpty()
    var moving by remember { mutableStateOf<Int?>(null) }
    moving?.let { index ->
        var newName by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { moving = null }, title = { Text("Move sample to Other people") },
            text = { OutlinedTextField(newName, { newName = it.take(40) }, singleLine = true,
                label = { Text("Name") }) },
            confirmButton = { TextButton(enabled = newName.isNotBlank() &&
                !newName.trim().equals(OWNER, true) && !newName.trim().equals("Unknown", true),
                onClick = { update(newName.trim(), null, removeIndex = index); moving = null }) { Text("Save name") } },
            dismissButton = { TextButton(onClick = { moving = null }) { Text("Cancel") } })
    }
    var expanded by rememberSaveable { mutableStateOf(false) }
    GalleryFaces(viewModel.faceGallery, busy, profiles, thumbnails.mapValues { it.value.lastOrNull() }.filterValues { it != null }
        .mapValues { requireNotNull(it.value) }, modifier,
        albums = albums, openAlbum = openAlbum, suggestions = suggestions,
        captured = captured, hiddenPhotos = hiddenPhotos, labels = labels,
        viewModel = viewModel,
        assign = { sources, target, samples ->
            busy = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { FaceEngine.assign(context, sources, target, samples) }
                    if (target != null) viewModel.restoreSavedFaces(samples, target)
                    reload()
                    message = if (target == null) "Labels cleared." else "Saved as $target."
                } catch (e: Exception) {
                    message = "Could not update selected faces."
                } finally {
                    busy = false
                }
            }
        },
        remove = { update(it, null) },
        rename = { old, new -> update(new, null, from = old) },
        save = { label, candidate -> update(label, null, listOf(candidate)) },
        header = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Myself", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            Text("${mine.size} saved", color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelLarge)
            SettingsButton("Myself") {
                PreferenceRow("Notify when another face appears", alerts) {
                    alerts = it
                    prefs.edit().putBoolean(AppConstants.KEY_ALERT, it).apply()
                    if (it && !allowed && Build.VERSION.SDK_INT >= 33) {
                        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                Text(if (OWNER !in names) "Add your face to activate alerts."
                    else "Includes named and unknown people. No alert if no face is detected.",
                    style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                PreferenceRow("Silent notifications", silent) {
                    silent = it
                    prefs.edit().putBoolean(AppConstants.KEY_SILENT, it).apply()
                    viewModel.checkServiceState()
                }
                Text("Applies to monitoring and face alerts. Android notification settings also apply.",
                    style = MaterialTheme.typography.bodySmall)
                if (!allowed) TextButton(onClick = {
                    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                }) { Text("Notifications blocked · Open settings") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { scanning = true }, enabled = !busy, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.FaceRetouchingNatural, null)
                Spacer(Modifier.width(8.dp))
                Text("3D scan")
            }
            OutlinedButton(onClick = { picker.launch("image/*") },
                enabled = !busy, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.PhotoLibrary, null)
                Spacer(Modifier.width(8.dp))
                Text("Photo")
            }
        }
        Text("Up to 12 strong Gallery matches are added automatically. Marking a photo Me uses the same match threshold.",
            style = MaterialTheme.typography.bodySmall)
        if (mine.isNotEmpty()) {
            OutlinedCard(Modifier.fillMaxWidth()) {
                for (index in mine.indices.reversed().take(if (expanded) mine.size else 3)) {
                    val image = mine[index]
                    ListItem(
                        modifier = Modifier.combinedClickable(enabled = !busy,
                            onClick = { moving = index }, onLongClick = { moving = index }),
                        headlineContent = { Text("Sample ${index + 1}") },
                        supportingContent = { Text(if (index in automatic) "Automatic · Gallery" else if (image == null) "Saved without preview" else "Saved") },
                        leadingContent = {
                            val shape = Modifier.size(48.dp).clip(MaterialTheme.shapes.medium)
                            if (image == null) Icon(Icons.Default.Face, null, shape)
                            else Image(image.asImageBitmap(), "Sample ${index + 1}", shape)
                        },
                        trailingContent = {
                            IconButton(enabled = !busy, onClick = { update(OWNER, null, removeIndex = index) }) {
                                Icon(Icons.Default.Delete, "Delete sample ${index + 1}")
                            }
                        })
                }
                if (mine.size > 3) TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (expanded) "Show fewer" else "Show all ${mine.size} samples")
                }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.primary)
    })
}

@Composable
internal fun PreferenceRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).padding(end = 12.dp))
        Switch(checked, onChange)
    }
}
