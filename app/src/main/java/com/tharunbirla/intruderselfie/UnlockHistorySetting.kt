package com.tharunbirla.intruderselfie

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
internal fun UnlockHistorySetting(enabled: Boolean) {
    val context = LocalContext.current
    val manager = context.getSystemService(DevicePolicyManager::class.java)
    val receiver = ComponentName(context, UnlockAdminReceiver::class.java)
    val supported = manager != null && context.packageManager.hasSystemFeature(PackageManager.FEATURE_DEVICE_ADMIN)
    var active by remember { mutableStateOf(false) }
    var history by rememberSaveable { mutableStateOf(false) }
    fun refresh() { active = supported && manager?.isAdminActive(receiver) == true }
    LifecycleResumeEffect(Unit) { refresh(); onPauseOrDispose { } }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh() }
    if (supported) {
        PreferenceRow("Log failed attempts", active) { turnOn ->
            runCatching {
                if (turnOn) {
                    request.launch(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                        .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, receiver)
                        .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                            context.getString(R.string.unlock_admin_description)))
                } else {
                    manager?.removeActiveAdmin(receiver)
                    active = false
                }
            }.onFailure {
                refresh()
                Toast.makeText(context, "Could not change login monitoring", Toast.LENGTH_SHORT).show()
            }
        }
        Text(if (enabled) "Requires Device Admin approval. Reported failures are attached to the lock-screen selfie. Android may block the camera while locked."
            else "Turn on intruder detection to record events.", style = MaterialTheme.typography.bodySmall)
    } else Text("Failed attempt monitoring is unavailable on this device.")
    OutlinedButton(onClick = { history = true }, modifier = Modifier.fillMaxWidth()) {
        Text("Unlock history")
    }
    if (history) {
        val revision by UnlockHistory.revision.collectAsState()
        var events by remember { mutableStateOf<List<UnlockEvent>?>(null) }
        var error by remember { mutableStateOf(false) }
        LaunchedEffect(revision) {
            val result = withContext(Dispatchers.IO) { runCatching { UnlockHistory.read(context) } }
            error = result.isFailure
            events = result.getOrNull()
        }
        val format = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM) }
        AlertDialog(onDismissRequest = { history = false }, title = { Text("Unlock history") },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    Text("Last 500 events · Stored on this device", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(12.dp))
                    when {
                        error -> Text("Could not read history.")
                        events == null -> LinearProgressIndicator()
                        events.isNullOrEmpty() -> Text("No events recorded yet.")
                        else -> LazyColumn(Modifier.heightIn(max = 400.dp)) {
                            items(events.orEmpty()) { event ->
                                ListItem(headlineContent = {
                                    Text(event.status.label, color = if (event.status == UnlockStatus.FAILED)
                                        MaterialTheme.colorScheme.error else LocalContentColor.current)
                                }, supportingContent = { Text(format.format(Date(event.time))) })
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }, confirmButton = { TextButton(onClick = { history = false }) { Text("Done") } })
    }
}
