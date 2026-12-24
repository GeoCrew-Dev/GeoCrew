package org.geocrew.core.project.sample

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** What someone new to GeoCrew tries on the sample project, in the order of the list. */
enum class FirstStep {
    POINT, PHOTO, LINE, TABLE, EXPORT;

    companion object {
        /** The steps that action [action] with [params], done by the user, was: so that the list ticks itself. Looking at a table is no action. */
        fun of(action: String, params: JsonObject): Set<FirstStep> = when (action) {
            "feature.add" -> setOfNotNull(
                when (((params["geometry"] as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull?.removePrefix("Multi")) {
                    "Point" -> POINT
                    "LineString" -> LINE
                    else -> null
                },
                PHOTO.takeIf { hasPhoto(params) },
            )
            "feature.attachments.set" -> setOfNotNull(PHOTO.takeIf { hasPhoto(params) })
            "project.export" -> setOf(EXPORT)
            else -> emptySet()
        }

        /**
         * The name the sample has among the projects [names], once called [name] and of id [id]: another when it was renamed,
         * null when it is gone. Of copies of it, which have its id too, the one still called so.
         */
        fun sampleAmong(names: List<String>, name: String, id: String, idOf: (String) -> String?): String? =
            name.takeIf { it in names && idOf(it) == id } ?: names.firstOrNull { idOf(it) == id }

        // The pictures drawn for the sample are on some of its points already, and stay there when a sound is added.
        private val ITS_OWN = listOf(true, false).flatMap { SampleData(it).rocks }.map(SampleData::picture).toSet()

        private fun hasPhoto(params: JsonObject) = (params["attachments"] as? JsonArray).orEmpty().any {
            fun said(key: String) = ((it as? JsonObject)?.get(key) as? JsonPrimitive)?.contentOrNull
            said("type")?.startsWith("image/") == true && said("name") !in ITS_OWN
        }
    }
}
