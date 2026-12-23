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
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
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

internal fun Context.hasFineLocation() =
    checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

internal fun cleanSsid(raw: String?): String? = raw?.removeSurrounding("\"")
    ?.takeUnless { it.isBlank() || it.equals("<unknown ssid>", true) }

internal fun networkLabel(wifi: Boolean, mobile: Boolean, vpn: Boolean, ethernet: Boolean,
                         ssid: String?, carrier: String?): String {
    val transports = buildList {
        if (wifi) add(cleanSsid(ssid)?.let { "Wi-Fi · $it" } ?: "Wi-Fi")
        if (mobile) add(carrier?.trim()?.takeIf { it.isNotEmpty() }?.let { "Mobile · $it" } ?: "Mobile")
        if (ethernet) add("Ethernet")
    }
    if (transports.isEmpty()) return if (vpn) "VPN" else "Other network"
    return transports.joinToString(" + ") + if (vpn) " (VPN)" else ""
}

@Suppress("DEPRECATION")
internal fun Context.currentNetwork(): String {
    try {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return "Unavailable"
        val active = manager.activeNetwork ?: return "No active network"
        val caps = manager.getNetworkCapabilities(active) ?: return "Unavailable"
        val wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        val mobile = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        val ssid = if (wifi && hasFineLocation()) runCatching {
            applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)?.connectionInfo?.ssid
        }.getOrNull() else null
        val carrier = if (mobile) runCatching {
            val subscription = if (android.os.Build.VERSION.SDK_INT >= 30)
                SubscriptionManager.getActiveDataSubscriptionId()
            else SubscriptionManager.getDefaultDataSubscriptionId()
            if (subscription >= 0)
                getSystemService(TelephonyManager::class.java)?.createForSubscriptionId(subscription)?.networkOperatorName
            else null
        }.getOrNull() else null
        return networkLabel(wifi, mobile, caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET), ssid, carrier)
    } catch (_: RuntimeException) {
        return "Unavailable"
    }
}

internal fun JSONObject.networkDetail(): String? = when {
    has("network") -> getString("network")
    has("ssid") -> when (val legacy = getString("ssid")) {
        "Unavailable", "Precise location permission required" -> "Unavailable"
        else -> "Wi-Fi · $legacy"
    }
    else -> null
}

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

internal fun attemptMetadata(event: UnlockEvent, history: List<UnlockEvent>): JSONObject {
    val data = JSONObject().put("attempt", event.time).put("unlocked", event.unlocked)
        .put("outcome", event.status.name)
    val position = history.indexOf(event)
    if (position >= 0) {
        val start = if (event.unlocked) position + 1 else position
        val failures = history.drop(start).takeWhile { it.status == UnlockStatus.FAILED }
        data.put("failures", org.json.JSONArray(failures.map { it.time }))
    }
    return data
}

internal fun attemptRows(data: JSONObject, time: java.text.DateFormat): Map<String, String> {
    val rows = linkedMapOf<String, String>()
    if (data.has("attempt") && data.has("unlocked")) {
        val unlocked = data.getBoolean("unlocked")
        val status = UnlockStatus.entries.firstOrNull { it.name == data.optString("outcome") }
            ?: if (unlocked) UnlockStatus.UNLOCKED else UnlockStatus.FAILED
        rows["Status"] = status.label
        if (data.has("wake")) rows["Screen on"] = time.format(Date(data.getLong("wake")))
        rows[if (status == UnlockStatus.NOT_UNLOCKED) "Screen off" else "Attempt time"] =
            time.format(Date(data.getLong("attempt")))
        data.optJSONArray("failures")?.let { failures ->
            rows["Logged failures"] = failures.length().toString()
            if (failures.length() > 0 && unlocked) {
                rows["Last failure"] = time.format(Date(failures.getLong(0)))
            }
        }
    } else if (data.has("unlock")) {
        rows["Status"] = "Unlocked"
        rows["Attempt time"] = time.format(Date(data.getLong("unlock")))
    }
    return rows
}

internal fun Context.recordCapture(
    uri: Uri, name: String, event: UnlockEvent, captured: Long,
    flash: UnlockFlash, location: UnlockLocation?, faces: FaceResult, network: String?,
    wake: Long, failures: List<Long>, retry: String?
) {
    runCatching {
        val data = attemptMetadata(event, emptyList()).put("name", name)
            .put("wake", wake).put("failures", org.json.JSONArray(failures.asReversed()))
            .put("faces", faces.summary).put("capture", captured).put("flash", flash.status).put("lux", flash.lux)
        if (retry != null) data.put("retry", retry)
        if (network != null) data.put("network", network)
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
                rows.putAll(attemptRows(data, time))
                if (data.has("retry")) rows["Selfie retry"] = data.getString("retry")
                if (data.has("faces")) rows["Face matches"] = data.getString("faces")
                data.networkDetail()?.let { rows["Network"] = it }
                rows["Location"] = data.optString("location", "Off")
                if (data.has("fix")) {
                    rows["Location fix"] = data.optString("provider").uppercase() + " · " +
                        time.format(Date(data.getLong("fix")))
                    if (data.has("accuracy")) rows["Accuracy"] = "± ${data.getInt("accuracy")} m"
                }
                rows["Ambient light"] = if (data.has("lux")) "${data.getDouble("lux")} lux" else "Unavailable"
                rows["Screen flash"] = data.getString("flash")
                rows["Camera"] = "Front"
                val timeline = data.optJSONObject("timeline")
                if (timeline != null) rows.putAll(timelineRows(timeline))
                else if (ActivityMonitor.pending(uri)) rows["App activity"] = "Available after screen off"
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

internal fun timelineRows(data: JSONObject): Map<String, String> {
    val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    val rows = linkedMapOf("App activity" to ("Unlocked · " + time.format(Date(data.getLong("start")))))
    val visits = data.getJSONArray("visits")
    for (index in 0 until visits.length()) {
        val visit = visits.getJSONObject(index)
        val start = visit.getLong("start")
        val duration = (visit.getLong("end") - start) / 1000
        val elapsed = when {
            duration == 0L -> "<1 s"
            duration < 60L -> "$duration s"
            else -> "${duration / 60} min ${duration % 60} s"
        }
        val screen = visit.optString("screen").takeUnless { it.isBlank() || it == "MainActivity" }
        val title = visit.getString("app") + " · " + elapsed
        rows["${index + 1}  " + time.format(Date(start))] = if (screen == null) title else "$title\n$screen"
    }
    if (visits.length() == 0) rows["Apps"] = "No foreground transitions reported"
    rows[data.getString("stop")] = time.format(Date(data.getLong("end")))
    return rows
}
