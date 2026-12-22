package com.tharunbirla.intruderselfie

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect

@Composable
internal fun ActivityTimelineSetting() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(context.activityEnabled() && context.hasUsageAccess()) }
    fun set(value: Boolean) {
        enabled = value
        context.getSharedPreferences(AppConstants.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(ACTIVITY_ENABLED, value).apply()
        if (!value) ActivityMonitor.disable()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        set(context.hasUsageAccess())
    }
    LifecycleResumeEffect(Unit) {
        if (!context.hasUsageAccess() && context.activityEnabled()) set(false)
        onPauseOrDispose { }
    }
    PreferenceRow("Intruder activity timeline", enabled) { checked ->
        if (!checked || context.hasUsageAccess()) set(checked)
        else {
            val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
            runCatching { permission.launch(intent.setData(Uri.parse("package:${context.packageName}"))) }
                .recoverCatching { permission.launch(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
                .onFailure { Toast.makeText(context, "Usage Access settings unavailable", Toast.LENGTH_LONG).show() }
        }
    }
    Text("Allow Usage Access to save app names, screen names when available and approximate durations after a non-owner unlock. Recording ends at lock or screen off. The timeline stays on this device with the selfie.",
        style = MaterialTheme.typography.bodySmall)
}
