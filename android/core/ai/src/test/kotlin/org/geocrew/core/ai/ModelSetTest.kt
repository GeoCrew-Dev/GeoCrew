package org.geocrew.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class ModelSetTest {
    @Test
    fun keptAndReadAgain() {
        val models = listOf(
            ModelSet("https://a.example/v1", "k1", "small", contextTokens = 8_000, maxTokens = 1_000, stream = false, effort = "high"),
            ModelSet("https://b.example/v1", "k2", "想得久", efforts = listOf(Effort("深想", Json.parseToJsonElement("""{"thinking": {"type": "enabled", "budget": 2000}}""").jsonObject))),
        )
        assertEquals(models, ModelSet.read(ModelSet.write(models)))
        assertEquals(emptyList(), ModelSet.read("nothing"))
        // Numbers no model has are not taken over.
        assertEquals(ModelSet.CONTEXT to ModelSet.REPLY, ModelSet.read("""{"models": [{"base_url": "u", "key": "k", "model": "m", "context": 0, "reply": -4}]}""").single().let { it.contextTokens to it.maxTokens })
    }

    @Test
    fun howHardItThinksGoesWithEveryRequest() {
        val m = ModelSet("https://a.example/v1", "k", "m")
        assertEquals("{}", m.config.extra.toString(), "left to the service until the user picks")
        assertEquals("""{"reasoning_effort":"high"}""", m.copy(effort = "high").config.extra.toString())
        assertEquals("{}", m.copy(effort = "gone").config.extra.toString())
        var sent = ""
        ModelClient(m.copy(effort = "low", stream = false).config) { _, _, body -> sent = body; 200 to """{"choices": [{"message": {"content": "x"}}]}""" }.chat(listOf(ChatMessage.User("x")))
        assertEquals("low" to "4000", Json.parseToJsonElement(sent).jsonObject.let { it["reasoning_effort"].toString().trim('"') to it["max_tokens"].toString() })
    }

    @Test
    fun extrasTheUserWrites() {
        assertEquals("""{"enable_thinking":false}""", Effort.extra(""" {"enable_thinking": false} """).toString())
        for (bad in listOf("", "{}", "[1]", "high", """{"a": """, """{"model": "other"}""", """{"messages": []}""", """{"stream": false, "a": 1}""")) assertNull(Effort.extra(bad), bad)
    }
}
