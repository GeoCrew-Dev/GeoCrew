package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.ai.Around
import org.geocrew.core.ai.Heard
import org.geocrew.core.ai.Step
import org.geocrew.core.ai.Takes
import org.geocrew.core.ai.Trust
import org.geocrew.core.edit.FeatureLook
import org.geocrew.storage.Workspace

/**
 * What the assistant does without asking first (ADR 0011): [steps] the user's setting lets it do ([Trust]), which the
 * app's own reader made of the same words ([Heard]), and what puts things [back] as they were.
 */
internal class Alone private constructor(val steps: List<Step>, val back: List<Step>) {
    companion object {
        /** The model's [steps] for what was [said], if they may be done without asking; null when the user is asked. [chosen] is the feature they are looking at. */
        suspend fun of(graph: AppGraph, said: String, steps: List<Step>, chosen: Pair<String, Long>?): Alone? {
            val trust = graph.settings.trust
            if (trust == Trust.ASK || steps.isEmpty() || !steps.all { trust.lets(it.action) }) return null
            // The user's own words to be asked count for more than the setting.
            if (ASK_FIRST.containsMatchIn(graph.rules.told())) return null
            val about = (graph.invoke(Workspace.CURRENT) as? Outcome.Done)?.output as? JsonObject ?: return null
            val heard = Heard(around(graph, about, chosen.takeIf { trust >= Trust.SMALL })).read(said) ?: return null
            if (!Heard.same(heard, steps)) return null
            // As the app read them: a number is one, whatever the model wrote it as. And which feature it was, by what the user
            // knows it by: another may be picked on the map before the answer comes.
            val own = heard.map { h ->
                val step = steps.first { it.action == h.action }
                val which = if (h.action == Heard.VALUES) called(graph, h.params) else null
                step.copy(params = h.params, name = which ?: step.name)
            }
            val back = own.map { back(graph, about, it) ?: return null }
            return Alone(own, back.asReversed())
        }

        private suspend fun around(graph: AppGraph, about: JsonObject, chosen: Pair<String, Long>?): Around {
            fun names(key: String) = (about[key] as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull }
            val feature = chosen?.let { (layer, fid) ->
                val info = (graph.invoke(Workspace.LAYER_INFO, buildJsonObject { put("layer", layer) }) as? Outcome.Done)?.output as? JsonObject
                val known = HashMap<String, Set<String>>()
                val fields = (info?.get("fields") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { f ->
                    val name = (f["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                    val takes = when ((f["type"] as? JsonPrimitive)?.contentOrNull) {
                        "integer" -> Takes.WHOLE
                        "real" -> Takes.NUMBER
                        "string" -> Takes.TEXT
                        else -> Takes.OTHER
                    }
                    if (takes == Takes.TEXT) {
                        val options = (f["options"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                        known[name] = options?.toSet() ?: ((graph.invoke(Workspace.FIELD_VALUES, buildJsonObject { put("layer", layer); put("field", name) }) as? Outcome.Done)?.output as? JsonObject)
                            ?.let { v -> (v["values"] as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("value") as? JsonPrimitive)?.contentOrNull }.toSet() }.orEmpty()
                    }
                    name to takes
                }
                Around.Chosen(layer, fid, fields, known)
            }
            return Around(names("layers"), (names("rasters") + names("groups") + BASE).toSet(), feature)
        }

        // What undoes [step], from how things are now; null when that cannot be told.
        private suspend fun back(graph: AppGraph, about: JsonObject, step: Step): Step? {
            val p = step.params
            return when (step.action) {
                Heard.DISPLAY -> {
                    val layer = (about["layers"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.firstOrNull { it["name"] == p["layer"] } ?: return null
                    // In a group that is hidden it would not show, whatever its own switch says: that is not done and told as if it were.
                    val group = (about["groups"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.firstOrNull { it["id"] == layer["group"] }
                    if (group != null && (group["visible"] as? JsonPrimitive)?.booleanOrNull == false) return null
                    val was = (layer["ownVisible"] as? JsonPrimitive)?.booleanOrNull ?: return null
                    step.copy(params = buildJsonObject { put("layer", p.getValue("layer")); put("visible", was) })
                }
                Heard.SHOW_ALL, Heard.GO_TO -> graph.mapActions.map?.at()?.let { (x, y, zoom) -> Step(Heard.GO_TO, buildJsonObject { put("longitude", x); put("latitude", y); put("zoom", zoom) }, step.name, step.risk) }
                Heard.VALUES -> {
                    val was = values(graph, p) ?: return null
                    step.copy(params = JsonObject(p + ("values" to buildJsonObject { for (k in (p["values"] as JsonObject).keys) put(k, was[k] ?: JsonNull) })))
                }
                else -> null
            }
        }

        // "产状 D012", for the feature of [p]: its layer, and its name where it has one.
        private suspend fun called(graph: AppGraph, p: JsonObject): String {
            val values = values(graph, p).orEmpty()
            val name = nameField(values.keys.toList())?.let { (values[it] as? JsonPrimitive)?.contentOrNull }?.takeIf { it.isNotBlank() }
            return listOfNotNull((p["layer"] as? JsonPrimitive)?.contentOrNull, name ?: (p["fid"] as? JsonPrimitive)?.contentOrNull?.let { "#$it" }).joinToString(" ")
        }

        // The values the feature of [p] has now.
        private suspend fun values(graph: AppGraph, p: JsonObject): JsonObject? =
            ((graph.invoke(FeatureLook.ID, buildJsonObject { put("layer", p.getValue("layer")); put("fid", p.getValue("fid")) }) as? Outcome.Done)?.output as? JsonObject)?.get("values") as? JsonObject

        /** Whether what [steps] did is as they left it: a value somebody changed again is not put back over that. */
        suspend fun still(graph: AppGraph, steps: List<Step>): Boolean = steps.all { s ->
            if (s.action != Heard.VALUES) return@all true
            val now = values(graph, s.params) ?: return@all false
            (s.params["values"] as JsonObject).all { (k, v) -> same(now[k], v as JsonPrimitive) }
        }

        private fun same(a: Any?, b: JsonPrimitive): Boolean {
            val x = a as? JsonPrimitive ?: return false
            return if (b.isString) x.contentOrNull == b.content else x.doubleOrNull != null && x.doubleOrNull == b.doubleOrNull
        }

        // A rule of the user's such as "改数据之前都要先问我".
        private val ASK_FIRST = Regex("问|确认|同意|\\bask|confirm|permission", RegexOption.IGNORE_CASE)

        // Basemaps, by what people call them: not a layer that happens to be called so too.
        private val BASE = listOf("影像", "卫星图", "底图", "注记", "矢量", "地形", "标注", "imagery", "satellite", "basemap", "labels", "terrain")
    }
}

/** What a step done without asking came to, in words; [back] is what undoes it, for what there was before. */
@Composable
internal fun aloneText(step: Step, back: Step?): String {
    fun words(p: JsonObject?, key: String) = (p?.get(key) as? JsonPrimitive)?.contentOrNull
    return when (step.action) {
        Heard.DISPLAY -> stringResource(if (words(step.params, "visible") == "true") R.string.ai_alone_shown else R.string.ai_alone_hidden, words(step.params, "layer").orEmpty())
        Heard.SHOW_ALL -> stringResource(R.string.ai_alone_all)
        Heard.GO_TO -> stringResource(R.string.ai_alone_moved, words(step.params, "longitude").orEmpty(), words(step.params, "latitude").orEmpty())
        else -> {
            val was = back?.params?.get("values") as? JsonObject
            val empty = stringResource(R.string.ai_answer_no_value)
            (step.params["values"] as? JsonObject).orEmpty().keys.map { k -> stringResource(R.string.ai_alone_value, k, words(was, k)?.takeIf { it.isNotEmpty() } ?: empty, words(step.params["values"] as JsonObject, k).orEmpty()) }.let { listOf(step.name) + it }.joinToString("\n")
        }
    }
}

/** What [trust] lets the assistant do, in a few words. */
@Composable
internal fun trustName(trust: Trust): String = stringResource(when (trust) { Trust.ASK -> R.string.ai_trust_ask; Trust.LOOK -> R.string.ai_trust_look; Trust.SMALL -> R.string.ai_trust_small })

/** How much the assistant may do without asking first; asking about everything is what the app comes with. */
@Composable
internal fun TrustDialog(settings: AppSettings, onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ai_trust)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (t in Trust.entries) Row(
                    Modifier.fillMaxWidth().selectable(selected = settings.trust == t, role = Role.RadioButton, onClick = { settings.changeTrust(t) }).padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = settings.trust == t, onClick = null)
                    Column(Modifier.padding(start = 16.dp)) {
                        Text(trustName(t), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(when (t) { Trust.ASK -> R.string.ai_trust_ask_body; Trust.LOOK -> R.string.ai_trust_look_body; Trust.SMALL -> R.string.ai_trust_small_body }),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(stringResource(R.string.ai_trust_about), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
}
