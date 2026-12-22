package com.tharunbirla.intruderselfie

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage

internal fun rejectionKey(photo: CapturedPhoto, name: String) = "${photo.markKey}|${personKey(name)}"

internal fun restoreMatches(rejected: Set<String>, photos: Collection<CapturedPhoto>, name: String): Set<String> =
    rejected - photos.map { rejectionKey(it, name) }.toSet()

internal fun peopleAlbums(
    photos: List<CapturedPhoto>, labels: Map<String, String>,
    matches: Map<String, String>, hidden: Set<String>
): Map<String, List<CapturedPhoto>> {
    val albums = linkedMapOf<String, MutableList<CapturedPhoto>>()
    val spellings = linkedMapOf<String, String>()
    photos.filter { it.markKey !in hidden }.forEach { photo ->
        labels[photo.markKey]?.let { spellings.putIfAbsent(personKey(it), it) }
    }
    for (photo in photos) {
        val key = photo.markKey
        if (key in hidden) continue
        val name = labels[key] ?: matches[key] ?: continue
        if (name.isBlank() || name == NOT_RECOGNIZED) continue
        val canonical = spellings.getOrPut(personKey(name)) { name }
        albums.getOrPut(canonical) { mutableListOf() }.add(photo)
    }
    return albums
}

internal fun gallerySections(
    visible: List<CapturedPhoto>, albums: Map<String, List<CapturedPhoto>>
): Pair<List<CapturedPhoto>, List<CapturedPhoto>> {
    val grouped = albums.values.flatten().toHashSet()
    return visible.partition { it !in grouped }
}

internal fun ungroupedPhotos(
    photos: List<CapturedPhoto>, albums: Map<String, List<CapturedPhoto>>, hidden: Set<String>
): List<CapturedPhoto> {
    return gallerySections(photos.filter { it.markKey !in hidden }, albums).first
}

internal fun ungroupedIds(
    library: List<Long>, assigned: Collection<Set<Long>>, unnamed: Collection<Set<Long>>,
    excluded: Set<Long>
): List<Long> {
    val grouped = assigned.flatten().toHashSet()
    unnamed.filter { it.size > 1 }.forEach { grouped.addAll(it) }
    return library.filter { it !in grouped && it !in excluded }
}

@Composable
internal fun AlbumCover(name: String, photos: List<CapturedPhoto>, enabled: Boolean, open: () -> Unit) {
    val context = LocalContext.current
    val revision by FaceEngine.revision.collectAsState()
    val cover = photos.first().uri
    var crop by remember(cover, name, revision) { mutableStateOf<Candidate?>(null) }
    LaunchedEffect(cover, name, revision) {
        crop = withContext(Dispatchers.IO) {
            runCatching { coverFace(detectedFaces(context, cover), name) }.getOrNull()
        }
    }
    Card(onClick = open, enabled = enabled, modifier = Modifier.padding(2.dp).fillMaxWidth()) {
        val image = Modifier.fillMaxWidth().aspectRatio(1f)
        val face = crop
        if (face == null) AsyncImage(cover, null, image, contentScale = ContentScale.Crop)
        else Image(face.image.asImageBitmap(), null, image)
        Column(Modifier.padding(10.dp)) {
            Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            Text(if (photos.size == 1) "1 photo" else "${photos.size} photos",
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun SelectionActions(
    count: Int, hidden: Boolean, canClear: Boolean, label: (String?) -> Unit,
    edit: () -> Unit, hide: () -> Unit, delete: (() -> Unit)? = null, reject: (() -> Unit)? = null
) {
    var expanded by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) { Icon(Icons.Default.MoreVert, "Photo actions") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("Edit name") }, leadingIcon = { Icon(Icons.Default.Edit, null) },
                onClick = { expanded = false; edit() })
            if (reject != null) DropdownMenuItem(text = { Text("Not from this group") },
                leadingIcon = { Icon(Icons.Default.PersonRemove, null) },
                onClick = { expanded = false; reject() })
            if (canClear) DropdownMenuItem(text = { Text("Clear label") },
                leadingIcon = { Icon(Icons.Default.LabelOff, null) },
                onClick = { expanded = false; label(null) })
            DropdownMenuItem(text = { Text(if (hidden) "Unhide" else "Hide") },
                leadingIcon = { Icon(if (hidden) Icons.Default.Visibility else Icons.Default.VisibilityOff, null) },
                onClick = { expanded = false; hide() })
            if (delete != null) DropdownMenuItem(text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(Icons.Default.Delete, null) },
                onClick = { expanded = false; confirm = true })
            DropdownMenuItem(text = { Text("It’s me") }, leadingIcon = { Icon(Icons.Default.Person, null) },
                onClick = { expanded = false; label(OWNER) })
        }
    }
    if (confirm && delete != null) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(if (count == 1) "Delete photo?" else "Delete $count photos?") },
        text = { Text("This permanently removes the selected photos and their capture logs.") },
        confirmButton = { TextButton(onClick = { confirm = false; delete() }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}

@Composable
internal fun BatchNameDialog(count: Int, suggestions: List<String>, matches: List<String>, dismiss: () -> Unit, noun: String = "photos", save: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = dismiss,
        title = { Text("Label $count $noun") },
        text = {
            Column {
                OutlinedTextField(name, { name = it.take(40) }, singleLine = true,
                    label = { Text("Name") })
                NameSuggestions(name, suggestions, matches) { name = it }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && !name.trim().equals(NOT_RECOGNIZED, true),
                onClick = { save(name.trim().let { if (it.equals(OWNER, true)) OWNER else it }) }) {
                Text("Apply to all")
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}

@Composable
internal fun GroupCorrectionMenu(reject: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) { Icon(Icons.Default.MoreVert, "Group actions") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("Not from this group") },
                leadingIcon = { Icon(Icons.Default.PersonRemove, null) },
                onClick = { expanded = false; reject() })
        }
    }
}
