package org.geocrew.core.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** How hard a model is to think, by [name], and what each request then carries ([extra]): services have their own words for it (ADR 0011). */
data class Effort(val name: String, val extra: JsonObject) {
    companion object {
        /** What services that follow OpenAI take; the names are shown in the user's language. */
        val USUAL = listOf("low", "medium", "high").map { Effort(it, JsonObject(mapOf("reasoning_effort" to JsonPrimitive(it)))) }

        // What the app itself fills in: an extra by one of these names would break the request, or send it elsewhere.
        private val OWN = setOf("model", "messages", "tools", "tool_choice", "stream", "stream_options")

        /** What the user wrote as a level's extras: a JSON object that leaves alone what the app fills in. Null when it is not. */
        fun extra(text: String): JsonObject? = runCatching { Json.parseToJsonElement(text.trim()) as? JsonObject }.getOrNull()?.takeIf { o -> o.isNotEmpty() && o.keys.none { it in OWN } }
    }
}

/** A model the user set up: where it is and by what key, how much it takes and may answer, and how hard it is to think ([effort], a name among [efforts]; null leaves it to the service). */
data class ModelSet(
    val baseUrl: String,
    val key: String,
    val model: String,
    val contextTokens: Int = CONTEXT,
    val maxTokens: Int = REPLY,
    val stream: Boolean = true,
    val efforts: List<Effort> = Effort.USUAL,
    val effort: String? = null,
) {
    val config: ModelConfig
        get() = ModelConfig(baseUrl, key, model, maxTokens, efforts.firstOrNull { it.name == effort }?.extra ?: JsonObject(emptyMap()), contextTokens, stream)

    companion object {
        /** What a model is taken to hold and may answer until the user says otherwise: what nearly every one today can. */
        const val CONTEXT = 32_000
        const val REPLY = 4_000

        /** What may be set: under the least, not even a short question fits. */
        val CONTEXTS = 6_000..4_000_000
        val REPLIES = 500..200_000

        fun write(models: List<ModelSet>): String = buildJsonObject {
            putJsonArray("models") {
                for (m in models) addJsonObject {
                    put("base_url", m.baseUrl)
                    put("key", m.key)
                    put("model", m.model)
                    put("context", m.contextTokens)
                    put("reply", m.maxTokens)
                    put("stream", m.stream)
                    putJsonArray("efforts") { for (e in m.efforts) addJsonObject { put("name", e.name); put("extra", e.extra) } }
                    m.effort?.let { put("effort", it) }
                }
            }
        }.toString()

        /** What [write] wrote, those of it that can be read. */
        fun read(text: String): List<ModelSet> {
            val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            fun JsonObject.words(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
            fun JsonObject.number(key: String, among: IntRange, usual: Int) = (this[key] as? JsonPrimitive)?.intOrNull?.takeIf { it in among } ?: usual
            return (root?.get("models") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { m ->
                ModelSet(
                    m.words("base_url") ?: return@mapNotNull null, m.words("key") ?: return@mapNotNull null, m.words("model") ?: return@mapNotNull null,
                    m.number("context", CONTEXTS, CONTEXT), m.number("reply", REPLIES, REPLY), (m["stream"] as? JsonPrimitive)?.booleanOrNull != false,
                    (m["efforts"] as? JsonArray)?.mapNotNull { e -> (e as? JsonObject)?.let { Effort(it.words("name") ?: return@let null, it["extra"] as? JsonObject ?: return@let null) } } ?: Effort.USUAL,
                    m.words("effort"),
                )
            }
        }
    }
}
