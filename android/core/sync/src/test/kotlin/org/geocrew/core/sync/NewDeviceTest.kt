package org.geocrew.core.sync

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class NewDeviceTest {
    private fun of(m: String) = Json.parseToJsonElement(m).jsonObject

    @Test
    fun devicesAreReadFromBothMessages() {
        val device = """{"id": "d2", "device": "Pixel 9", "created_at": "2026-12-24T05:20:00.5Z"}"""
        assertEquals(NewDevice("d2", "Pixel 9", Instant.parse("2026-12-24T05:20:00.5Z"), "web_login"), NewDevice.of(of("""{"type": "device_added", "via": "web_login", "device": $device}""")))
        assertEquals(NewDevice("d2", "Pixel 9", Instant.parse("2026-12-24T05:20:00.5Z")), NewDevice.of(of("""{"type": "hello", "last_device": $device}""")))
        for (none in listOf("""{"type": "hello", "last_device": null}""", """{"type": "hello"}""", """{"type": "device_added"}""", """{"type": "message", "device": $device}""", """{"type": "device_added", "device": {"id": "x"}}""")) {
            assertNull(NewDevice.of(of(none)), none)
        }
        // An older server says nothing of devices, which is not that there are none.
        assertTrue(NewDevice.toldIn(of("""{"type": "hello", "last_device": null}""")))
        assertFalse(NewDevice.toldIn(of("""{"type": "hello"}""")))
    }

    @Test
    fun aCodeSaysWhoMadeItAndUntilWhen() {
        assertEquals(NewCode("m1", Instant.parse("2026-12-24T05:30:00Z")), NewCode.of(of("""{"type": "transfer_code", "by": "m1", "expires_at": "2026-12-24T05:30:00Z"}""")))
        assertNull(NewCode.of(of("""{"type": "changes", "expires_at": "2026-12-24T05:30:00Z"}""")))
        assertNull(NewCode.of(of("""{"type": "transfer_code", "by": "m1"}""")))
    }
}
