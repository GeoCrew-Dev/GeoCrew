package org.geocrew.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.JsonObject
import org.geocrew.core.project.tracks.RecordedTrack

/** The feature whose form is open on the map, and what is being done with one from its form. */
class SelectedState {
    /** The feature shown: its layer and fid. */
    var selected by mutableStateOf<Pair<String, Long>?>(null)

    /** Its attachments, once read (feature.attachments). */
    var files by mutableStateOf<List<JsonObject>?>(null)

    /** A team project's feature on its way into the chat: its layer, fid and what it is called. */
    var sendingToChat by mutableStateOf<Triple<String, Long, String>?>(null)

    /** A point the user asked the way to, until they say how they go. */
    var wayTo by mutableStateOf<Guide?>(null)

    /** A track whose file is being looked at: what its line is called, and the attachment. */
    var track by mutableStateOf<Pair<String, JsonObject>?>(null)

    /** The line asked to be led along, until it is said from which end. */
    internal var walkAlong by mutableStateOf<LineToWalk?>(null)

    /** The track played again over the map. */
    var replay by mutableStateOf<RecordedTrack?>(null)

    /** A feature going to another layer (its layer and fid), to a new one made like its own, and a move that would drop values. */
    var moving by mutableStateOf<Pair<String, Long>?>(null)
    var movingNew by mutableStateOf<Pair<String, Long>?>(null)
    var dropping by mutableStateOf<Move?>(null)
}

/** A feature on its way to layer [to], and the fields whose values it would leave behind. */
data class Move(val layer: String, val fid: Long, val to: String, val lost: List<String>)
