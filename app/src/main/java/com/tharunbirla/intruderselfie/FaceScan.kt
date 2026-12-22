package com.tharunbirla.intruderselfie

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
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
        "Turn slightly to the opposite side", "Scan complete")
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
                while (isActive && samples.size < 3) {
                    delay(300)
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
                    if (span < 34f) {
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
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Face scan · ${samples.size}/3", style = MaterialTheme.typography.titleLarge)
                Text("Estimated 3D mesh guides three views. Only face templates are saved.")
                if (samples.size < 3) Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                    AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
                    Canvas(Modifier.fillMaxSize()) {
                        points?.let { mesh ->
                            for (i in mesh.indices step 3) {
                                drawCircle(Color.Cyan.copy(alpha = 0.7f), 1.4.dp.toPx(),
                                    Offset(mesh[i] / 192f * size.width, mesh[i + 1] / 192f * size.height))
                            }
                        }
                    }
                }
                Text(message)
                Row {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Button(enabled = samples.size == 3, onClick = { onSave(samples.toList()) }) {
                        Text("Save scan")
                    }
                }
            }
        }
    }
}
