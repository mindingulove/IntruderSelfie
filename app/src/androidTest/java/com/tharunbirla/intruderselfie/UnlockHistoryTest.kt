package com.tharunbirla.intruderselfie

import android.app.admin.DeviceAdminInfo
import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class UnlockHistoryTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun networkMetadataKeepsLegacyNamesAndReadsActiveNetwork() {
        val old = org.json.JSONObject().put("ssid", "Cafe")
        assertEquals("Wi-Fi · Cafe", old.networkDetail())
        assertEquals("Mobile · Carrier", old.put("network", "Mobile · Carrier").networkDetail())
        assertNull(org.json.JSONObject().networkDetail())
        assertEquals("Unavailable", org.json.JSONObject().put("ssid", "Unavailable").networkDetail())
        assertEquals(PackageManager.PERMISSION_GRANTED,
            app.checkSelfPermission(android.Manifest.permission.ACCESS_NETWORK_STATE))
        val network = app.currentNetwork()
        assertTrue(network.isNotBlank() && network != "Unavailable")
    }

    @Test fun preservesRepeatedFailuresAndSuccessAcrossRestart() {
        val dir = Files.createTempDirectory(app.cacheDir.toPath(), "attempts").toFile()
        try {
            val store = EventStore(dir)
            assertTrue(store.read().isEmpty())
            val failure = UnlockEvent(100, false)
            val unlock = UnlockEvent(200, true)
            store.append(failure)
            store.append(failure)
            store.append(unlock)
            assertEquals(listOf(unlock, failure, failure), EventStore(dir).read())
            File(dir, "unlock-history.txt").writeText((500 downTo 1).joinToString("\n") { "$it failed" })
            store.append(UnlockEvent(501, true))
            assertEquals(500, store.read().size)
            assertEquals(2L, store.read().last().time)
        } finally { dir.deleteRecursively() }
    }

    @Test fun wakingAndSleepingIsDistinctFromFailedCredentials() {
        val format = java.text.SimpleDateFormat("ss", java.util.Locale.US)
        val event = UnlockEvent(3000, UnlockStatus.NOT_UNLOCKED)
        val rows = attemptRows(attemptMetadata(event, listOf(event)), format)
        assertEquals("Not unlocked", rows["Status"])
        assertEquals("03", rows["Screen off"])
        assertEquals("0", rows["Logged failures"])
    }

    @Test fun photoMetadataUsesItsOwnAttemptAndStopsAtPreviousUnlock() {
        val unlock = UnlockEvent(5000, true)
        val failure = UnlockEvent(4000, false)
        val history = listOf(UnlockEvent(6000, false), unlock, failure, UnlockEvent(3000, false),
            UnlockEvent(2000, true), UnlockEvent(1000, false))
        val format = java.text.SimpleDateFormat("ss", java.util.Locale.US)
        val success = attemptRows(attemptMetadata(unlock, history), format)
        assertEquals("Unlocked", success["Status"])
        assertEquals("05", success["Attempt time"])
        assertEquals("2", success["Logged failures"])
        assertEquals("04", success["Last failure"])
        val failed = attemptRows(attemptMetadata(failure, history), format)
        assertEquals("Failed attempt", failed["Status"])
        assertEquals("04", failed["Attempt time"])
        assertEquals("2", failed["Logged failures"])
        val legacy = attemptRows(org.json.JSONObject().put("unlock", 2000L), format)
        assertEquals("Unlocked", legacy["Status"])
        assertFalse(legacy.containsKey("Logged failures"))
    }

    @Suppress("DEPRECATION")
    @Test fun receiverOnlyRequestsWatchLogin() {
        val component = ComponentName(app, UnlockAdminReceiver::class.java)
        val receiver = app.packageManager.queryBroadcastReceivers(
            Intent(DeviceAdminReceiver.ACTION_PASSWORD_FAILED).setPackage(app.packageName),
            PackageManager.GET_META_DATA).single { it.activityInfo.name == component.className }
        assertEquals(android.Manifest.permission.BIND_DEVICE_ADMIN, receiver.activityInfo.permission)
        val info = DeviceAdminInfo(app, receiver)
        assertTrue(info.usesPolicy(DeviceAdminInfo.USES_POLICY_WATCH_LOGIN))
        for (policy in 0..9) if (policy != DeviceAdminInfo.USES_POLICY_WATCH_LOGIN)
            assertFalse(info.usesPolicy(policy))
    }
}
