package org.geocrew.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.JsonObject

/** The feature whose form is open on the map, and what is being done with one from its form. */
class SelectedState {
    /** The feature shown: its layer and fid. */
    var selected by mutableStateOf<Pair<String, Long>?>(null)

    /** What is typed into the form that shows, kept until it is saved. */
    val half = HalfDone()

    /** Its attachments, once read (feature.attachments). */
    var files by mutableStateOf<List<JsonObject>?>(null)

    /** A team project's feature on its way into the chat: its layer, fid and what it is called. */
    var sendingToChat by mutableStateOf<Triple<String, Long, String>?>(null)

    /** A point the user asked the way to, until they say how they go. */
    var wayTo by mutableStateOf<Guide?>(null)

    /** A feature going to another layer (its layer and fid), to a new one made like its own, and a move that would drop values. */
    var moving by mutableStateOf<Pair<String, Long>?>(null)
    var movingNew by mutableStateOf<Pair<String, Long>?>(null)
    var dropping by mutableStateOf<Move?>(null)
}

/** A feature on its way to layer [to], the fields whose values it would leave behind, and how many records under it stay ([staying], ADR 0026). */
data class Move(val layer: String, val fid: Long, val to: String, val lost: List<String>, val staying: Int = 0)
