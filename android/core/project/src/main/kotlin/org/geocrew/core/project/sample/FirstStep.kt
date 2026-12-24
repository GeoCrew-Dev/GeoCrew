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

        private fun hasPhoto(params: JsonObject) = (params["attachments"] as? JsonArray).orEmpty().any {
            ((it as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull?.startsWith("image/") == true
        }
    }
}
