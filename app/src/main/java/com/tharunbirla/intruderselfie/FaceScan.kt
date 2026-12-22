package com.tharunbirla.intruderselfie

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.geometry.Size
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import kotlin.math.abs

@Composable
internal fun FaceScan(onDismiss: () -> Unit, onSave: (List<Candidate>) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val view = remember { PreviewView(context).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
    } }
    val samples = remember { mutableStateListOf<Candidate>() }
    var points by remember { mutableStateOf<FloatArray?>(null) }
    var message by remember { mutableStateOf("Opening front camera…") }
    val prompts = listOf("Look straight ahead", "Turn slightly to one side",
        "Turn to the other side", "Scan complete")
    LaunchedEffect(view) {
        val preview = Preview.Builder().build()
        var provider: ProcessCameraProvider? = null
        try {
            val future = ProcessCameraProvider.getInstance(context)
            provider = withContext(Dispatchers.IO) { future.get() }
            preview.setSurfaceProvider(view.surfaceProvider)
            provider.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_FRONT_CAMERA, preview)
            FaceMesh(context).use { mesh ->
                var firstTurn = 0f
                var previous: Candidate? = null
                while (isActive && samples.size < 3) {
                    delay(160)
                    val prior = previous
                    previous = null
                    val bitmap = view.bitmap ?: continue
                    val side = minOf(bitmap.width, bitmap.height)
                    val crop = Bitmap.createBitmap(bitmap, (bitmap.width - side) / 2,
                        (bitmap.height - side) / 2, side, side)
                    val xyz = withContext(Dispatchers.Default) { mesh.landmarks(crop) }
                    points = xyz
                    if (xyz == null) {
                        message = "Center your face in good light."
                        continue
                    }
                    val span = abs(xyz[263 * 3] - xyz[33 * 3])
                    if (abs(xyz[3] - 96f) > 48f || abs(xyz[4] - 96f) > 46f) {
                        message = "Center your face in the oval."
                        continue
                    }
                    if (span < 42f) {
                        message = "Move closer."
                        continue
                    }
                    val turn = (xyz[263 * 3 + 2] - xyz[33 * 3 + 2]) / span
                    val pose = if (samples.size == 2) turn * firstTurn else abs(turn)
                    if (!poseMatches(samples.size, pose)) {
                        message = prompts[samples.size]
                        continue
                    }
                    val face = withContext(Dispatchers.Default) {
                        // Front preview is mirrored. Match the unmirrored camera JPEG.
                        val scaled = Bitmap.createScaledBitmap(crop, 480, 480, true)
                        val frame = Bitmap.createBitmap(scaled, 0, 0, 480, 480,
                            Matrix().apply { setScale(-1f, 1f) }, true)
                        FaceEngine.scan(context, frame).singleOrNull()
                    }
                    if (face == null) {
                        message = "Keep exactly one face in view."
                        continue
                    }
                    if (samples.isNotEmpty() && similarity(samples.first().vector, face.vector) < 0.35) {
                        message = "Face changed. Turn less and try again."
                        continue
                    }
                    val issue = imageIssue(face.image)
                    if (issue != null) {
                        message = issue
                        continue
                    }
                    if (prior == null || similarity(prior.vector, face.vector) < 0.62) {
                        previous = face
                        message = "Hold steady…"
                        continue
                    }
                    if (samples.size == 1) firstTurn = if (turn > 0) 1f else -1f
                    samples.add(face)
                    message = prompts[samples.size]
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message = "Scan unavailable. Check camera access or choose a photo."
        } catch (e: LinkageError) {
            message = "Scan unavailable on this device."
        } finally {
            provider?.unbind(preview)
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false
    )) {
        val accent = MaterialTheme.colorScheme.primaryContainer
        Surface(Modifier.fillMaxSize(), color = Color(0xFF101418), contentColor = Color.White) {
            Column(Modifier.safeDrawingPadding().padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Face scan", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close scan") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    repeat(3) { index ->
                        Box(Modifier.weight(1f).height(5.dp).clip(MaterialTheme.shapes.small)
                            .background(if (index < samples.size) accent else Color.White.copy(alpha = 0.25f)))
                    }
                }
                Spacer(Modifier.height(12.dp))
                ScanGuidance(samples.size, prompts[samples.size], message) {
                    if (samples.size < 3) Box(Modifier.aspectRatio(1f).clip(MaterialTheme.shapes.extraLarge)) {
                        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
                        Canvas(Modifier.fillMaxSize()) {
                            drawOval(Color.White.copy(alpha = 0.85f), Offset(size.width * .14f, size.height * .06f),
                                Size(size.width * .72f, size.height * .88f), style = Stroke(2.dp.toPx()))
                            points?.let { mesh ->
                                for (i in mesh.indices step 3) {
                                    drawCircle(Color.White.copy(alpha = 0.5f), 0.85.dp.toPx(),
                                        Offset(mesh[i] / 192f * size.width, mesh[i + 1] / 192f * size.height))
                                }
                            }
                        }
                    } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        samples.forEach {
                            Image(it.image.asImageBitmap(), "Captured pose",
                                Modifier.weight(1f).aspectRatio(1f).clip(MaterialTheme.shapes.large))
                        }
                    }
                }
                if (samples.size == 3) Button(onClick = { onSave(samples.toList()) },
                    modifier = Modifier.fillMaxWidth()) { Text("Save scan") }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
internal fun ColumnScope.ScanGuidance(
    completed: Int, pose: String, feedback: String, preview: @Composable BoxScope.() -> Unit
) {
    val hint = when {
        completed == 3 -> "Review the three views and save your scan."
        feedback == pose -> "Use even light and keep your eyes visible."
        else -> feedback
    }
    Text("View ${(completed + 1).coerceAtMost(3)} of 3", style = MaterialTheme.typography.labelLarge,
        color = Color.LightGray)
    Spacer(Modifier.height(4.dp))
    Text(pose, style = MaterialTheme.typography.headlineSmall, color = Color.White,
        textAlign = TextAlign.Center)
    Spacer(Modifier.height(6.dp))
    Text(hint, style = MaterialTheme.typography.titleMedium, color = Color(0xFF99E8D6),
        textAlign = TextAlign.Center, minLines = 2)
    Spacer(Modifier.height(8.dp))
    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter, content = preview)
}

private fun imageIssue(face: Bitmap): String? {
    val pixels = IntArray(face.width * face.height)
    face.getPixels(pixels, 0, face.width, 0, 0, face.width, face.height)
    var brightness = 0L
    var edges = 0L
    var count = 0
    for (y in face.height / 4 until 3 * face.height / 4) {
        for (x in face.width / 4 until 3 * face.width / 4) {
            val i = y * face.width + x
            val green = android.graphics.Color.green(pixels[i])
            brightness += green
            edges += abs(green - android.graphics.Color.green(pixels[i - 1]))
            count++
        }
    }
    return when {
        brightness < count * 25 -> "Find brighter light."
        brightness > count * 235 -> "Move away from glare."
        edges < count * 2 -> "Hold still for a sharper picture."
        else -> null
    }
}
