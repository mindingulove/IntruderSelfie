package com.tharunbirla.intruderselfie

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class DetectedFace(val candidate: Candidate, val name: String?)

internal fun detectedFaces(context: Context, uri: Uri): List<DetectedFace> {
    val profiles = FaceEngine.profiles(context)
    return PhotoRecognition.faces(context, uri).map { DetectedFace(it, profiles.match(it.vector)) }
}

internal fun coverFace(faces: List<DetectedFace>, name: String): Candidate? {
    val match = faces.firstOrNull { it.name != null && personKey(it.name) == personKey(name) }
    return match?.candidate ?: faces.singleOrNull()?.takeIf { it.name == null }?.candidate
}

@Composable
internal fun FaceCrops(uri: Uri, onChoose: (DetectedFace) -> Unit) {
    val context = LocalContext.current
    val revision by FaceEngine.revision.collectAsState()
    var faces by remember(uri) { mutableStateOf(emptyList<DetectedFace>()) }
    LaunchedEffect(uri, revision) {
        faces = withContext(Dispatchers.IO) {
            runCatching { detectedFaces(context, uri) }.getOrDefault(emptyList())
        }
    }
    if (faces.isEmpty()) return
    Text("Tap a face to name it", style = MaterialTheme.typography.labelLarge)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(vertical = 8.dp)) {
        items(faces) { face ->
            Card(onClick = { onChoose(face) }) {
                Column(Modifier.width(104.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Image(face.candidate.image.asImageBitmap(), "Detected face",
                        Modifier.size(104.dp).clip(MaterialTheme.shapes.medium))
                    Text(face.name ?: NOT_RECOGNIZED, Modifier.padding(6.dp),
                        style = MaterialTheme.typography.labelMedium, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
internal fun PickMyFace(faces: List<Candidate>, dismiss: () -> Unit, save: (Candidate) -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text("Which face is yours?") },
        text = {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(faces) { face ->
                    Card(onClick = { save(face) }) {
                        Image(face.image.asImageBitmap(), "Choose this face", Modifier.size(112.dp))
                    }
                }
            }
        },
        confirmButton = {}, dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}

@Composable
internal fun FaceNameDialog(face: DetectedFace, suggestions: List<String>, onSaved: (String) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    var name by remember { mutableStateOf(face.name.orEmpty()) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    if (saving) LaunchedEffect(Unit) {
        val label = name.trim().let { if (it.equals(OWNER, true)) OWNER else it }
        val result = withContext(Dispatchers.IO) {
            runCatching { FaceEngine.enrollSample(context, label, face.candidate) }.getOrNull()
        }
        if (result != null) {
            onSaved(label)
            android.widget.Toast.makeText(context, result, android.widget.Toast.LENGTH_SHORT).show()
            close()
        } else { saving = false; error = true }
    }
    AlertDialog(onDismissRequest = { if (!saving) close() }, title = { Text("Name this face") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Image(face.candidate.image.asImageBitmap(), "Selected face", Modifier.size(112.dp))
                Text("Only this face will be added to recognition.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(name, { name = it.take(40) }, enabled = !saving, singleLine = true,
                    label = { Text("Name") })
                if (!saving) NameSuggestions(name, listOf(OWNER) + suggestions) { name = it }
                if (error) Text("Could not save face.", color = MaterialTheme.colorScheme.error)
            }
        }, confirmButton = {
            TextButton(enabled = !saving && name.isNotBlank() && !name.trim().equals("Unknown", true) &&
                !name.trim().equals(NOT_RECOGNIZED, true), onClick = { saving = true }) { Text("Save face") }
        }, dismissButton = { TextButton(enabled = !saving, onClick = close) { Text("Cancel") } })
}
