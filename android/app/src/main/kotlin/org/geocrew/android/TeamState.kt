package org.geocrew.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.JsonObject

/** What the map of a team's project knows of the team: how the project stands with it, the sync under way, and where the teammates are. */
class TeamState {
    /** Whether the project is a team's. */
    var linked by mutableStateOf(false)

    /** A team's online project (ADR 0018). */
    var online by mutableStateOf(false)

    /** Whether its data may leave the app: kept on the phone, or what may stay after the team (protocol v1 4.9). */
    var exportable by mutableStateOf(true)

    /** Whether an online project's rows are still to come in from the server, once it opened or was saved. */
    var comingIn by mutableStateOf(false)

    /** A sync right after a save: with no signal the change waits, as expected, and is said so, not as a failure. */
    var afterSave by mutableStateOf(false)

    /** Edits were just saved in a project kept on the phone: they go to the team, and nothing is said unless it needs saying. */
    var toSend by mutableStateOf(false)

    /** The team let this phone go and its online project went with it (ADR 0018): said, then home. */
    var gone by mutableStateOf<String?>(null)

    /** Whether the map labels the features with who last edited or who collected each, and who that is, by layer and fid. */
    var namesShown by mutableStateOf(NamesShown.NONE)
    var editors by mutableStateOf<Map<String, Map<Long, String>>>(emptyMap())

    /** How many features on the map came before the phone kept who collected them, while collectors are shown. */
    var uncollected = 0

    /**
     * The features with conflicts to settle (protocol v1 6.5), by layer and fid, marked on the map, each with the other
     * places conflicts of its geometry have.
     */
    var conflicts by mutableStateOf<Map<String, Map<Long, List<JsonObject>>>>(emptyMap())

    /** Sharing this phone's position with the team (protocol v1 10.3): the user's own choice, which no team setting turns off. */
    var sharing by mutableStateOf(false)

    /** Sharing asked for before location was allowed: it starts once it is. */
    var wantsSharing by mutableStateOf(false)

    /** The teammates' last positions, by member. */
    val teammates = mutableStateMapOf<String, TeamPosition>()

    /** That the team's tasks changed (protocol v1 14.4), true when they are all to be read again. */
    val taskReminders = Channel<Boolean>(Channel.UNLIMITED)

    /** That the team's reviews changed (protocol v1 15.4), true when they are all to be read again. */
    val reviewReminders = Channel<Boolean>(Channel.UNLIMITED)

    /** Whether this member may give tasks (assign_tasks). */
    var mayGiveTasks by mutableStateOf(false)

    /** This phone's own member in the team, as hello says: its own positions are not a teammate's. */
    var me by mutableStateOf<String?>(null)

    /** A sync under way: one at a time, on a lock of its own. */
    val syncing = Mutex()

    /** One the user asked for, waiting for the one under way. */
    var syncAsked by mutableStateOf(false)

    /** One that says nothing waits for the sync under way: after a save, or as the channel reminds. */
    var quietAsked = false

    /** One under way that the user asked for, said beside the project's name. */
    var syncShown by mutableStateOf(false)
}
