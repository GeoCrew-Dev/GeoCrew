package org.geocrew.android

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.maps.Credit
import org.geocrew.core.project.maps.MapSource
import org.geocrew.core.project.maps.MapTiler
import org.geocrew.storage.BasemapActions

/** A map the open project shows under its layers, as project.current lists it: which it is ([source]) and how it shows. */
data class BasemapInfo(val id: String, val source: String, val name: String, val visible: Boolean, val opacity: Float)

/** Those in project.current's output, the one at the bottom first. */
fun listedBasemaps(about: JsonObject): List<BasemapInfo> = (about["basemaps"] as? JsonArray).orEmpty().mapNotNull { b ->
    val o = b as? JsonObject ?: return@mapNotNull null
    fun text(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
    BasemapInfo(text("id") ?: return@mapNotNull null, text("source").orEmpty(), text("name").orEmpty(), text("visible") != "false", text("opacity")?.toFloatOrNull() ?: 1f)
}

/** Tianditu's maps and their labels as sources. */
internal const val TIANDITU = "tianditu:"

/** The name of one of Tianditu's maps in the user's language; null for a map of the user's own. */
internal fun tiandituName(source: String): Int? = when (source) {
    "tianditu:img" -> R.string.basemap_img
    "tianditu:vec" -> R.string.basemap_vec
    "tianditu:ter" -> R.string.basemap_ter
    "tianditu:cia", "tianditu:cva", "tianditu:cta" -> R.string.basemap_cia
    else -> null
}

/** What picking [kind] (img, vec, ter, or one of the user's own) has the project show, the top one first: Tianditu's maps with their labels over them. */
internal fun pickedSources(kind: String, own: List<MapSource>): List<Pair<String, String>> {
    val t = MapStyles.Tianditu.entries.firstOrNull { it.base == kind } ?: return listOf(kind to own.firstOrNull { it.kind == kind }?.name.orEmpty())
    return listOf(TIANDITU + t.labels to "", TIANDITU + t.base to "")
}

/** basemap.replace's parameters for [sources]. */
internal fun replaceParams(sources: List<Pair<String, String>>): JsonObject = buildJsonObject {
    put("basemaps", JsonArray(sources.map { (source, name) -> buildJsonObject { put("source", source); put("name", name) } }))
}

/**
 * Which maps an earlier version had project [id] show, put into the project
 * itself, once: that version kept it in the app's settings. The project as it
 * is then; null when there was nothing to put, or it could not be.
 */
internal suspend fun AppGraph.adoptBasemap(id: String): JsonObject? {
    val kind = settings.earlierBasemap(id) ?: return null
    val done = if (kind == "img") invoke(org.geocrew.storage.Workspace.CURRENT) else invoke(BasemapActions.REPLACE, replaceParams(pickedSources(kind, ownMaps.list)))
    if (done !is Outcome.Done) return null
    settings.forgetEarlierBasemap(id)
    return done.output as? JsonObject
}

/** The credits of the [basemaps] that show, each once, the top one's first; Tianditu's ([tianditu]) only with a key, as nothing of it shows without. */
internal fun creditsOf(basemaps: List<BasemapInfo>, own: List<MapSource>, tianditu: Credit?): List<Credit> =
    basemaps.reversed().filter { it.visible }.flatMap { b -> if (b.source.startsWith(TIANDITU)) listOfNotNull(tianditu) else own.firstOrNull { it.kind == b.source }?.credit.orEmpty() }.distinct()

/** Whether one of those that show is by MapTiler, whose logo then has to show too, and of whose maps no picture is kept. */
internal fun byMapTiler(basemaps: List<BasemapInfo>, own: List<MapSource>): Boolean =
    basemaps.any { b -> b.visible && own.firstOrNull { it.kind == b.source }?.provider == MapTiler.ID }
