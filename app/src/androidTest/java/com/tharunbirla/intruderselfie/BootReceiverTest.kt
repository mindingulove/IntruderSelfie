package com.tharunbirla.intruderselfie

import android.content.Intent
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BootReceiverTest {
    @Test
    fun bootBroadcastResolvesOnlyOnOlderAndroidVersions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val boot = Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(context.packageName)
        val receivers = context.packageManager.queryBroadcastReceivers(boot, 0)
        val receivesBoot = receivers.any { it.activityInfo.name == BootCompletedReceiver::class.java.name }
        assertEquals(Build.VERSION.SDK_INT < 34, receivesBoot)
    }
}
