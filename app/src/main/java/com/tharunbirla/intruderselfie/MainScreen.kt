package com.tharunbirla.intruderselfie

import android.Manifest
import android.content.Intent
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.PhotoLibrary
import kotlinx.coroutines.Dispatchers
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
import coil.compose.rememberAsyncImagePainter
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
            viewModel.observeGallery()
        }
    }
    val appEnabled by viewModel.appEnabled.collectAsState()
    val capturedPhotos by viewModel.capturedPhotos.collectAsState()
    val selectedPhotos by viewModel.selectedPhotos.collectAsState()
    val previewPhotoUri by viewModel.previewPhotoUri.collectAsState()

    var faces by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = !faces, onClick = { faces = false },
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
                        Text(if (faces) "Face recognition" else "Intruder Selfie")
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
                    AnimatedVisibility(
                        visible = selectedPhotos.isNotEmpty(),
                        enter = fadeIn(),
                        exit = fadeOut()
                    ) {
                        IconButton(onClick = { viewModel.clearSelection() }) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Clear selection"
                            )
                        }
                    }
                },
                actions = {
                    AnimatedVisibility(
                        visible = selectedPhotos.isNotEmpty(),
                        enter = fadeIn(),
                        exit = fadeOut()
                    ) {
                        IconButton(onClick = { viewModel.deleteSelectedPhotos() }) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "Delete selected photos",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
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
            FacesScreen(viewModel, Modifier.padding(paddingValues))
            return@Scaffold
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier.fillMaxSize().padding(paddingValues),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    // App Toggle Switch Section
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Enable Intruder Detection",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Switch(
                                checked = appEnabled,
                                onCheckedChange = { isChecked ->
                                    viewModel.toggleAppEnabled(isChecked)
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = MaterialTheme.colorScheme.primary,
                                    checkedTrackColor = MaterialTheme.colorScheme.primaryContainer
                                )
                            )
                        }
                        HorizontalDivider()
                        FlashSetting(viewModel)
                        HorizontalDivider()
                        LocationSetting(viewModel)
                    }

                    Spacer(modifier = Modifier.height(24.dp))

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
                            text = "Captured Photos",
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                }
            }
            if (capturedPhotos.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = "No intruder photos captured yet.",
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
            items(capturedPhotos, key = { it.uri.toString() }) { photo ->
                val isSelected = selectedPhotos.contains(photo.uri)
                PhotoItem(
                    photo = photo,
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

        // Full-screen image preview dialog
        previewPhotoUri?.let { uri ->
            // Find the photo object to get details
            val photo = capturedPhotos.find { it.uri == uri }
            if (photo != null) {
                PhotoPreviewDialog(
                    photo = photo,
                    onDismiss = { viewModel.setPreviewPhoto(null) },
                    onDelete = { viewModel.deleteSinglePhoto(uri) }
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PhotoItem(
    photo: CapturedPhoto,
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
            Image(
                painter = rememberAsyncImagePainter(photo.uri),
                contentDescription = "Intruder photo taken at ${formatTimestamp(photo.timestamp)}",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )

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
    onDismiss: () -> Unit,
    onDelete: () -> Unit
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
                var details by remember(photo.uri) { mutableStateOf(emptyMap<String, String>()) }
                LaunchedEffect(photo.uri) {
                    details = withContext(Dispatchers.IO) { context.photoDetails(photo) }
                }
                BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
                    val imageHeight = maxHeight * 0.62f
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        Image(
                            painter = rememberAsyncImagePainter(photo.uri),
                            contentDescription = "Unlock selfie",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth().height(imageHeight)
                        )
                        Column(Modifier.fillMaxWidth().padding(20.dp)) {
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
                "Briefly lights the screen for unlock selfies in the dark. Requires Display over other apps.",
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
private fun LocationSetting(viewModel: MainViewModel) {
    val context = LocalContext.current
    val enabled by viewModel.locationEnabled.collectAsState()
    val permission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.setLocationEnabled(context.hasLocationPermission())
    }
    LifecycleResumeEffect(Unit) {
        if (enabled && !context.hasLocationPermission()) viewModel.setLocationEnabled(false)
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
            if (!checked || context.hasLocationPermission()) {
                viewModel.setLocationEnabled(checked)
            } else {
                permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION))
            }
        })
    }
}
