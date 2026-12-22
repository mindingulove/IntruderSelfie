package com.tharunbirla.intruderselfie

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureDetailsTest {
    @Test fun networkUsesOnlyActiveTransports() {
        fun label(wifi: Boolean, mobile: Boolean, vpn: Boolean = false) =
            networkLabel(wifi, mobile, vpn, false, "\"Cafe\"", "Carrier")
        assertTrue(label(true, false) == "Wi-Fi · Cafe")
        assertTrue(label(false, true) == "Mobile · Carrier")
        assertTrue(label(true, true, true) == "Wi-Fi · Cafe + Mobile · Carrier (VPN)")
        assertTrue(label(false, false, true) == "VPN")
        assertTrue(networkLabel(false, true, false, false, null, "") == "Mobile")
        assertTrue(networkLabel(true, false, false, false, "<unknown ssid>", null) == "Wi-Fi")
    }

    @Test fun wifiLabels() {
        assertTrue(cleanSsid("\"Cafe WiFi\"") == "Cafe WiFi")
        assertTrue(cleanSsid("<unknown ssid>") == null)
        assertTrue(cleanSsid(null) == null)
    }

    @Test fun acceptOnlyRecentFixes() {
        assertFalse(recentFix(-1))
        assertTrue(recentFix(0))
        assertTrue(recentFix(120_000))
        assertFalse(recentFix(120_001))
    }
}
