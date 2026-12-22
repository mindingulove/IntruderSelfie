package com.tharunbirla.intruderselfie

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

private fun galleryPage(context: Context, offset: Int): List<Uri> {
    val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val results = mutableListOf<Uri>()
    context.contentResolver.query(collection, arrayOf(MediaStore.Images.Media._ID), null,
        null, "date_added DESC, _id DESC")?.use { cursor ->
        cursor.moveToPosition(offset - 1)
        while (results.size < 40 && cursor.moveToNext()) {
            results.add(ContentUris.withAppendedId(collection, cursor.getLong(0)))
        }
    }
    return results
}

@Composable
internal fun GalleryFaces(busy: Boolean, names: List<String>, save: (String, Candidate) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val groups = remember { mutableStateListOf<Candidate>() }
    var selected by remember { mutableStateOf<Candidate?>(null) }
    var label by remember { mutableStateOf("") }
    var offset by remember { mutableIntStateOf(0) }
    var job by remember { mutableStateOf<Job?>(null) }
    var status by remember { mutableStateOf("") }
    var done by remember { mutableStateOf(false) }
    fun scan() {
        job = scope.launch {
            try {
                val page = withContext(Dispatchers.IO) { galleryPage(context, offset) }
                var skipped = 0
                for (uri in page) {
                    status = "Checking photo ${offset + 1} · ${groups.size} groups"
                    val faces = withContext(Dispatchers.IO) {
                        try { FaceEngine.scan(context, uri) }
                        catch (e: Exception) { skipped++; emptyList() }
                    }
                    for (face in faces) {
                        val match = groups.indices.maxByOrNull { similarity(groups[it].vector, face.vector) }
                        if (match != null && similarity(groups[match].vector, face.vector) >= 0.45) {
                            groups[match] = groups[match].copy(count = groups[match].count + 1)
                        } else groups.add(face)
                    }
                    offset++
                    if (groups.size >= 150) break
                }
                done = page.size < 40 || groups.size >= 150
                status = "$offset checked · ${groups.size} groups" +
                    (if (skipped > 0) " · $skipped skipped in batch" else "") +
                    (if (groups.size >= 150) " · Group limit reached" else "")
            } catch (e: CancellationException) {
                status = "Stopped after $offset photos"
                throw e
            } catch (e: Exception) {
                status = "Cannot access photos. Check gallery permission."
            } catch (e: LinkageError) {
                status = "Face recognition unavailable."
            } finally {
                job = null
            }
        }
    }
    val permissions = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it.values.any { granted -> granted }) scan() else status = "Photo access denied."
    }
    Text("Find people in photos", style = MaterialTheme.typography.titleMedium)
    Text("Scan 40 recent photos at a time on this device. Tap a face to save it with permission. Unconfirmed groups clear when you leave this tab.",
        style = MaterialTheme.typography.bodySmall)
    Row {
        if (job != null) {
            OutlinedButton(onClick = { job?.cancel() }) { Text("Stop scan") }
        } else if (!done) {
            OutlinedButton(enabled = !busy, onClick = {
                if (permissions.any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) scan()
                else request.launch(permissions)
            }) { Text(if (offset == 0) "Scan gallery" else "Scan next 40") }
        }
        if (job == null && offset > 0) TextButton(onClick = {
            groups.clear()
            offset = 0
            done = false
            status = ""
        }) { Text("Clear groups") }
    }
    if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(groups) { group ->
            Column(Modifier.clickable(enabled = !busy) { selected = group; label = "" }) {
                Image(group.image.asImageBitmap(), "Select face", Modifier.size(88.dp))
                Text("× ${group.count}", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
    selected?.let { face ->
        val valid = label.isNotBlank() && !label.trim().equals(OWNER, true) &&
            !label.trim().equals("Unknown", true)
        AlertDialog(onDismissRequest = { selected = null }, title = { Text("Save this face") },
            text = {
                Column {
                    Image(face.image.asImageBitmap(), "Selected face", Modifier.size(112.dp))
                    TextButton(onClick = { save(OWNER, face); selected = null }) {
                        Text(if (OWNER in names) "Add to my face" else "This is me")
                    }
                    OutlinedTextField(label, { label = it.take(40) }, singleLine = true,
                        label = { Text("Other person’s name") })
                }
            },
            confirmButton = { TextButton(enabled = valid, onClick = {
                save(label.trim(), face)
                selected = null
            }) { Text(if (label.trim() in names) "Add sample" else "Save person") } },
            dismissButton = { TextButton(onClick = { selected = null }) { Text("Cancel") } })
    }
}
