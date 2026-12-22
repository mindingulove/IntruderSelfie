package com.tharunbirla.intruderselfie

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.text.format.Formatter
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun Context.hasLocationPermission() =
    checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

internal fun recentFix(ageMs: Long) = ageMs in 0L..120_000L

internal class UnlockLocation(context: Context) : LocationListener {
    private val manager = context.getSystemService(LocationManager::class.java)
    @Volatile var fix: Location? = null
        private set

    @SuppressLint("MissingPermission")
    fun start(context: Context) {
        if (!context.hasLocationPermission()) return
        val providers = mutableListOf(LocationManager.NETWORK_PROVIDER)
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED) providers.add(LocationManager.GPS_PROVIDER)
        for (provider in providers) {
            try {
                if (!manager.isProviderEnabled(provider)) continue
                manager.getLastKnownLocation(provider)?.let(::onLocationChanged)
                manager.requestLocationUpdates(provider, 0L, 0f, this, Looper.getMainLooper())
            } catch (e: RuntimeException) {
                Log.w("UnlockLocation", "Location provider unavailable", e)
            }
        }
    }

    override fun onLocationChanged(location: Location) {
        val previous = fix
        if (previous == null || location.elapsedRealtimeNanos > previous.elapsedRealtimeNanos ||
            (previous.elapsedRealtimeNanos - location.elapsedRealtimeNanos < 5_000_000_000L &&
                location.accuracy < previous.accuracy)) fix = location
    }

    fun stop() = manager.removeUpdates(this)
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    override fun onProviderEnabled(provider: String) = Unit
    override fun onProviderDisabled(provider: String) = Unit
}

internal fun Context.captureFile(uri: Uri) =
    File(noBackupFilesDir, "unlock-${uri.lastPathSegment?.toLong()}.json")

internal fun Context.recordCapture(
    uri: Uri, name: String, unlocked: Long, captured: Long,
    flash: UnlockFlash, location: UnlockLocation?, faces: FaceResult
) {
    runCatching {
        val data = JSONObject().put("name", name).put("unlock", unlocked)
            .put("faces", faces.summary).put("capture", captured).put("flash", flash.status).put("lux", flash.lux)
        if (location != null && hasLocationPermission()) {
            data.put("location", "No recent fix")
            location.fix?.let { fix ->
                val age = (SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos) / 1_000_000
                if (recentFix(age)) {
                    data.put("location", String.format(Locale.US, "%.5f, %.5f", fix.latitude, fix.longitude))
                    data.put("provider", fix.provider).put("fix", fix.time)
                    if (fix.hasAccuracy()) data.put("accuracy", fix.accuracy.toInt())
                }
            }
        }
        captureFile(uri).writeText(data.toString())
    }.onFailure { Log.w("CaptureDetails", "Could not save capture log", it) }
}

internal fun Context.photoDetails(photo: CapturedPhoto): Map<String, String> {
    val time = SimpleDateFormat("MMM d, yyyy · HH:mm:ss Z", Locale.getDefault())
    val rows = linkedMapOf("Captured" to time.format(Date(photo.timestamp)))
    val uri = photo.uri
    runCatching {
        val columns = arrayOf(MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.WIDTH, MediaStore.Images.Media.HEIGHT)
        contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use
            val name = cursor.getString(0)
            val data = runCatching { JSONObject(captureFile(uri).readText()) }.getOrNull()
            if (data != null && data.optString("name") == name) {
                rows["Captured"] = time.format(Date(data.getLong("capture")))
                rows["Unlocked"] = time.format(Date(data.getLong("unlock")))
                if (data.has("faces")) rows["Face matches"] = data.getString("faces")
                rows["Location"] = data.optString("location", "Off")
                if (data.has("fix")) {
                    rows["Location fix"] = data.optString("provider").uppercase() + " · " +
                        time.format(Date(data.getLong("fix")))
                    if (data.has("accuracy")) rows["Accuracy"] = "± ${data.getInt("accuracy")} m"
                }
                rows["Ambient light"] = if (data.has("lux")) "${data.getDouble("lux")} lux" else "Unavailable"
                rows["Screen flash"] = data.getString("flash")
                rows["Camera"] = "Front"
            }
            rows["File"] = name
            rows["Size"] = Formatter.formatFileSize(this, cursor.getLong(1))
            if (cursor.getInt(2) > 0) rows["Resolution"] = "${cursor.getInt(2)} × ${cursor.getInt(3)}"
        }
        contentResolver.openInputStream(uri)?.use {
            val exif = ExifInterface(it)
            exif.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS)?.let { iso -> rows["ISO"] = iso }
            val exposure = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)
            if (exposure > 0) rows["Exposure"] = "%.2f ms".format(exposure * 1000)
            val aperture = exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0)
            if (aperture > 0) rows["Aperture"] = "f/$aperture"
        }
    }.onFailure { Log.w("CaptureDetails", "Some photo details unavailable", it) }
    return rows
}
