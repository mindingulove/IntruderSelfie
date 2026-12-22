package com.tharunbirla.intruderselfie

import android.app.*
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.core.app.ServiceCompat
import android.graphics.ImageFormat
import android.hardware.camera2.*
import android.media.ImageReader
import android.os.*
import android.provider.MediaStore
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.*
import android.Manifest

/**
 * Foreground service that:
 * 1. Shows a sticky notification
 * 2. Dynamically registers a receiver for ACTION_USER_PRESENT.
 * 3. On unlock, opens the front camera, captures one still picture.
 * 4. Saves it to Pictures/IntruderSelfie (using MediaStore for modern Android).
 */
class IntruderDetectionService : Service() {

    companion object {
        private const val TAG = "IntruderService"
        private const val NOTIF_ID = 101
        private const val CHANNEL_ID = "INTRUDER_CHANNEL"
    }

    private var cameraDevice: CameraDevice? = null
    private var backgroundHandler: Handler? = null
    @Volatile private var backgroundThread: HandlerThread? = null
    private var imageReader: ImageReader? = null

    private var previewReader: ImageReader? = null
    private var flash: UnlockFlash? = null
    private var wakeLight: UnlockFlash? = null

    private val prefs by lazy { getSharedPreferences(AppConstants.PREFS_NAME, MODE_PRIVATE) }
    private var locationEnabled = false
    private var location: UnlockLocation? = null
    private lateinit var trigger: UnlockEvent
    private var capturedAt = 0L
    private val main = Handler(Looper.getMainLooper())

    // Dynamic BroadcastReceiver for ACTION_USER_PRESENT
    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_ON || intent.action == Intent.ACTION_SCREEN_OFF) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) {
                    ActivityMonitor.finish(context, System.currentTimeMillis(), "Screen off")
                }
                wakeLight?.finish()
                wakeLight = null
                if (intent.action == Intent.ACTION_SCREEN_ON && prefs.getBoolean(AppConstants.KEY_FLASH, false)) {
                    // Read light while the lock screen is up. No overlay or camera until the event.
                    wakeLight = UnlockFlash(this@IntruderDetectionService).apply { start(false) }
                }
                return
            }
            if (intent.action == Intent.ACTION_USER_PRESENT) {
                if (!prefs.getBoolean(AppConstants.KEY_APP_ENABLED, true)) return
                val event = UnlockEvent(System.currentTimeMillis(), true)
                ActivityMonitor.unlock(context, event)
                if (backgroundThread != null) ActivityMonitor.discard(event)
                UnlockHistory.record(context, event)
                captureAttempt(event)
            }
        }
    }

    private fun captureAttempt(event: UnlockEvent) {
        if (backgroundThread != null) return // History still records overlapping attempts.
        trigger = event
        try {
            val recentLux = wakeLight?.recentLux()
            wakeLight?.finish()
            wakeLight = null
            flash = UnlockFlash(this).apply {
                start(prefs.getBoolean(AppConstants.KEY_FLASH, false), recentLux)
            }
            if (locationEnabled) {
                val sample = UnlockLocation(this)
                location = sample
                sample.start(this)
                main.postDelayed({ sample.stop() }, 5000)
            }
            openFrontCamera()
        } catch (e: Exception) {
            Log.w(TAG, "Camera unavailable for this attempt", e)
            stopCameraResources()
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "Service created.")
        createNotificationChannel()
        updateForeground()

        // Register the dynamic receiver
        val filter = IntentFilter(Intent.ACTION_USER_PRESENT).apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        registerReceiver(unlockReceiver, filter)
        UnlockHistory.onFailedAttempt = ::captureAttempt
        Log.d(TAG, "Dynamically registered UnlockBroadcastReceiver.")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "Service started or restarted.")
        updateForeground()
        // The service is now running. It will wait for the unlockReceiver to trigger the camera.
        // If it was started by MainActivity, it's already running.
        // If it was restarted by system (due to START_STICKY), it will re-register the receiver.
        return START_STICKY // Change to START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /* -------------------------------------------------- */
    /* Foreground notification helpers                    */
    /* -------------------------------------------------- */
    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannels(listOf(
            NotificationChannel(CHANNEL_ID, "Monitoring", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel("monitor_sound", "Monitoring with sound", NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel("other_face", "Face alerts", NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel("quiet_face", "Silent face alerts", NotificationManager.IMPORTANCE_LOW)
        ))
    }

    private fun notifyOtherFace(title: String, event: UnlockEvent) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val silent = prefs.getBoolean(AppConstants.KEY_SILENT, true)
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val channel = if (silent) "quiet_face" else "other_face"
        val redacted = NotificationCompat.Builder(this, channel)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Face alert")
            .setContentText("Review the latest selfie in Gallery.")
            .build()
        val detail = if (event.unlocked) "Screen unlocked" else "Failed unlock attempt"
        val notification = NotificationCompat.Builder(this, channel)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().setBigContentTitle(detail).bigText(title))
            .setPublicVersion(redacted)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setSilent(silent)
            .build()
        getSystemService(NotificationManager::class.java).notify(102, notification)
    }

    private fun updateForeground() {
        locationEnabled = prefs.getBoolean(AppConstants.KEY_LOCATION, false) && hasLocationPermission()
        val camera = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        val wifi = prefs.getBoolean(AppConstants.KEY_NETWORK, false) && hasFineLocation()
        if (!locationEnabled) {
            location?.stop()
            location = null
        }
        if (locationEnabled || wifi) {
            try {
                ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(),
                    camera or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                return
            } catch (e: SecurityException) {
                Log.w(TAG, "Location unavailable for this session", e)
                locationEnabled = false
            }
        }
        location?.stop()
        location = null
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(), camera)
    }

    private fun buildNotification(): Notification {
        val silent = prefs.getBoolean(AppConstants.KEY_SILENT, true)
        return NotificationCompat.Builder(this, if (silent) CHANNEL_ID else "monitor_sound")
            .setSilent(silent)
            .setOnlyAlertOnce(true)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Intruder Selfie Running")
            .setContentText(if (locationEnabled) "Saving unlock selfies with location" else "Monitoring screen lock events")
            .build()
    }

    /* -------------------------------------------------- */
    /* Camera plumbing                                    */
    /* -------------------------------------------------- */
    private fun openFrontCamera() {
        // Ensure only one background thread
        if (backgroundThread == null || !backgroundThread!!.isAlive) {
            backgroundThread = HandlerThread("CameraBg").apply { start() }
            backgroundHandler = Handler(backgroundThread!!.looper)
        }

        val manager = getSystemService(CameraManager::class.java)
        val cameraId = manager.cameraIdList.firstOrNull { id ->
            manager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        } ?: run {
            Log.e(TAG, "No front camera found!")
            stopCameraResources() // Only stop camera resources, not the service itself
            return
        }

        try {
            if (ActivityCompat.checkSelfPermission(
                    this,
                    Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                Log.d(TAG, "Opening camera: $cameraId")
                manager.openCamera(cameraId, stateCallback, backgroundHandler)
            } else {
                Log.e(TAG, "Camera permission missing for opening camera!")
                stopCameraResources()
            }
        } catch (e: CameraAccessException) {
            Log.e(TAG, "Cannot open camera: ${e.message}", e)
            stopCameraResources()
        }
    }

    private val stateCallback = object : CameraDevice.StateCallback() {
        override fun onOpened(camera: CameraDevice) {
            Log.d(TAG, "Camera opened: ${camera.id}")
            cameraDevice = camera
            createImageSession()
        }

        override fun onDisconnected(camera: CameraDevice) {
            Log.w(TAG, "Camera disconnected: ${camera.id}")
            camera.close()
            cameraDevice = null
            stopCameraResources()
        }

        override fun onError(camera: CameraDevice, error: Int) {
            Log.e(TAG, "Camera error: $error for camera ${camera.id}")
            camera.close()
            cameraDevice = null
            stopCameraResources() // Stop camera resources if there's an error
        }
    }

    private fun createImageSession() {
        val camera = cameraDevice ?: run {
            Log.e(TAG, "Camera device is null in createImageSession")
            stopCameraResources()
            return
        }
        val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val characteristics = manager.getCameraCharacteristics(camera.id)
        val largest = characteristics
            .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.JPEG)
            ?.maxByOrNull { it.width * it.height } ?: run {
            Log.e(TAG, "No supported JPEG output sizes.")
            stopCameraResources()
            return
        }

        // Separate warmup frames so an in-flight preview can never replace the lit still.
        val previewSize = characteristics
            .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.YUV_420_888)
            ?.minByOrNull { kotlin.math.abs(it.width * it.height - 640 * 480) }
            ?: return stopCameraResources()
        val preview = ImageReader.newInstance(
            previewSize.width, previewSize.height, ImageFormat.YUV_420_888, 2
        )
        previewReader = preview
        preview.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, backgroundHandler)

        val still = ImageReader.newInstance(largest.width, largest.height, ImageFormat.JPEG, 1)
        imageReader = still
        val event = trigger
        var network: String? = null
        still.setOnImageAvailableListener({ reader ->
            flash?.finish()
            val bytes = reader.acquireNextImage()?.use { img ->
                val buffer = img.planes[0].buffer
                ByteArray(buffer.remaining()).also { buffer.get(it) }
            }
            if (bytes != null) savePhoto(bytes, event, network) else stopCameraResources()
        }, backgroundHandler)

        val outputs = listOf(preview.surface, still.surface)
        try {
            camera.createCaptureSession(
                outputs,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        Log.d(TAG, "CameraCaptureSession configured.")

                        try {
                            // 1. Preview / Warmup Request to let AE converge
                            val previewRequest = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(preview.surface)
                                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                            }.build()

                            // Start repeating to run AE
                            session.setRepeatingRequest(previewRequest, null, backgroundHandler)


                            // 2. Schedule the actual capture after delay
                            backgroundHandler?.postDelayed({
                                try {
                                    // Stop repeating (stop "preview")
                                    session.stopRepeating()

                                    // 3. Create Final Capture Request
                                    val captureRequest = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                                        addTarget(still.surface)
                                        // Set orientation
                                        set(CaptureRequest.JPEG_ORIENTATION, getJpegOrientation(characteristics))
                                        // Set AE Mode ON
                                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                    }.build()

                                    // Capture
                                    capturedAt = System.currentTimeMillis()
                                    session.capture(captureRequest, captureCallback, backgroundHandler)
                                    network = if (prefs.getBoolean(AppConstants.KEY_NETWORK, false)) currentNetwork() else null

                                } catch (e: CameraAccessException) {
                                    Log.e(TAG, "Capture error: ${e.message}")
                                    stopCameraResources()
                                } catch (e: IllegalStateException) {
                                    Log.e(TAG, "Session closed before capture: ${e.message}")
                                    stopCameraResources()
                                }
                            }, selfieWarmupMs(flash?.lux, prefs.getBoolean(AppConstants.KEY_FLASH, false)))

                        } catch (e: CameraAccessException) {
                            Log.e(TAG, "Session access error: ${e.message}")
                            stopCameraResources()
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        Log.e(TAG, "CameraCaptureSession failed!")
                        stopCameraResources()
                    }
                },
                backgroundHandler
            )
        } catch (e: CameraAccessException) {
            Log.e(TAG, "Camera session error: ${e.message}", e)
            stopCameraResources()
        }
    }

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession,
                                        request: CaptureRequest,
                                        result: TotalCaptureResult) {
            flash?.finish()
            Log.d(TAG, "Capture completed.")
            session.close() // Close the session after capture
            // Resources are closed in savePhoto's finally block
        }

        override fun onCaptureFailed(session: CameraCaptureSession,
                                     request: CaptureRequest,
                                     failure: CaptureFailure) {
            Log.e(TAG, "Capture failed: ${failure.reason}")
            session.close()
            stopCameraResources()
        }
    }

    // Helper to get JPEG orientation based on device orientation and camera sensor orientation
    private fun getJpegOrientation(characteristics: CameraCharacteristics): Int {
        val sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        val deviceRotation = (applicationContext.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay.rotation
        val surfaceRotation = when(deviceRotation) {
            android.view.Surface.ROTATION_0 -> 0
            android.view.Surface.ROTATION_90 -> 90
            android.view.Surface.ROTATION_180 -> 180
            android.view.Surface.ROTATION_270 -> 270
            else -> 0
        }
        val frontCamera = characteristics.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        return if (frontCamera) {
            (sensorOrientation + surfaceRotation) % 360
        } else {
            (sensorOrientation - surfaceRotation + 360) % 360
        }
    }

    /* -------------------------------------------------- */
    /* Save JPEG to MediaStore                            */
    /* -------------------------------------------------- */
    private fun savePhoto(bytes: ByteArray, event: UnlockEvent, network: String?) {
        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(capturedAt))
        val fileName = "IMG_$timeStamp.jpg"

        val contentValues = ContentValues().apply {
            put(MediaStore.Images.Media.DATE_TAKEN, capturedAt)
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + File.separator + "IntruderSelfie")
                put(MediaStore.MediaColumns.IS_PENDING, 1) // Mark as pending while writing
            }
        }

        val resolver = contentResolver
        var uri: android.net.Uri? = null
        var outputStream: OutputStream? = null

        try {
            uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
            if (uri == null) {
                throw RuntimeException("Failed to create new MediaStore record.")
            }

            outputStream = resolver.openOutputStream(uri)
            if (outputStream == null) {
                throw RuntimeException("Failed to open output stream for $uri")
            }

            outputStream.write(bytes)
            outputStream.close()
            outputStream = null
            val faces = FaceEngine.analyze(applicationContext, bytes)
            flash?.let { recordCapture(uri, fileName, event, capturedAt, it, location, faces, network) }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                contentValues.clear()
                contentValues.put(MediaStore.MediaColumns.IS_PENDING, 0) // Mark as not pending
                resolver.update(uri, contentValues, null, null)
            }
            ActivityMonitor.captured(this, event, uri, faces.alert)
            if (faces.alertTitle != null && prefs.getBoolean(AppConstants.KEY_ALERT, true)) {
                runCatching { notifyOtherFace(faces.alertTitle, event) }
                    .onFailure { Log.w(TAG, "Face alert unavailable", it) }
            }

        } catch (e: Exception) {
            Log.e(TAG, "Error saving photo: ${e.message}", e)
            if (uri != null) {
                // If error, delete the pending record
                ActivityMonitor.delete(this, uri)
                resolver.delete(uri, null, null)
            }
        } finally {
            outputStream?.close()
            // Important: Close camera and quit thread only after saving is fully done
            stopCameraResources() // Only close camera resources
        }
    }

    private fun stopCameraResources() {
        if (::trigger.isInitialized) ActivityMonitor.abandonPendingCapture(trigger)
        flash?.finish()
        flash = null
        location?.stop()
        location = null
        cameraDevice?.close()
        previewReader?.close()
        previewReader = null
        cameraDevice = null
        imageReader?.close()
        imageReader = null
        backgroundThread?.quitSafely()
        backgroundHandler = null
        backgroundThread = null
        Log.d(TAG, "Camera resources closed.")
        // The service does NOT stop itself here after a single capture.
        // It remains running in the foreground, waiting for the next unlock event.
    }


    override fun onDestroy() {
        wakeLight?.finish()
        ActivityMonitor.finish(this, System.currentTimeMillis(), "Monitoring stopped")
        UnlockHistory.onFailedAttempt = null
        super.onDestroy()
        Log.d(TAG, "Service destroyed.")
        // Unregister the receiver when the service is destroyed
        try {
            unregisterReceiver(unlockReceiver)
            Log.d(TAG, "UnlockBroadcastReceiver unregistered.")
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "Receiver not registered, or already unregistered: ${e.message}")
        }
        stopCameraResources() // Close camera resources on service destruction
    }
}