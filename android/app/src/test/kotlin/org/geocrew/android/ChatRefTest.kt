package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class ChatRefTest {
    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test
    fun aFeatureOnThisPhoneOpensOnTheMapAndOneNotYetDoesNot() {
        assertEquals("野外点" to 12L, featureHere(json("""{"kind": "feature", "layer": "L1", "row": "r1", "layer_name": "野外点", "fid": 12}""")))
        assertNull(featureHere(json("""{"kind": "feature", "layer": "L1", "row": "r1"}""")), "not here yet")
        assertNull(featureHere(json("""{"kind": "feature", "hidden": true, "layer_name": "野外点", "fid": 12}""")), "one the member does not see")
        assertNull(featureHere(json("""{"kind": "place", "lon": 114.3, "lat": 30.6}""")))
    }

    @Test
    fun aMessageThatMentionsMeIsMarkedButNotMyOwn() {
        assertTrue(mentionsMe(json("""{"mentions": ["m2", "m1"]}"""), "m1"))
        assertFalse(mentionsMe(json("""{"mentions": ["m2"]}"""), "m1"))
        assertFalse(mentionsMe(json("""{"mentions": ["m1"], "mine": true}"""), "m1"))
        assertFalse(mentionsMe(json("""{"mentions": ["m1"], "deleted": true}"""), "m1"))
        assertFalse(mentionsMe(json("""{"mentions": ["m1"]}"""), null))
    }
}
