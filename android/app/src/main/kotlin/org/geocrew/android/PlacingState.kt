package org.geocrew.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.JsonObject

/** Adding to the map: the layer it goes into, asked for or made, and a point being placed there. */
class PlacingState {
    /** Whether a point is being placed: the crosshair shows. */
    var placing by mutableStateOf(false)

    /** The layer the point being placed goes into. */
    var target by mutableStateOf<String?>(null)

    /** Whether the crosshair is on its way to where the phone is, and how good the fix was that it went to. */
    var locating by mutableStateOf(false)
    var accuracy by mutableStateOf<Float?>(null)

    /** A point placed, waiting for its form. */
    var draft by mutableStateOf<Draft?>(null)

    /** The layer to add to is being picked, or a new one named; [rememberNew] says whether that is where later ones go too. */
    var picking by mutableStateOf(false)
    var naming by mutableStateOf(false)
    var rememberNew by mutableStateOf(false)
}

/** A point about to be added: its layer, where it goes and its first values. The form's save adds it. */
data class Draft(val layer: String, val longitude: Double, val latitude: Double, val values: JsonObject)
