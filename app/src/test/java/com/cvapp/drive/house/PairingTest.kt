package com.cvapp.drive.house

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A pairing link is taken only for a house on the home network (Pairing.onHomeNetwork). */
class PairingTest {
    @Test
    fun homeAddressesAreTaken() {
        for (a in listOf("http://192.168.1.89:8123", "http://10.0.0.5", "http://172.20.1.2:8123", "https://192.168.1.10",
                         "http://homeassistant.local:8123", "http://ha:8123", "http://169.254.10.1")) {
            assertTrue(a, Pairing.onHomeNetwork(a))
        }
    }

    @Test
    fun anythingElseIsRefused() {
        for (a in listOf("http://203.0.113.47", "https://example.com", "http://8.8.8.8:8123", "ftp://192.168.1.2",
                         "javascript:alert(1)", "http://172.32.0.1", "http://192.169.0.1", "", "192.168.1.2",
                         "http://user@evil.example/", "http://300.1.1.1")) {
            assertFalse(a, Pairing.onHomeNetwork(a))
        }
    }
}
