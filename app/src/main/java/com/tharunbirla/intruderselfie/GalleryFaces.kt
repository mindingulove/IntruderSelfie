package com.tharunbirla.intruderselfie

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.graphics.Bitmap
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Close
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
internal fun GalleryFaces(index: FaceGalleryIndex, busy: Boolean, profiles: Profiles, thumbnails: Map<String, Bitmap>, modifier: Modifier,
    captured: List<CapturedPhoto>, hiddenPhotos: Set<String>, labels: Map<String, String>,
    albums: Map<String, List<CapturedPhoto>>, openAlbum: (String) -> Unit, suggestions: List<String>,
    viewModel: MainViewModel, assign: (List<String>, String?, List<Candidate>) -> Unit,
    remove: (String) -> Unit, rename: (String, String) -> Unit, save: (String, Candidate) -> Unit,
    header: @Composable ColumnScope.() -> Unit) {
    val names = profiles.keys
    val context = LocalContext.current
    val groups by index.groups.collectAsState()
    val loaded by index.loaded.collectAsState()
    val enrolled by index.enrolled.collectAsState()
    val status by index.status.collectAsState()
    val paused by index.paused.collectAsState()
    val allowed by index.allowed.collectAsState()
    var selected by remember { mutableStateOf<Candidate?>(null) }
    var label by remember { mutableStateOf("") }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        index.refresh()
    }
    val prefs = remember { context.getSharedPreferences(AppConstants.PREFS_NAME, Context.MODE_PRIVATE) }
    var hidden by remember { mutableStateOf(prefs.getStringSet("hiddenPeople", emptySet()).orEmpty().map(::hiddenKey).toSet()) }
    var showHidden by remember { mutableStateOf(false) }
    fun toggleHidden(key: String) {
        hidden = if (key in hidden) hidden - key else hidden + key
        prefs.edit().putStringSet("hiddenPeople", hidden).apply()
    }
    var editing by remember { mutableStateOf<String?>(null) }
    editing?.let { person ->
        val valid = label.isNotBlank() && !label.trim().equals("Unknown", true) &&
            !label.trim().equals(OWNER, true) && label.trim() != person
        AlertDialog(onDismissRequest = { editing = null }, title = { Text(person) },
            text = {
                Column {
                    OutlinedTextField(label, { label = it.take(40) },
                        singleLine = true, label = { Text("Name") })
                    NameSuggestions(label, suggestions - OWNER - person) { label = it }
                    TextButton(onClick = { remove(person); editing = null }) {
                        Text("Remove profile", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = { TextButton(enabled = valid, onClick = {
                if (personKey(person) in hidden) toggleHidden(personKey(person))
                rename(person, label.trim())
                editing = null
            }) { Text("Save name") } },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } })
    }
    val matches = remember(profiles) { java.util.WeakHashMap<FloatArray, String>() }
    val pictures = thumbnails.toMutableMap()
    val rejected by viewModel.rejected.collectAsState()
    val issues by index.filtered.collectAsState()
    val showFiltered by index.showFiltered.collectAsState()
    var current by remember { mutableStateOf<FaceAlbum?>(null) }
    val capturesById = captured.associateBy { it.uri.lastPathSegment!!.toLong() }
    val assigned = linkedMapOf<String, MutableSet<Long>>()
    val members = mutableMapOf<String, MutableMap<Long, Long>>()
    val rejectedMembers = mutableListOf<Pair<Long, Long>>()
    val library by index.photoIds.collectAsState()
    val captureIssues by viewModel.qualityIssues.collectAsState()
    val checked by viewModel.automaticTags.collectAsState()
    val external = remember(library, captured, groups, showFiltered) {
        val detected = if (showFiltered) library else groups.flatMapTo(linkedSetOf()) { it.photoIds }
        detected.filter { it !in capturesById }.associateWith { devicePhoto(it) }
    }
    val externalLabels = remember(external, labels, hiddenPhotos, showFiltered, issues) { external.mapNotNull { (id, photo) ->
        labels[photo.markKey]?.takeIf { photo.markKey !in hiddenPhotos && (showFiltered || id !in issues) }
            ?.let { id to it }
    }.toMap() }
    val titles = (names + albums.keys + externalLabels.values).distinctBy(::personKey).associateBy(::personKey)
    for ((id, person) in externalLabels) {
        assigned.getOrPut(titles.getValue(personKey(person))) { linkedSetOf() }.add(id)
    }
    val hiddenIds = external.filterValues { it.markKey in hiddenPhotos }.keys
    val excluded = hiddenIds + capturesById.filterValues { it.markKey in hiddenPhotos }.keys
    val flagged = issues.keys + capturesById.filterValues { it.markKey in captureIssues }.keys
    val indexed = remember(groups) { groups.flatMapTo(hashSetOf()) { it.photoIds } }
    // App captures may be accessible even without permission to index the photo library.
    val librarySet = remember(library) { library.toHashSet() }
    val missing = capturesById.filter { (id, photo) ->
        id !in indexed && id !in excluded && photo.markKey in checked && (!allowed || paused || id !in librarySet)
    }
    var extra by remember { mutableStateOf(emptyList<Candidate>()) }
    LaunchedEffect(missing) {
        extra = withContext(Dispatchers.IO) {
            missing.flatMap { (id, photo) ->
                runCatching { PhotoRecognition.faces(context, photo.uri, photo.stamp) }.getOrDefault(emptyList()).map {
                    it.copy(photoIds = setOf(id), poorIds = if (it.issue == null) emptySet() else setOf(id))
                }
            }
        }
    }
    for ((person, photos) in albums) {
        val target = titles.getValue(personKey(person))
        photos.mapNotNullTo(assigned.getOrPut(target) { linkedSetOf() }) { it.uri.lastPathSegment?.toLongOrNull() }
    }
    val unknown = mutableListOf<Candidate>()
    val manual = externalLabels + capturesById.mapNotNull { (id, photo) -> labels[photo.markKey]?.let { id to it } }
    val multi = mutableSetOf<Long>()
    val seen = mutableSetOf<Long>()
    for (group in groups + extra) for (id in group.photoIds) if (!seen.add(id)) multi.add(id)
    for (group in groups + extra) {
        val saved = enrolled[group.groupId]?.takeIf { it in names }
        val ids = group.photoIds.filterTo(linkedSetOf()) {
            it !in excluded && (it !in manual || it in multi) &&
                (saved != null || showFiltered || (it !in flagged && it !in group.poorIds))
        }
        if (ids.isEmpty()) continue
        val person = saved ?: matches.getOrPut(group.vector) { profiles.match(group.vector).orEmpty() }
        if (person.isEmpty()) {
            unknown.add(group.copy(photoIds = ids, count = ids.size))
        } else {
            val title = titles.getValue(personKey(person))
            val accepted = ids.filterNot { id ->
                rejectionKey(capturesById[id] ?: devicePhoto(id), title) in rejected
            }
            if (accepted.size < ids.size) {
                val detached = ids - accepted.toSet()
                for (id in detached) {
                    if (group.groupId == 0L) unknown.add(group)
                    else rejectedMembers.add(group.groupId to id)
                }
            }
            if (accepted.isEmpty()) continue
            if (accepted.size == ids.size) pictures.putIfAbsent(title, group.image)
            assigned.getOrPut(title) { linkedSetOf() }.addAll(accepted)
            val photos = members.getOrPut(title) { mutableMapOf() }
            for (id in accepted) photos[id] = group.groupId
        }
    }
    var restoredCrops by remember(rejectedMembers) { mutableStateOf(emptyList<Candidate>()) }
    LaunchedEffect(rejectedMembers) {
        restoredCrops = withContext(Dispatchers.IO) {
            rejectedMembers.mapNotNull { (group, id) ->
                runCatching { indexedFace(context.noBackupFilesDir, group, id) }.getOrNull()
            }
        }
    }
    unknown.addAll(restoredCrops)
    val singleFaces = unknown.filter { it.count == 1 && (showHidden || it.hideKey !in hidden) }
    // Originals without any detected crop are available only in the explicit review view.
    val loose = if (showFiltered) ungroupedIds((capturesById.keys + external.keys).toList(),
        assigned.values, emptyList(), excluded + seen) else emptyList()
    val unnamed = unknown.filter { it.count > 1 && (showHidden || it.hideKey !in hidden) }
    current?.let { album ->
        FaceAlbumDialog(album, suggestions, viewModel, capturesById, { current = null }) { face -> current = null; selected = face }
    }
    fun open(person: String) {
        val ids = assigned[person].orEmpty()
        val existing = albums.keys.firstOrNull { personKey(it) == personKey(person) }
        if (members[person].isNullOrEmpty() && existing != null && albums[existing]?.size == ids.size) openAlbum(existing)
        else if (ids.isNotEmpty()) current = FaceAlbum(person, ids, members = members[person].orEmpty())
    }
    var selection by remember { mutableStateOf(emptySet<String>()) }
    var batchEdit by remember { mutableStateOf(false) }
    val selectedPhotos = selection.mapNotNull { it.removePrefix("photo:").toLongOrNull() }
        .map { capturesById[it] ?: devicePhoto(it) }
    val selectedNames = titles.values.filter { personKey(it) in selection }
    val selectedGroups = unknown.filter { it.hideKey in selection }
    fun toggle(key: String) { selection = if (key in selection) selection - key else selection + key }
    fun applySelection(target: String?) {
        val named = selectedNames.filter { it in names }
        val labeled = selectedNames.flatMap { assigned[it].orEmpty() }
            .map { capturesById[it] ?: devicePhoto(it) }.filter { it.markKey in labels }
        if (labeled.isNotEmpty() || selectedPhotos.isNotEmpty()) viewModel.labelPhotos(labeled + selectedPhotos, target)
        if (named.isNotEmpty() || selectedGroups.isNotEmpty()) assign(named, target, selectedGroups)
        selection = emptySet()
        batchEdit = false
    }
    androidx.activity.compose.BackHandler(selection.isNotEmpty()) { selection = emptySet() }
    if (batchEdit) BatchNameDialog(selection.size, suggestions, selectedNames,
        dismiss = { batchEdit = false }, noun = if (selectedPhotos.isEmpty()) "groups" else "photos", save = ::applySelection)
    Column(modifier.fillMaxSize()) {
    if (selection.isNotEmpty()) {
        val unhide = selection.all { it in hidden }
        Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { selection = emptySet() }) {
                    Icon(Icons.Default.Close, "Clear selection")
                }
                Text("${selection.size} selected", Modifier.weight(1f))
                SelectionActions(selection.size, unhide, selectedNames.isNotEmpty(),
                    label = ::applySelection, edit = {
                        when {
                            selection.size > 1 -> batchEdit = true
                            selectedGroups.isNotEmpty() -> {
                                selected = selectedGroups.first()
                                label = ""
                                selection = emptySet()
                            }
                            selectedNames.firstOrNull() in names -> {
                                editing = selectedNames.first()
                                label = selectedNames.first()
                                selection = emptySet()
                            }
                            else -> batchEdit = true
                        }
                    }, hide = {
                        if (selectedPhotos.isNotEmpty()) viewModel.hidePhotos(selectedPhotos, true)
                        val keys = selection.filterNot { it.startsWith("photo:") }
                        hidden = if (unhide) hidden - keys.toSet() else hidden + keys
                        prefs.edit().putStringSet("hiddenPeople", hidden).apply()
                        selection = emptySet()
                    })
            }
        }
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(96.dp), modifier = Modifier.weight(1f).fillMaxWidth(),
        contentPadding = galleryPadding(horizontal = 16.dp, top = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                header()
                assigned[OWNER]?.let { mine ->
                    FilledTonalButton(onClick = { open(OWNER) }, modifier = Modifier.fillMaxWidth()) {
                        Text("My photos · ${mine.size}")
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Other people", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    SettingsButton("Other people") {
                        if (allowed) {
                            PreferenceRow("Automatic gallery scan", !paused) { index.pause(!it) }
                            if (paused) TextButton(onClick = { index.clear() }) { Text("Clear scanned groups") }
                        }
                        QualitySetting(index)
                        if (hidden.isNotEmpty()) PreferenceRow("Show hidden", showHidden) { showHidden = it }
                    }
                }
                Text("Tap a group to view photos. Hold a face to name or hide it.",
                    style = MaterialTheme.typography.bodySmall)
                if (!allowed) OutlinedButton(onClick = { request.launch(galleryPermissions) }) {
                    Text("Allow photo access")
                }
                if (hiddenIds.isNotEmpty()) TextButton(onClick = { current = FaceAlbum("Hidden", hiddenIds, grouped = false) }) {
                    Text("Hidden photos · ${hiddenIds.size}")
                }
                if (issues.isNotEmpty()) FilterChip(showFiltered, onClick = { index.toggleFiltered() },
                    label = { Text("Show filtered · ${issues.size}") })
                if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
            }
        }
        items(titles.values.filter { it != OWNER && (showHidden || personKey(it) !in hidden) }
            .sortedByDescending { assigned[it]?.size ?: 0 }, key = { "person:$it" }) { person ->
            val key = personKey(person)
            val count = assigned[person]?.size ?: if (allowed && !loaded) -1 else 0
            val album = albums.entries.firstOrNull { personKey(it.key) == personKey(person) }
            PersonTile(pictures[person], person, !busy, key in hidden, count,
                preview = album?.value?.firstOrNull()?.uri ?: assigned[person]?.firstOrNull()?.let { devicePhoto(it).uri },
                checked = key in selection, toggle = { toggle(key) }) {
                when {
                    selection.isNotEmpty() -> toggle(key)
                    count < 0 -> Unit
                    count > 0 -> open(person)
                    else -> { editing = person; label = person }
                }
            }
        }
        if (unnamed.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            Text("Unnamed groups", style = MaterialTheme.typography.titleMedium)
        }
        items(unnamed.sortedByDescending { it.count },
            key = { "group:${it.groupId}" }) { group ->
            PersonTile(group.image, null, !busy, group.hideKey in hidden, group.count,
                checked = group.hideKey in selection, toggle = { toggle(group.hideKey) }) {
                if (selection.isEmpty()) current = FaceAlbum("Unnamed", group.photoIds, group)
                else toggle(group.hideKey)
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text("Ungrouped faces · ${singleFaces.size}", style = MaterialTheme.typography.titleLarge)
        }
        items(singleFaces, key = { "single:${it.groupId}:${it.photoIds.single()}:${it.hideKey}" }) { face ->
            val key = face.hideKey
            UngroupedTile(face.photoIds.single(), key in selection, image = face.image, toggle = { toggle(key) }) {
                if (selection.isNotEmpty()) toggle(key)
                else current = FaceAlbum("Ungrouped", face.photoIds, face, grouped = false)
            }
        }
        if (loose.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            Text("Photos without face crops · ${loose.size}", style = MaterialTheme.typography.titleMedium)
        }
        items(loose, key = { "photo:$it" }) { id ->
            val key = "photo:$id"
            UngroupedTile(id, key in selection, toggle = { toggle(key) }) {
                if (selection.isNotEmpty()) toggle(key)
                else current = FaceAlbum("Ungrouped", setOf(id), grouped = false)
            }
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
                    OutlinedTextField(label, { label = it.take(40) }, singleLine = true,
                        label = { Text("Other person’s name") })
                    val likely = remember(profiles, face.vector) {
                        profiles.filterKeys { it != OWNER }.mapValues { (_, vectors) ->
                            vectors.maxOf { similarity(it, face.vector) }
                        }.filterValues { it >= 0.30 }.toList().sortedByDescending { it.second }.map { it.first }
                    }
                    NameSuggestions(label, suggestions - OWNER, likely.take(1)) { label = it }
                    TextButton(onClick = { save(OWNER, face); selected = null }) {
                        Text(if (OWNER in names) "Add to my face" else "This is me")
                    }
                }
            },
            confirmButton = { TextButton(enabled = valid, onClick = {
                save(label.trim(), face)
                selected = null
            }) { Text(if (names.any { personKey(it) == personKey(label.trim()) }) "Add sample" else "Save person") } },
            dismissButton = { TextButton(onClick = { selected = null }) { Text("Cancel") } })
    }
}

private val Candidate.hideKey get() = "face:${vector.contentHashCode()}"

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PersonTile(image: Bitmap?, name: String?, enabled: Boolean, hidden: Boolean, count: Int,
                       preview: android.net.Uri? = null, checked: Boolean, toggle: () -> Unit, open: () -> Unit) {
    Box {
        Column(Modifier.clip(MaterialTheme.shapes.medium).combinedClickable(enabled = enabled,
            onClick = open, onLongClick = toggle),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val photo = Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.medium)
            if (image == null && preview != null) coil.compose.AsyncImage(preview, null, photo, contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            else if (image == null) Icon(Icons.Default.Face, null, photo)
            else Image(image.asImageBitmap(), null, photo)
            Text(name ?: "Unnamed", style = MaterialTheme.typography.titleSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(when (count) {
                -1 -> "Loading…"
                1 -> "1 photo"
                else -> "$count photos"
            }, style = MaterialTheme.typography.labelMedium)
            if (hidden) Text("Hidden", style = MaterialTheme.typography.labelSmall)
        }
        if (checked) SelectedBadge(Modifier.align(Alignment.TopEnd))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UngroupedTile(id: Long, checked: Boolean, image: Bitmap? = null, toggle: () -> Unit, open: () -> Unit) {
    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.medium)
        .combinedClickable(onClick = open, onLongClick = toggle)) {
        if (image != null) Image(image.asImageBitmap(), "Ungrouped face", Modifier.fillMaxSize(),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        else coil.compose.AsyncImage(devicePhoto(id).uri, "Ungrouped photo", Modifier.fillMaxSize(),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        if (checked) SelectedBadge(Modifier.align(Alignment.TopEnd))
    }
}
