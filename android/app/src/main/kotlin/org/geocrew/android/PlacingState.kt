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

    /** Whether the crosshair is on its way to where the phone is, and the position it went to; the map may have been moved since ([Fix.at]). */
    var locating by mutableStateOf(false)
    var fix by mutableStateOf<Fix?>(null)

    /** Whether the mean of many positions is being taken, for the crosshair to go to. */
    var averaging by mutableStateOf(false)

    /** A point placed, waiting for its form. */
    var draft by mutableStateOf<Draft?>(null)

    /** The layer to add to is being picked, or a new one named; [rememberNew] says whether that is where later ones go too. */
    var picking by mutableStateOf(false)
    var naming by mutableStateOf(false)
    var rememberNew by mutableStateOf(false)
}

/** A point about to be added: its layer, where it goes, its first values, and the position it is at, when that is where it goes. The form's save adds it. */
data class Draft(val layer: String, val longitude: Double, val latitude: Double, val values: JsonObject, val fix: Fix? = null)
