package com.tharunbirla.intruderselfie

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams

// One instance per unlock. Sensor and window operations run on the main thread.
internal class UnlockFlash(private val context: Context) : SensorEventListener {
    private val main = Handler(Looper.getMainLooper())
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val windows = context.getSystemService(WindowManager::class.java)
    @Volatile var lux: Float? = null
        private set
    @Volatile var status = "Off"
        private set
    private var enabled = false
    private var overlay: View? = null
    private var finished = false

    private var sampledAt = 0L
    fun recentLux() = lux?.takeIf { android.os.SystemClock.elapsedRealtime() - sampledAt in 0L..1500L }

    fun start(requested: Boolean, initialLux: Float? = null) {
        enabled = requested && Settings.canDrawOverlays(context)
        status = when {
            enabled -> "No light reading"
            requested -> "Permission missing"
            else -> "Off"
        }
        if (initialLux != null) {
            lux = initialLux
            if (enabled) showIfDark()
            return
        }
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_LIGHT) ?: return
        sensors.registerListener(this, sensor, SensorManager.SENSOR_DELAY_FASTEST, main)
        main.postDelayed({ finish() }, 5000)
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (finished || lux != null) return
        lux = event.values.firstOrNull()?.takeIf { it.isFinite() && it >= 0f } ?: return
        sampledAt = event.timestamp / 1_000_000L
        sensors.unregisterListener(this)
        if (enabled) showIfDark()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun showIfDark() {
        if (!isLowLight(lux)) {
            status = "Not needed"
            return
        }
        status = "Unavailable"
        if (!Settings.canDrawOverlays(context) ||
            !context.getSystemService(PowerManager::class.java).isInteractive ||
            context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        ) return
        val strength = flashStrength(lux)
        val params = LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT,
            LayoutParams.TYPE_APPLICATION_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            // Stay within Android's touch-through opacity limit for overlays.
            val limit = if (android.os.Build.VERSION.SDK_INT >= 31) {
                context.getSystemService(android.hardware.input.InputManager::class.java)
                    .maximumObscuringOpacityForTouch
            } else 1f
            alpha = limit * strength
            screenBrightness = strength
            windowAnimations = 0
        }
        val view = View(context).apply { setBackgroundColor(Color.WHITE) }
        try {
            windows.addView(view, params)
            overlay = view
            status = "Used · ${(strength * 100).toInt()}%"
            main.postDelayed({ finish() }, 900)
        } catch (e: RuntimeException) {
            Log.w("UnlockFlash", "Screen flash unavailable", e)
        }
    }

    fun finish() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { finish() }
            return
        }
        finished = true
        main.removeCallbacksAndMessages(null)
        sensors.unregisterListener(this)
        overlay?.let { windows.removeViewImmediate(it) }
        overlay = null
    }
}

internal fun isLowLight(lux: Float?) = lux != null && lux >= 0f && lux < 10f

// Maximum below 1 lux, taper down to 35% just before the daylight cutoff.
internal fun flashStrength(lux: Float?): Float {
    if (!isLowLight(lux)) return 0f
    return 1f - .65f * ((requireNotNull(lux) - 1f) / 9f).coerceIn(0f, 1f)
}


// Let the exposure settle longer when the screen is illuminating the subject.
internal fun selfieWarmupMs(lux: Float?, flashEnabled: Boolean): Long =
    if (flashEnabled && (lux == null || isLowLight(lux))) 120L else 65L
