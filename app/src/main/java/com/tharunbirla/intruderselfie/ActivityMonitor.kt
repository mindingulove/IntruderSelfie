package com.tharunbirla.intruderselfie

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Process
import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

internal const val ACTIVITY_ENABLED = "activity_timeline"

@Suppress("DEPRECATION")
internal fun Context.hasUsageAccess(): Boolean = runCatching {
    val ops = getSystemService(AppOpsManager::class.java)
    val mode = if (Build.VERSION.SDK_INT >= 29)
        ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
    else ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
    mode == AppOpsManager.MODE_ALLOWED
}.getOrDefault(false)

internal fun Context.activityEnabled() =
    getSharedPreferences(AppConstants.PREFS_NAME, Context.MODE_PRIVATE).getBoolean(ACTIVITY_ENABLED, false)

private class Session(val start: Long) {
    var photo: Uri? = null
    var end: Long? = null
    var reason = ""
}

// Hold only the unlock boundary until recognition confirms a non-owner. The camera can
// finish after screen-off, so the photo and the end boundary may arrive in either order.
internal object ActivityMonitor {
    private val worker = Executors.newSingleThreadExecutor()
    private val sessions = mutableMapOf<Long, Session>()
    val revision = MutableStateFlow(0L)

    @Synchronized fun unlock(context: Context, event: UnlockEvent) {
        finish(context, event.time, "Next unlock")
        if (event.unlocked && context.activityEnabled() && context.hasUsageAccess()) {
            sessions[event.time] = Session(event.time)
        }
    }

    @Synchronized fun discard(event: UnlockEvent) { sessions.remove(event.time) }

    @Synchronized fun abandonPendingCapture(event: UnlockEvent) {
        if (sessions[event.time]?.photo == null) discard(event)
    }

    @Synchronized fun disable() {
        sessions.clear()
        revision.update { it + 1 }
    }

    @Synchronized fun captured(context: Context, event: UnlockEvent, photo: Uri, alert: Boolean) {
        val session = sessions[event.time] ?: return
        if (!shouldLogActivity(context.activityEnabled(), context.hasUsageAccess(), event.unlocked, alert)) {
            discard(event)
            return
        }
        session.photo = photo
        if (session.end != null) save(context.applicationContext, session)
        revision.update { it + 1 }
    }

    @Synchronized fun finish(context: Context, time: Long, reason: String) {
        for (session in sessions.values.toList()) {
            if (session.end != null) continue
            session.end = time
            session.reason = reason
            if (session.photo != null) save(context.applicationContext, session)
        }
    }

    @Synchronized fun pending(uri: Uri) = sessions.values.any { it.photo == uri }

    private fun save(context: Context, session: Session) {
        sessions.remove(session.start)
        val uri = session.photo ?: return
        val end = session.end ?: return
        worker.execute {
            try {
                if (!context.activityEnabled() || !context.hasUsageAccess() || end <= session.start) return@execute
                val timeline = context.readSession(session.start, end, session.reason)
                synchronized(this) {
                    if (!context.activityEnabled()) return@synchronized
                    val file = context.captureFile(uri)
                    if (!file.exists()) return@synchronized
                    val data = JSONObject(file.readText())
                    if (data.optLong("attempt") != session.start || !data.optBoolean("unlocked")) return@synchronized
                    data.put("timeline", timeline)
                    val atomic = AtomicFile(file)
                    val output = atomic.startWrite()
                    try {
                        output.write(data.toString().toByteArray())
                        atomic.finishWrite(output)
                    } catch (e: Exception) {
                        atomic.failWrite(output)
                        throw e
                    }
                }
            } catch (e: Exception) {
                Log.w("ActivityMonitor", "Could not save session", e)
            } finally {
                revision.update { it + 1 }
            }
        }
    }

    @Synchronized fun delete(context: Context, uri: Uri) {
        sessions.entries.removeAll { it.value.photo == uri }
        AtomicFile(context.captureFile(uri)).delete()
    }
}

@Suppress("DEPRECATION")
private fun Context.readSession(start: Long, until: Long, reason: String): JSONObject {
    val events = getSystemService(UsageStatsManager::class.java).queryEvents(start, until)
        ?: error("Usage history unavailable")
    var end = until
    var stop = reason
    val changes = mutableListOf<UsageChange>()
    val event = UsageEvents.Event()
    while (events.hasNextEvent()) {
        events.getNextEvent(event)
        val time = event.timeStamp
        if (time < start || time >= until) continue
        if (Build.VERSION.SDK_INT >= 28 && (event.eventType == UsageEvents.Event.KEYGUARD_SHOWN ||
                event.eventType == UsageEvents.Event.SCREEN_NON_INTERACTIVE)) {
            end = time
            stop = if (event.eventType == UsageEvents.Event.KEYGUARD_SHOWN) "Device locked" else "Screen off"
            break
        }
        val opened = when (event.eventType) {
            UsageEvents.Event.MOVE_TO_FOREGROUND -> true
            UsageEvents.Event.MOVE_TO_BACKGROUND -> false
            else -> continue
        }
        val pkg = event.packageName ?: continue
        changes.add(UsageChange(time, pkg, event.className?.substringAfterLast('.'), opened))
    }
    val entries = JSONArray()
    val names = mutableMapOf<String, String>()
    for (visit in visitsBetween(start, end, changes.asSequence())) {
        val name = names.getOrPut(visit.app) {
            runCatching { packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(visit.app, 0)).toString() }.getOrDefault(visit.app)
        }
        entries.put(JSONObject().put("app", name).put("screen", visit.screen)
            .put("start", visit.start).put("end", visit.end))
    }
    return JSONObject().put("start", start).put("end", end).put("stop", stop).put("visits", entries)
}
