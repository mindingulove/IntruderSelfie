package com.tharunbirla.intruderselfie

import android.Manifest
import android.content.Intent
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.PhotoLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import android.text.format.DateUtils
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tharunbirla.intruderselfie.ui.theme.IntruderSelfieTheme
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun MainScreen(viewModel: MainViewModel) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch { viewModel.faceGallery.observe() }
            launch { viewModel.observeRecognition() }
            viewModel.observeGallery()
        }
    }
    val appEnabled by viewModel.appEnabled.collectAsState()
    val capturedPhotos by viewModel.capturedPhotos.collectAsState()
    val selectedPhotos by viewModel.selectedPhotos.collectAsState()
    val previewPhotoUri by viewModel.previewPhotoUri.collectAsState()

    val labels by viewModel.labels.collectAsState()
    val predictions by viewModel.automaticTags.collectAsState()
    val rejected by viewModel.rejected.collectAsState()
    val automaticTags = remember(predictions, rejected) {
        predictions.mapValues { (key, name) ->
            if ("$key|${personKey(name)}" in rejected) NOT_RECOGNIZED else name
        }
    }
    val hidden by viewModel.hidden.collectAsState()
    var filter by rememberSaveable { mutableStateOf("All") }
    var edit by remember { mutableStateOf<Pair<CapturedPhoto, String?>?>(null) }
    val issues by viewModel.qualityIssues.collectAsState()
    val showFiltered by viewModel.faceGallery.showFiltered.collectAsState()
    val galleryPhotos = remember(capturedPhotos, issues, showFiltered, labels) {
        if (showFiltered) capturedPhotos else capturedPhotos.filterNot {
            it.markKey !in labels && it.markKey in issues
        }
    }
    val albums = remember(galleryPhotos, labels, automaticTags, hidden) {
        peopleAlbums(galleryPhotos, labels, automaticTags, hidden)
    }
    var person by rememberSaveable { mutableStateOf<String?>(null) }
    var batchEdit by remember { mutableStateOf(false) }
    val mainGrid = rememberLazyGridState()
    val albumGrid = androidx.compose.runtime.key(person) { rememberLazyGridState() }
    val albumName = person?.let { chosen -> albums.keys.firstOrNull { personKey(it) == personKey(chosen) } }
    val ungrouped = remember(galleryPhotos, albums, hidden) {
        ungroupedPhotos(galleryPhotos, albums, hidden)
    }
    val visible = when {
        person != null -> albums[albumName].orEmpty()
        filter == "Ungrouped" -> ungrouped
        filter == "Hidden" -> capturedPhotos.filter { it.markKey in hidden }
        filter == "Mine" -> albums[OWNER].orEmpty()
        else -> galleryPhotos.filter { it.markKey !in hidden }
    }
    val selected = capturedPhotos.filter { it.uri in selectedPhotos }
    // Keep selected photos available if recognition finishes during selection.
    val displayed = if (selected.isEmpty()) visible else (visible + selected).distinctBy { it.uri }
    val revision by FaceEngine.revision.collectAsState()
    var knownNames by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(revision) {
        knownNames = withContext(Dispatchers.IO) {
            runCatching { FaceEngine.profiles(viewModel.getApplication()).keys.toList() }.getOrDefault(emptyList())
        }
    }
    val suggestions = (knownNames + labels.values).distinctBy(::personKey)
    val tabState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    var faces by rememberSaveable { mutableStateOf(false) }
    fun openAlbum(name: String?) {
        viewModel.clearSelection()
        faces = false
        person = name
    }
    BackHandler(enabled = !faces && (selectedPhotos.isNotEmpty() || person != null)) {
        if (selectedPhotos.isNotEmpty()) viewModel.clearSelection() else openAlbum(null)
    }
    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = !faces, onClick = { openAlbum(null) },
                    icon = { Icon(Icons.Default.PhotoLibrary, null) }, label = { Text("Gallery") })
                NavigationBarItem(selected = faces, onClick = {
                    viewModel.clearSelection()
                    faces = true
                }, icon = { Icon(Icons.Default.Face, null) }, label = { Text("Faces") })
            }
        },
        topBar = {
            TopAppBar(
                title = {
                    AnimatedVisibility(
                        visible = selectedPhotos.isEmpty(),
                        enter = fadeIn(),
                        exit = fadeOut()
                    ) {
                        Text(if (faces) "Face recognition" else person ?: "Intruder Selfie",
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    AnimatedVisibility(
                        visible = selectedPhotos.isNotEmpty(),
                        enter = fadeIn(),
                        exit = fadeOut()
                    ) {
                        Text("${selectedPhotos.size} selected")
                    }
                },
                navigationIcon = {
                    if (selectedPhotos.isNotEmpty()) {
                        IconButton(onClick = { viewModel.clearSelection() }) {
                            Icon(Icons.Default.Close, "Clear selection")
                        }
                    } else if (!faces && person != null) {
                        IconButton(onClick = { openAlbum(null) }) {
                            Icon(Icons.Default.ArrowBack, "Back to main gallery")
                        }
                    }
                },
                actions = {
                    if (!faces && selectedPhotos.isEmpty()) SettingsButton("Gallery") {
                        PreferenceRow("Intruder detection", appEnabled, viewModel::toggleAppEnabled)
                        HorizontalDivider()
                        UnlockHistorySetting(appEnabled)
                        HorizontalDivider()
                        ActivityTimelineSetting()
                        HorizontalDivider()
                        FlashSetting(viewModel)
                        HorizontalDivider()
                        LocationSetting(viewModel)
                        HorizontalDivider()
                        NetworkSetting(viewModel)
                        HorizontalDivider()
                        QualitySetting(viewModel.faceGallery, issues.size)
                    }
                    if (selected.isNotEmpty()) SelectionActions(
                        count = selected.size, hidden = filter == "Hidden" && person == null,
                        canClear = selected.any { it.markKey in labels },
                        label = { viewModel.labelPhotos(selected, it) },
                        edit = {
                            val photo = selected.singleOrNull()
                            if (photo == null) batchEdit = true
                            else edit = photo to labels[photo.markKey]?.takeUnless { it == OWNER }
                        },
                        hide = { viewModel.hidePhotos(selected, selected.first().markKey !in hidden) },
                        delete = { viewModel.deleteSelectedPhotos() },
                        reject = albumName?.let { title -> { viewModel.rejectGroup(selected, title) } }
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    navigationIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    actionIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            )
        }
    ) { paddingValues ->
        if (faces) {
            tabState.SaveableStateProvider("faces") {
                FacesScreen(viewModel, Modifier.galleryViewport(paddingValues), albums, ::openAlbum, suggestions, capturedPhotos, hidden, labels)
            }
            return@Scaffold
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            state = if (person == null) mainGrid else albumGrid,
            modifier = Modifier.galleryViewport(paddingValues),
            contentPadding = galleryPadding(horizontal = 16.dp, top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (person == null) {
                if (filter == "All" && albums.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text("People", Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
                    }
                    items(albums.keys.toList(), key = { "album:$it" }) { name ->
                        AlbumCover(name, albums.getValue(name), selectedPhotos.isEmpty()) { openAlbum(name) }
                    }
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        // Captured Photos Section Header
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Start
                        ) {
                            Icon(
                                imageVector = Icons.Default.CameraAlt,
                                contentDescription = "Camera Icon",
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (filter == "Ungrouped") "Ungrouped photos · ${ungrouped.size}" else "Captured photos",
                                style = MaterialTheme.typography.headlineSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            @Composable
                            fun GalleryOption(title: String) {
                                FilterChip(selected = filter == title, onClick = {
                                    viewModel.clearSelection()
                                    filter = title
                                }, label = { Text(title) })
                            }
                            GalleryOption("All")
                            GalleryOption("Mine")
                            GalleryOption("Hidden")
                            if (issues.isNotEmpty() || showFiltered) {
                                FilterChip(selected = showFiltered, onClick = {
                                    viewModel.clearSelection()
                                    viewModel.faceGallery.toggleFiltered()
                                }, label = { Text("Show filtered · ${issues.size}") })
                            }
                            GalleryOption("Ungrouped")
                        }
                    }
                }
            }
            if (displayed.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = when {
                                capturedPhotos.any { it.markKey !in automaticTags } -> "Loading photo labels…"
                                person == null && filter == "Ungrouped" -> "No ungrouped photos."
                                else -> "No photos here yet."
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Icon(
                            imageVector = Icons.Default.CameraAlt,
                            contentDescription = "No photos icon",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.size(64.dp)
                        )
                    }
                }
            }
            fun androidx.compose.foundation.lazy.grid.LazyGridScope.photoTiles(photos: List<CapturedPhoto>) {
                items(photos, key = { it.uri.toString() }) { photo ->
                    val isSelected = selectedPhotos.contains(photo.uri)
                    val label = labels[photo.markKey]
                    val automatic = automaticTags[photo.markKey] ?: "Loading label…"
                    PhotoItem(
                        photo = photo,
                        label = label ?: automatic,
                        albumPerson = albumName,
                        isSelected = isSelected,
                        onLongPress = { viewModel.togglePhotoSelection(photo.uri) },
                        onTap = {
                            if (selectedPhotos.isNotEmpty()) {
                                viewModel.togglePhotoSelection(photo.uri)
                            } else {
                                viewModel.setPreviewPhoto(photo.uri)
                            }
                        }
                    )
                }
            }
            if (person == null && filter == "All") {
                val (loose, grouped) = gallerySections(displayed, albums)
                if (loose.isNotEmpty()) {
                    item(key = "ungrouped-heading", span = { GridItemSpan(maxLineSpan) }) {
                        Text("Ungrouped photos · ${loose.size}", Modifier.padding(vertical = 8.dp),
                            style = MaterialTheme.typography.titleMedium)
                    }
                    photoTiles(loose)
                }
                if (grouped.isNotEmpty()) {
                    item(key = "grouped-heading", span = { GridItemSpan(maxLineSpan) }) {
                        Text("Grouped photos · ${grouped.size}", Modifier.padding(vertical = 8.dp),
                            style = MaterialTheme.typography.titleMedium)
                    }
                    photoTiles(grouped)
                }
            } else photoTiles(displayed)
        }

        // Full-screen image preview dialog
        previewPhotoUri?.let { uri ->
            // Find the photo object to get details
            val photo = capturedPhotos.find { it.uri == uri }
            if (photo != null) {
                PhotoPreviewDialog(
                    photo = photo,
                    label = labels[photo.markKey],
                    albumPerson = albumName,
                    suggestions = suggestions,
                    onLabel = { name ->
                        if (name == OWNER) viewModel.labelPhotos(listOf(photo), OWNER)
                        else edit = photo to name
                    },
                    onFaceSaved = { viewModel.restorePhotos(listOf(photo), it) },
                    onDismiss = { viewModel.setPreviewPhoto(null) },
                    onDelete = { viewModel.deleteSinglePhoto(uri) },
                    reject = albumName?.let { title -> { viewModel.rejectGroup(listOf(photo), title) } }
                )
            }
        }
        if (batchEdit && selected.isNotEmpty()) {
            BatchNameDialog(selected.size, suggestions, selected.mapNotNull { automaticTags[it.markKey] },
                dismiss = { batchEdit = false }) {
                viewModel.labelPhotos(selected, it)
                batchEdit = false
            }
        }
        edit?.let { (photo, initial) ->
            PhotoLabelDialog(photo, initial, suggestions, automaticTags[photo.markKey], dismiss = { edit = null }) { name, face ->
                viewModel.labelPhotos(listOf(photo), name, face)
                edit = null
            }
        }
    }
    val choice by viewModel.ownerChoice.collectAsState()
    choice?.let { request ->
        PickMyFace(request.faces, { request.answer.complete(null) }) { request.answer.complete(it) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PhotoItem(
    photo: CapturedPhoto,
    albumPerson: String?,
    label: String?,
    isSelected: Boolean,
    onLongPress: () -> Unit,
    onTap: () -> Unit
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        modifier = Modifier
            .aspectRatio(1f)
            .clip(MaterialTheme.shapes.medium)
            .combinedClickable(
                onClick = onTap,
                onLongClick = onLongPress
            )
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.BottomStart
        ) {
            AlbumPicture(photo, albumPerson, Modifier.fillMaxSize())

            // Timestamp overlay
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f)),
                            startY = 0f,
                            endY = 150f
                        )
                    )
                    .align(Alignment.BottomCenter)
                    .padding(8.dp)
            ) {
                Text(
                    text = formatTimestamp(photo.timestamp),
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (label != null) {
                Surface(Modifier.align(Alignment.TopStart).padding(5.dp),
                    color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.small) {
                    Text(label, Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            // Selection overlay
            if (isSelected) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)),
                    contentAlignment = Alignment.TopEnd
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "Selected",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(4.dp)
                            .size(24.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoPreviewDialog(
    photo: CapturedPhoto,
    albumPerson: String?,
    label: String?,
    suggestions: List<String>,
    onLabel: (String?) -> Unit,
    onFaceSaved: (String) -> Unit,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    reject: (() -> Unit)? = null
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.Default.ArrowBack,
                                contentDescription = "Back",
                                tint = Color.White
                            )
                        }
                    },
                    actions = {
                        if (reject != null) CompositionLocalProvider(LocalContentColor provides Color.White) {
                            GroupCorrectionMenu(reject)
                        }
                        IconButton(onClick = onDelete) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "Delete",
                                tint = Color.White
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Black.copy(alpha = 0.4f)
                    )
                )
            },
            containerColor = Color.Black,
            content = { padding ->
                val context = LocalContext.current
                var picked by remember(photo.uri) { mutableStateOf<DetectedFace?>(null) }
                picked?.let { FaceNameDialog(it, suggestions, onFaceSaved) { picked = null } }
                var details by remember(photo.uri) { mutableStateOf(emptyMap<String, String>()) }
                val revision by FaceEngine.revision.collectAsState()
                val timelineRevision by ActivityMonitor.revision.collectAsState()
                LaunchedEffect(photo.uri, label, revision, timelineRevision) {
                    details = withContext(Dispatchers.IO) {
                        val original = context.photoDetails(photo).mapKeys {
                            if (it.key == "Face matches") "At capture" else it.key
                        }
                        val current = runCatching {
                            val profiles = FaceEngine.profiles(context)
                            if (profiles.isEmpty()) "Off" else
                                matchFaces(profiles, PhotoRecognition.faces(context, photo.uri).map { it.vector }).summary
                        }.getOrDefault("Analysis unavailable")
                        mapOf("Current match" to current) + original
                    }
                }
                BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
                    val imageHeight = maxHeight * 0.62f
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        AlbumPicture(photo, albumPerson, Modifier.fillMaxWidth().height(imageHeight), preview = true)
                        Column(Modifier.fillMaxWidth().padding(20.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { onLabel(label?.takeUnless { it == OWNER }) }) {
                                    Text(label?.takeUnless { it == OWNER } ?: "Edit name", color = Color.White)
                                }
                                if (label == OWNER) {
                                    AddMySample(photo, onSaved = { onFaceSaved(OWNER) })
                                } else Button(onClick = { onLabel(OWNER) }) { Text("It’s me") }
                            }
                            FaceCrops(photo.uri) { picked = it }
                            Text("Photo details", color = Color.White,
                                style = MaterialTheme.typography.titleLarge)
                            Spacer(Modifier.height(12.dp))
                            details.forEach { (label, detail) ->
                                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                    Text(label, modifier = Modifier.weight(0.36f),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color.LightGray)
                                    Text(detail, modifier = Modifier.weight(0.64f),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color.White)
                                }
                            }
                        }
                    }
                }
            }
        )
    }
}

@Composable
fun formatTimestamp(timestamp: Long): String {
    val date = Date(timestamp)
    return DateUtils.getRelativeTimeSpanString(
        timestamp,
        System.currentTimeMillis(),
        DateUtils.MINUTE_IN_MILLIS,
        DateUtils.FORMAT_ABBREV_RELATIVE
    ).toString() + " at " + SimpleDateFormat("hh:mm a", Locale.getDefault()).format(date)
}

@Preview(showBackground = true)
@Composable
fun PreviewMainScreen() {
    IntruderSelfieTheme {
        // You'll need to mock a ViewModel for preview, or use a dummy one
        // For actual app run, viewModel() will provide the real instance
        MainScreen(viewModel = viewModel())
    }
}
@Composable
private fun FlashSetting(viewModel: MainViewModel) {
    val context = LocalContext.current
    val enabled by viewModel.flashEnabled.collectAsState()
    val permission = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.setFlashEnabled(Settings.canDrawOverlays(context))
    }
    LifecycleResumeEffect(Unit) {
        if (!Settings.canDrawOverlays(context)) viewModel.setFlashEnabled(false)
        onPauseOrDispose { }
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("Low-light screen flash", style = MaterialTheme.typography.bodyLarge)
            Text(
                "The white flash gets brighter in darker rooms and fades as light increases. Requires Display over other apps.",
                style = MaterialTheme.typography.bodySmall
            )
        }
        Switch(checked = enabled, onCheckedChange = { checked ->
            if (!checked || Settings.canDrawOverlays(context)) {
                viewModel.setFlashEnabled(checked)
            } else {
                val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}"))
                try {
                    permission.launch(intent)
                } catch (e: android.content.ActivityNotFoundException) {
                    Toast.makeText(context, "Screen flash unavailable on this device", Toast.LENGTH_LONG).show()
                }
            }
        })
    }
}

@Composable
private fun NetworkSetting(viewModel: MainViewModel) {
    val context = LocalContext.current
    val enabled by viewModel.networkEnabled.collectAsState()
    var precise by remember { mutableStateOf(context.hasFineLocation()) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        precise = context.hasFineLocation()
        viewModel.checkServiceState()
    }
    LifecycleResumeEffect(Unit) {
        precise = context.hasFineLocation()
        onPauseOrDispose { }
    }
    PreferenceRow("Save network", enabled, viewModel::setNetworkEnabled)
    Text("Save the active connection with each photo. Wi-Fi names and mobile carriers appear when available.",
        style = MaterialTheme.typography.bodySmall)
    if (enabled && !precise) {
        Text("Wi-Fi names require precise location permission and Location turned on.",
            style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { request.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION)) }) { Text("Allow Wi-Fi names") }
    }
}

@Composable
private fun LocationSetting(viewModel: MainViewModel) {
    val context = LocalContext.current
    val enabled by viewModel.locationEnabled.collectAsState()
    fun granted() = context.hasLocationPermission()
    fun setEnabled(value: Boolean) = viewModel.setLocationEnabled(value)
    val permission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        setEnabled(granted())
    }
    LifecycleResumeEffect(Unit) {
        if (enabled && !granted()) setEnabled(false)
        onPauseOrDispose { }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("Save location", style = MaterialTheme.typography.bodyLarge)
            Text(
                "At each unlock, save a recent GPS or network location privately with the photo log.",
                style = MaterialTheme.typography.bodySmall
            )
        }
        Switch(checked = enabled, onCheckedChange = { checked ->
            if (!checked || granted()) {
                setEnabled(checked)
            } else {
                permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION))
            }
        })
    }
}
