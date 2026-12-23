package com.tharunbirla.intruderselfie

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.UserHandle
import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.Executors

class UnlockAdminReceiver : DeviceAdminReceiver() {
    override fun onPasswordFailed(context: Context, intent: Intent, user: UserHandle) {
        if (user != Process.myUserHandle()) return
        val prefs = context.getSharedPreferences(AppConstants.PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(AppConstants.KEY_APP_ENABLED, true)) return
        val pending = goAsync()
        val attempt = UnlockEvent(System.currentTimeMillis(), false)
        UnlockHistory.record(context, attempt) { pending?.finish() }
        UnlockHistory.onFailedAttempt?.invoke(attempt)
    }
}


// A bounded log separate from photos, so unavailable cameras and filtered images never hide events.
internal class EventStore(directory: File) {
    private val file = AtomicFile(File(directory, "unlock-history.txt"))

    fun read(): List<UnlockEvent> {
        if (!file.baseFile.exists()) return emptyList()
        return file.openRead().bufferedReader().useLines { lines ->
            lines.mapNotNull { line ->
                val time = line.substringBefore(' ').toLongOrNull() ?: return@mapNotNull null
                when (line.substringAfter(' ')) {
                    "ok" -> UnlockEvent(time, true)
                    "locked" -> UnlockEvent(time, UnlockStatus.NOT_UNLOCKED)
                    "failed" -> UnlockEvent(time, false)
                    else -> null
                }
            }.take(500).toList()
        }
    }

    fun append(event: UnlockEvent) {
        val events = listOf(event) + read().take(499)
        val stream = file.startWrite()
        try {
            val writer = stream.bufferedWriter()
            for (entry in events) {
                writer.write(entry.time.toString())
                writer.write(when (entry.status) {
                    UnlockStatus.UNLOCKED -> " ok\n"
                    UnlockStatus.FAILED -> " failed\n"
                    UnlockStatus.NOT_UNLOCKED -> " locked\n"
                })
            }
            writer.flush()
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }
}

internal object UnlockHistory {
    // Both Android callbacks run on the main thread. Only an already running camera
    // service can handle this event, with no delayed capture on the next unlock.
    var onFailedAttempt: ((UnlockEvent) -> Unit)? = null
    private val executor = Executors.newSingleThreadExecutor()
    val revision = MutableStateFlow(0L)

    @Synchronized fun read(context: Context) = EventStore(context.noBackupFilesDir).read()

    fun record(context: Context, event: UnlockEvent, finish: () -> Unit = {}) {
        val app = context.applicationContext
        executor.execute {
            try {
                synchronized(this) { EventStore(app.noBackupFilesDir).append(event) }
                revision.update { it + 1 }
            } catch (e: Exception) {
                Log.e("UnlockHistory", "Unable to record event", e)
            } finally {
                finish()
            }
        }
    }
}
