package com.tharunbirla.intruderselfie

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PhotoLabelDialog(photo: CapturedPhoto, initial: String?, suggestions: List<String>, match: String?, dismiss: () -> Unit,
                              save: (String, Candidate?) -> Unit) {
    var name by remember { mutableStateOf(initial.orEmpty()) }
    var candidates by remember { mutableStateOf<List<Candidate>?>(null) }
    var chosen by remember { mutableStateOf<Candidate?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val context = LocalContext.current
    LaunchedEffect(photo.uri) {
        candidates = withContext(Dispatchers.IO) {
            runCatching { PhotoRecognition.faces(context, photo.uri) }.getOrDefault(emptyList())
        }
    }
    val label = name.trim().let { if (it.equals(OWNER, true)) OWNER else it }
    if (saving) LaunchedEffect(Unit) {
        val ok = withContext(Dispatchers.IO) {
            runCatching { FaceEngine.update(context, label, null, listOf(requireNotNull(chosen))) }.isSuccess
        }
        if (ok) save(label, chosen) else { saving = false; error = true }
    }
    AlertDialog(onDismissRequest = { if (!saving) dismiss() },
        title = { Text(if (initial == OWNER) "It’s me" else "Edit name") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (initial != OWNER) OutlinedTextField(name, { name = it.take(40) },
                    enabled = !saving, label = { Text("Name") }, singleLine = true)
                if (initial != OWNER && !saving) {
                    NameSuggestions(name, suggestions, listOfNotNull(match)) { name = it }
                }
                Text("One label per photo. Optionally pick one face to add to recognition.",
                    style = MaterialTheme.typography.bodySmall)
                if (candidates == null) LinearProgressIndicator()
                else if (candidates.isNullOrEmpty()) Text("No usable face found. You can still save a label.")
                else LazyVerticalGrid(GridCells.Adaptive(72.dp), Modifier.heightIn(max = 200.dp)) {
                    items(candidates.orEmpty()) { face ->
                        Box(Modifier.padding(4.dp).clickable(enabled = !saving) {
                            chosen = if (chosen == face) null else face
                        }) {
                            Image(face.image.asImageBitmap(), "Use face", Modifier.fillMaxWidth().aspectRatio(1f))
                            if (chosen == face) Checkbox(true, null)
                        }
                    }
                }
                if (error) Text("Could not save profile.", color = MaterialTheme.colorScheme.error)
            }
        }, confirmButton = {
            TextButton(enabled = !saving && label.isNotBlank() && !label.equals("Unknown", true),
                onClick = { if (chosen == null || label == OWNER) save(label, chosen) else saving = true }) {
                Text(if (chosen == null) "Save label" else "Save and enroll")
            }
        }, dismissButton = { TextButton(enabled = !saving, onClick = dismiss) { Text("Cancel") } })
}

// A photo already labeled Me needs an actual sample, never another label-only save.
@Composable
internal fun AddMySample(photo: CapturedPhoto, onSaved: () -> Unit,
                         scan: (android.content.Context, android.net.Uri) -> List<Candidate> = { context, uri -> PhotoRecognition.faces(context, uri) }) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember(photo.uri) { mutableStateOf(false) }
    var feedback by remember(photo.uri) { mutableStateOf<String?>(null) }
    var choices by remember(photo.uri) { mutableStateOf(emptyList<Candidate>()) }
    fun add(selected: Candidate? = null) {
        if (busy) return
        busy = true
        feedback = null
        choices = emptyList()
        scope.launch {
            try {
                val faces = if (selected != null) listOf(selected)
                    else withContext(Dispatchers.IO) { scan(context, photo.uri) }
                when (faces.size) {
                    0 -> feedback = "No face detected. Try a clearer photo."
                    1 -> {
                        var onSavedOnMain = false
                        feedback = withContext(Dispatchers.IO) {
                            val confirmed = FaceEngine.profiles(context, confirmedOnly = true)
                            when {
                                OWNER !in confirmed -> "Add a reference photo or scan in Myself first."
                                confirmed.sampleScore(faces.single().vector) == null -> "Match too low. Sample not added."
                                else -> FaceEngine.enrollSample(context, OWNER, faces.single(), photo.markKey)
                                    .also { onSavedOnMain = true }
                            }
                        }
                        if (onSavedOnMain) onSaved()
                    }
                    else -> choices = faces
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                feedback = "Could not add sample. Try again."
            } catch (e: LinkageError) {
                feedback = "Face recognition unavailable."
            } finally {
                busy = false
            }
        }
    }
    Column {
        Button(enabled = !busy, onClick = { add() }) {
            Text(if (busy) "Adding sample…" else "Me · Add sample")
        }
        feedback?.let { Text(it, color = androidx.compose.ui.graphics.Color.White,
            style = MaterialTheme.typography.bodySmall) }
    }
    if (choices.isNotEmpty()) PickMyFace(choices, { choices = emptyList() }) { add(it) }
}
