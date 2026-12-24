package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class ReceiverSettingsTest {
    private fun read(text: String) = ReceiverSettings.read(Json.parseToJsonElement(text).jsonObject)

    @Test
    fun whatIsKeptIsReadBack() {
        val all = ReceiverSettings(true, Receiver.Kind.USB, "1546:01a9", "u-blox", Receiver.Frame.WGS84, 1.8, true, true, "rtk.example.cn", 8003, "RTCM32_GGB", "me", true)
        assertEquals(all, read(all.json().toString()))
        assertEquals(ReceiverSettings(), read(ReceiverSettings().json().toString()))
    }

    @Test
    fun whatMakesNoSenseIsNotTaken() {
        assertEquals(ReceiverSettings(), read("{}"))
        val odd = read("""{"on": true, "kind": "CARRIER_PIGEON", "frame": "MOON", "pole": -3, "port": 99999}""")
        assertEquals(ReceiverSettings(), odd, "turned on with nothing to connect to is off")
        assertNull(odd.frame, "nobody said: it is asked, not guessed")
        assertEquals(0.0, read("""{"pole": "NaN"}""").pole)
    }
}
