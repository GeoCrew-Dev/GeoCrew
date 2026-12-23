package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NetworkTest {
    @Test
    fun aServerBesideThePhoneIsToldFromOneOnTheInternet() {
        for (near in listOf("https://192.168.43.1:8443", "https://10.0.0.2", "https://172.16.0.1/x", "https://172.31.255.255", "https://127.0.0.1:8443", "https://169.254.3.4", "https://localhost:8080")) {
            assertTrue(nearbyServer(near), near)
        }
        // 172.32 and 192.169 are the internet's; a name may begin as an address does.
        for (far in listOf("https://172.32.0.1", "https://192.169.0.1", "https://8.8.8.8", "https://geo.example.org", "https://10.example.org", "https://10.0.0", "https://10.0.0.300", "https://[fe80::1]:8443", "", "not an address")) {
            assertFalse(nearbyServer(far), far)
        }
    }
}
