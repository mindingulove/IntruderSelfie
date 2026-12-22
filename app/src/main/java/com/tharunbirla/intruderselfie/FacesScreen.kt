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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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

@Composable
internal fun FacesScreen(viewModel: MainViewModel, modifier: Modifier) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(AppConstants.PREFS_NAME, Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    var names by remember { mutableStateOf(emptyList<String>()) }
    var pending by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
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
    LaunchedEffect(Unit) {
        runCatching { withContext(Dispatchers.IO) { FaceEngine.names(context) } }
            .onSuccess { names = it }
            .onFailure { message = "Could not load profiles." }
        busy = false
    }
    fun update(label: String, uri: Uri?, samples: List<Candidate> = emptyList()) {
        busy = true
        message = ""
        scope.launch {
            try {
                names = withContext(Dispatchers.IO) { FaceEngine.update(context, label, uri, samples) }
                message = if (uri == null && samples.isEmpty()) "Profile removed." else "Saved profile for $label."
                if (label != OWNER) name = ""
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
                busy = false
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && pending.isNotBlank()) update(pending, uri)
    }

    var scanning by remember { mutableStateOf(false) }
    if (scanning) {
        FaceScan(onDismiss = { scanning = false }, onSave = {
            scanning = false
            update(OWNER, null, it)
        })
    }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("My face", style = MaterialTheme.typography.titleLarge)
        Text("Choose a clear, front-facing photo of yourself. Face templates stay on this device. Matches can be wrong.",
            style = MaterialTheme.typography.bodyMedium)
        Text("Scan once with glasses and once without. Keep up to 12 recent samples per person.",
            style = MaterialTheme.typography.bodySmall)
        Button(onClick = { scanning = true }, enabled = !busy) { Text("Scan my face") }
        OutlinedButton(onClick = { pending = OWNER; picker.launch("image/*") }, enabled = !busy) {
            Text(if (OWNER in names) "Add another photo" else "Add my face")
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.primary)
        GalleryFaces(busy, names) { label, candidate -> update(label, null, listOf(candidate)) }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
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
        Text("People", style = MaterialTheme.typography.titleLarge)
        names.sortedBy { it != OWNER }.forEach { label ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f))
                IconButton(enabled = !busy, onClick = { update(label, null) }) {
                    Icon(Icons.Default.Delete, "Remove $label")
                }
            }
        }
        Text("Only add people who agree to face recognition.", style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(value = name, onValueChange = { name = it.take(40) },
            modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Person’s name") })
        OutlinedButton(enabled = !busy && name.isNotBlank() &&
            !name.trim().equals(OWNER, true) && !name.trim().equals("Unknown", true),
            onClick = { pending = name.trim(); picker.launch("image/*") }) {
            Text(if (name.trim() in names) "Add another sample" else "Choose photo to add person")
        }
    }
}

@Composable
private fun PreferenceRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).padding(end = 12.dp))
        Switch(checked, onChange)
    }
}
