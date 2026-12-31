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
 * 3. Starts the front camera at lock-screen wake and resolves the outcome separately.
 * 4. Saves it to Pictures/IntruderSelfie (using MediaStore for modern Android).
 */
class IntruderDetectionService : Service() {

    companion object {
        private const val TAG = "IntruderService"
        private const val NOTIF_ID = 101
        private const val CHANNEL_ID = "INTRUDER_CHANNEL"
    }

    private var cameraDevice: CameraDevice? = null
    @Volatile private var backgroundHandler: Handler? = null
    @Volatile private var backgroundThread: HandlerThread? = null
    private var imageReader: ImageReader? = null

    private var previewReader: ImageReader? = null
    private var flash: UnlockFlash? = null
    private data class Frame(val bytes: ByteArray, val capturedAt: Long, val light: UnlockFlash,
                             val location: UnlockLocation?, val network: String?,
                             val retry: String? = null)
    @Volatile private var screenEpoch = 0L
    private var captureEpoch = 0L
    private var selection = SelfieSelection<Frame>()
    private var wake: LockScreenCapture<Frame>? = null
    @Volatile private var closingCamera = false
    @Volatile private var cameraWake: LockScreenCapture<Frame>? = null
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var destroyed = false

    private val prefs by lazy { getSharedPreferences(AppConstants.PREFS_NAME, MODE_PRIVATE) }
    private var locationEnabled = false
    private var location: UnlockLocation? = null
    private val main = Handler(Looper.getMainLooper())

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val now = System.currentTimeMillis()
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                screenEpoch++
                flash?.finish()
                wake?.let { resolve(it, now, false) }
                ActivityMonitor.finish(context, now, "Screen off")
                return
            }
            if (!prefs.getBoolean(AppConstants.KEY_APP_ENABLED, true)) return
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> {
                    if (wake == null && getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
                        val cycle = LockScreenCapture<Frame>(now)
                        wake = cycle
                        captureAttempt(cycle)
                    }
                }
                Intent.ACTION_USER_PRESENT -> resolve(wake ?: LockScreenCapture(now), now, true)
            }
        }
    }

    private fun failedAttempt(event: UnlockEvent) {
        val cycle = wake ?: LockScreenCapture<Frame>(event.time).also { wake = it }
        cycle.failed(event.time)
        if (cycle.needsFrame()) captureAttempt(cycle)
    }

    private fun resolve(cycle: LockScreenCapture<Frame>, time: Long, unlocked: Boolean) {
        wake = null
        cycle.resolve(time, unlocked)
        val event = requireNotNull(cycle.outcome)
        if (unlocked) ActivityMonitor.unlock(this, event)
        // DeviceAdminReceiver already recorded each actual credential failure.
        if (event.status != UnlockStatus.FAILED) UnlockHistory.record(this, event)
        if (cycle.needsFrame()) captureAttempt(cycle)
        deliver(cycle)
    }

    private fun deliver(cycle: LockScreenCapture<Frame>) {
        val (event, frame) = cycle.take() ?: return
        writer.execute { savePhoto(frame, event, cycle.wakeTime, cycle.failures.toList()) }
    }

    private fun captureAttempt(cycle: LockScreenCapture<Frame>) {
        if (destroyed || !cycle.needsFrame()) return
        if (cameraWake != null) {
            cycle.outcome?.let { ActivityMonitor.discard(it) }
            return
        }
        cameraWake = cycle
        closingCamera = false
        selection = SelfieSelection()
        captureEpoch = screenEpoch
        cycle.inFlight = true
        cycle.triedAfterUnlock = cycle.outcome?.unlocked == true
        try {
            flash = UnlockFlash(this).apply { start(prefs.getBoolean(AppConstants.KEY_FLASH, false)) }
            openFrontCamera()
            val active = backgroundHandler
            active?.postDelayed({
                if (active === backgroundHandler) stopCameraResources()
            }, 3500)
            if (locationEnabled && backgroundThread != null) {
                val sample = UnlockLocation(this)
                location = sample
                sample.start(this)
                main.postDelayed({ sample.stop() }, 5000)
            }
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
        UnlockHistory.onFailedAttempt = ::failedAttempt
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
        val detail = event.status.label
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
            .setContentText(if (locationEnabled) "Lock-screen selfies with location" else "Capturing selfies when the lock screen wakes")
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
            if (Looper.myLooper() !== backgroundHandler?.looper) return camera.close()
            cameraDevice = camera
            try {
                createImageSession()
            } catch (e: Exception) {
                Log.w(TAG, "Camera setup unavailable", e)
                stopCameraResources()
            }
        }

        override fun onDisconnected(camera: CameraDevice) {
            Log.w(TAG, "Camera disconnected: ${camera.id}")
            camera.close()
            if (Looper.myLooper() !== backgroundHandler?.looper) return
            cameraDevice = null
            stopCameraResources()
        }

        override fun onError(camera: CameraDevice, error: Int) {
            Log.e(TAG, "Camera error: $error for camera ${camera.id}")
            camera.close()
            if (Looper.myLooper() !== backgroundHandler?.looper) return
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
        val light = flash ?: return stopCameraResources()
        val handler = backgroundHandler ?: return stopCameraResources()
        val epoch = captureEpoch
        val shots = selection
        val power = getSystemService(PowerManager::class.java)
        var capturedAt = 0L
        var network: String? = null
        var session: CameraCaptureSession? = null
        fun current() = handler === backgroundHandler && cameraWake != null
        fun canShoot() = current() && epoch == screenEpoch && power.isInteractive

        val callback = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest,
                                            result: TotalCaptureResult) {
                light.finish()
            }

            override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest,
                                         failure: CaptureFailure) {
                if (current()) stopCameraResources()
            }
        }

        fun shoot() {
            if (!current()) return
            if (!canShoot()) return stopCameraResources()
            try {
                val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(still.surface)
                    set(CaptureRequest.JPEG_ORIENTATION, getJpegOrientation(characteristics))
                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                }.build()
                capturedAt = System.currentTimeMillis()
                requireNotNull(session).capture(request, callback, handler)
                network = if (prefs.getBoolean(AppConstants.KEY_NETWORK, false)) currentNetwork() else null
            } catch (e: Exception) {
                Log.w(TAG, "Still capture unavailable", e)
                stopCameraResources()
            }
        }

        still.setOnImageAvailableListener({ reader ->
            if (!current()) return@setOnImageAvailableListener
            light.finish()
            val bytes = runCatching {
                reader.acquireNextImage()?.use { img ->
                    val buffer = img.planes[0].buffer
                    ByteArray(buffer.remaining()).also { buffer.get(it) }
                }
            }.getOrNull()
            if (bytes == null) {
                stopCameraResources()
                return@setOnImageAvailableListener
            }
            val frame = Frame(bytes, capturedAt, light, location, network)
            val issue = if (!canShoot() && shots.original == null) null else runCatching {
                FaceEngine.selfieIssue(applicationContext, bytes)
            }.getOrElse { "Quality check unavailable" }
            val choice = shots.choose(frame, issue, canShoot() && issue != "Quality check unavailable")
            if (choice == null) {
                // Reuse the open session without flashing the screen again.
                handler.postDelayed({ shoot() }, 140L)
            } else stopCameraResources(choice)
        }, handler)

        try {
            camera.createCaptureSession(listOf(preview.surface, still.surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(configured: CameraCaptureSession) {
                        if (!current()) return configured.close()
                        session = configured
                        try {
                            val previewRequest = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(preview.surface)
                                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                            }.build()
                            configured.setRepeatingRequest(previewRequest, null, handler)
                            val wait = selfieWarmupMs(light.lux, prefs.getBoolean(AppConstants.KEY_FLASH, false))
                            if (wait == 0L) shoot() else handler.postDelayed({ shoot() }, wait)
                        } catch (e: Exception) {
                            Log.w(TAG, "Preview unavailable", e)
                            stopCameraResources()
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        if (current()) stopCameraResources()
                    }
                }, handler)
        } catch (e: Exception) {
            Log.w(TAG, "Camera session unavailable", e)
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
    private fun savePhoto(frame: Frame, event: UnlockEvent, wakeTime: Long, failures: List<Long>) {
        val (bytes, capturedAt, light, fix, network) = frame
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                contentValues.clear()
                contentValues.put(MediaStore.MediaColumns.IS_PENDING, 0) // Mark as not pending
                resolver.update(uri, contentValues, null, null)
            }
            val faces = PhotoRecognition.capture(applicationContext, uri, bytes)
            recordCapture(uri, fileName, event, capturedAt, light, fix, faces, network, wakeTime, failures, frame.retry)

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
            ActivityMonitor.abandonPendingCapture(event)
        }
    }

    @Synchronized private fun stopCameraResources(frame: Frame? = null) {
        val cycle = cameraWake ?: return
        if (closingCamera) return
        closingCamera = true
        val original = selection.original
        val chosen = if (original == null) frame else {
            val keep = frame ?: original
            val which = if (keep === original) 1 else selection.count
            keep.copy(retry = "Kept shot $which of ${selection.count} · ${selection.reason}")
        }
        selection = SelfieSelection()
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
        main.post {
            if (destroyed || cameraWake !== cycle) return@post
            cameraWake = null
            cycle.inFlight = false
            if (chosen != null) {
                cycle.accept(chosen)
                deliver(cycle)
            } else if (cycle.outcome?.unlocked == true && !cycle.triedAfterUnlock && wake == null &&
                captureEpoch == screenEpoch &&
                getSystemService(PowerManager::class.java).isInteractive) {
                captureAttempt(cycle)
            } else {
                cycle.outcome?.let { ActivityMonitor.abandonPendingCapture(it) }
            }
            wake?.takeIf { it !== cycle && it.needsFrame() }?.let { captureAttempt(it) }
        }
    }


    override fun onDestroy() {
        destroyed = true
        wake = null
        writer.shutdown()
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