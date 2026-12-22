package com.tharunbirla.intruderselfie

import android.content.ContentUris
import android.provider.MediaStore
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage

internal data class FaceAlbum(val title: String, val ids: Set<Long>, val candidate: Candidate? = null, val grouped: Boolean = true,
                              val members: Map<Long, Long> = emptyMap())
internal fun devicePhoto(id: Long) = CapturedPhoto(
    ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id), 0L)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun FaceAlbumDialog(album: FaceAlbum, suggestions: List<String>, viewModel: MainViewModel,
                            captured: Map<Long, CapturedPhoto>, close: () -> Unit, name: (Candidate) -> Unit) {
    var preview by remember { mutableStateOf(album.ids.singleOrNull()) }
    var selection by remember { mutableStateOf(emptySet<Long>()) }
    var picked by remember { mutableStateOf<DetectedFace?>(null) }
    var editing by remember { mutableStateOf(false) }
    val labels by viewModel.labels.collectAsState()
    val hidden by viewModel.hidden.collectAsState()
    fun photo(id: Long) = captured[id] ?: devicePhoto(id)
    fun toggle(id: Long) { selection = if (id in selection) selection - id else selection + id }
    fun back() {
        when {
            preview != null && album.ids.size > 1 -> preview = null
            selection.isNotEmpty() -> selection = emptySet()
            else -> close()
        }
    }
    fun reject(ids: Set<Long>) {
        if (album.candidate != null) viewModel.detachFaces(album.candidate.groupId, ids)
        else viewModel.rejectGroup(ids.map(::photo), album.title)
        close()
    }
    val chosen = selection.map(::photo)
    fun applyLabel(label: String?) {
        viewModel.labelPhotos(chosen, label)
        close()
    }
    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(topBar = {
            TopAppBar(title = {
                Text(if (selection.isEmpty()) album.title else "${selection.size} selected", maxLines = 1)
            }, navigationIcon = {
                IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            }, actions = {
                if (selection.isNotEmpty()) {
                    val unhide = chosen.all { it.markKey in hidden }
                    SelectionActions(selection.size, unhide, chosen.any { it.markKey in labels },
                        label = ::applyLabel, edit = { editing = true },
                        hide = { viewModel.hidePhotos(chosen, !unhide); close() },
                        reject = if (album.grouped) ({ reject(selection) }) else null)
                } else {
                    if (album.grouped) preview?.let { id ->
                        GroupCorrectionMenu { reject(setOf(id)) }
                    }
                    if (preview == null) album.candidate?.let { face ->
                        TextButton(onClick = { name(face) }) { Text("Name face") }
                    }
                    IconButton(onClick = close) { Icon(Icons.Default.Close, "Close album") }
                }
            })
        }) { padding ->
            val id = preview
            if (id != null) {
                Column(Modifier.galleryViewport(padding).padding(horizontal = 12.dp, vertical = 8.dp)) {
                    AlbumPicture(photo(id), album.title.takeIf { album.grouped || album.candidate != null },
                        Modifier.weight(1f).fillMaxWidth(), album.members[id] ?: album.candidate?.groupId,
                        preview = true)
                    FaceCrops(photo(id).uri) { picked = it }
                }
            } else LazyVerticalGrid(GridCells.Fixed(3), Modifier.galleryViewport(padding),
                contentPadding = galleryPadding(),
                verticalArrangement = Arrangement.spacedBy(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                items(album.ids.sortedDescending(), key = { it }) { item ->
                    Box(Modifier.aspectRatio(1f).combinedClickable(
                        onLongClick = { toggle(item) },
                        onClick = { if (selection.isEmpty()) preview = item else toggle(item) })) {
                        AlbumPicture(photo(item), album.title.takeIf { album.grouped }, Modifier.fillMaxSize(),
                            album.members[item] ?: album.candidate?.groupId)
                        if (item in selection) SelectedBadge(Modifier.align(Alignment.TopEnd))
                    }
                }
            }
        }
        picked?.let { face ->
            FaceNameDialog(face, suggestions, onSaved = { name ->
                preview?.let { viewModel.restorePhotos(listOf(photo(it)), name) }
            }) { picked = null; close() }
        }
        if (editing) BatchNameDialog(chosen.size, suggestions, listOf(album.title).filter { it != "Unnamed" },
            dismiss = { editing = false }, save = ::applyLabel)
    }
}

@Composable
internal fun SelectedBadge(modifier: Modifier) {
    Surface(modifier.padding(4.dp), color = MaterialTheme.colorScheme.primary,
        shape = androidx.compose.foundation.shape.CircleShape) {
        Icon(Icons.Default.CheckCircle, "Selected", Modifier.size(28.dp), tint = Color.White)
    }
}

@Composable
internal fun AlbumPicture(photo: CapturedPhoto, person: String?, modifier: Modifier,
                          groupId: Long? = null, preview: Boolean = false) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var full by remember(photo.uri, person, groupId) { mutableStateOf(false) }
    var face by remember(photo.uri, person, groupId) { mutableStateOf<Candidate?>(null) }
    var loading by remember(photo.uri, person, groupId) { mutableStateOf(person != null) }
    if (person != null) LaunchedEffect(photo.uri, person, groupId) {
        face = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val id = photo.uri.lastPathSegment?.toLongOrNull()
                val cached = if (id != null && groupId != null) indexedFace(context.noBackupFilesDir, groupId, id) else null
                cached ?: coverFace(detectedFaces(context, photo.uri), person)
            }.getOrNull()
        }
        loading = false
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val crop = face
        when {
            loading -> CircularProgressIndicator(Modifier.size(24.dp))
            crop != null && !full -> androidx.compose.foundation.Image(
                crop.image.asImageBitmap(), "Face close-up", Modifier.fillMaxSize(),
                contentScale = if (preview) ContentScale.Fit else ContentScale.Crop)
            else -> AsyncImage(photo.uri, "Photo", Modifier.fillMaxSize(),
                contentScale = if (preview) ContentScale.Fit else ContentScale.Crop)
        }
        if (preview && crop != null) FilledTonalButton(
            onClick = { full = !full }, modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
        ) { Text(if (full) "Show face" else "Full photo") }
    }
}
