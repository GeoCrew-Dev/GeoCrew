package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.sync.Level
import org.geocrew.core.sync.MyAccess
import org.geocrew.core.sync.Workspace as Rules
import org.junit.Test
import org.junit.runner.RunWith

// The analysis tools in a team's online project (ADR 0018): a layer a tool makes is this phone's own, so nothing of what the
// team does not let this member keep may get into it.
@RunWith(AndroidJUnit4::class)
class AnalysisTeamTest : AnalysisBench("analysis-team") {
    /** The layers of the bench in a team's online project, all sent: those marked 是 this member's, the others a teammate's. */
    private fun teamLayers(name: String) {
        layers(name, inTeam = true)
        val project = workspace.current!!
        project.data { ds ->
            Outbox.ensureRows(ds)
            for (l in LAYERS) for (row in rows(ds, "SELECT (fid + 0) AS f, ${ProjectFormat.identifier(KEEP)} AS k FROM ${ProjectFormat.identifier(l)}")) {
                val id = project.layers.single { it.name == l }.id
                val owner = if (row["k"] == "是") "me" else "other"
                ds.sql(
                    "INSERT OR REPLACE INTO ${ProjectFormat.ROWS_TABLE} (layer_id, fid, uuid, owner, seq) " +
                        "VALUES ('$id', ${row["f"]}, '${java.util.UUID.randomUUID()}', '$owner', 7)",
                )
            }
        }
        keep(Level.OWN)
    }

    /** The team lets this member keep [level] of each layer, but [one] of layer [of]. */
    private fun keep(level: Level, of: String? = null, one: Level = level) = workspace.current!!.let { project ->
        val each = project.layers.associate { it.id to mapOf(Rules.KEEP_ROWS to if (it.name == of) one else level) }
        project.data { Keeping.record(it, "me", MyAccess(1, false, mapOf(Rules.KEEP_ROWS to level), each), 3, System.currentTimeMillis()) }
    }

    private fun makesLayer(spec: ActionSpec) = spec.id != AnalysisActions.FIELD_STATS

    // What was made, without what was left out: that differs, as teammates' features are counted and deleted ones are not.
    private fun made(result: String) = result.lines().filterNot { it.startsWith(ToolResult.LEFT_OUT) || it.startsWith(ToolResult.WHY) }

    /**
     * Every tool there is comes to what it comes to with the teammates' features deleted, and says how many it left out;
     * where the team lets everything stay, to what it comes to outside a team. None is missed, a tool added later neither.
     */
    @Test
    fun everyToolLeavesOutWhatTheTeamDoesNotLetStay() {
        val specs = AnalysisActions.SPECS.filter { layerKeys(it).isNotEmpty() }
        layers("删了")
        var hidden = emptyMap<String, Int>()
        for (l in LAYERS) {
            run(Editing.START, """{"layer": "$l"}""")
            val theirs = features(l).filter { value(it, KEEP) != "是" }
            for (f in theirs) done(run(Editing.DELETE, """{"layer": "$l", "fid": ${f.getValue("id")}}"""))
            done(run(Editing.SAVE_ALL))
            hidden = hidden + (l to theirs.size)
        }
        val deleted = specs.associate { it.id to result(it) }
        layers("全部")
        val all = specs.associate { it.id to result(it) }
        teamLayers("在线")
        for (spec in specs) {
            keep(Level.OWN)
            val o = run(spec.id, params(spec))
            val kept = result(spec, o)
            if (!makesLayer(spec)) {
                assertEquals(all[spec.id], kept, "${spec.id} makes no layer: its figures are of all there is to see")
                continue
            }
            assertEquals(made(deleted.getValue(spec.id)), made(kept), "${spec.id}: only this member's")
            assertNotEquals(all[spec.id], deleted[spec.id], "${spec.id}: a teammate's features matter to it, or this proves nothing")
            val out = done(o)
            fun count(key: String) = (out[key] as? JsonPrimitive)?.intOrNull ?: 0
            val said = count(ToolResult.TEAMMATES) + if ((out[ToolResult.WHY] as? JsonPrimitive)?.contentOrNull == ToolResult.TEAMMATE) count(ToolResult.LEFT_OUT) else 0
            // Of an extract those its condition leaves out are not counted: the one 丙 of the points.
            val counted = layerKeys(spec).keys.mapNotNull { params(spec)[it]?.jsonPrimitive?.content }.distinct().sumOf { hidden.getValue(it) }
            assertEquals(if (spec.id == AnalysisActions.EXTRACT) counted - 1 else counted, said, "${spec.id} says how many")
            keep(Level.ALL)
            assertEquals(all[spec.id], result(spec), "${spec.id}: all may stay")
        }
    }

    /** Of each layer each tool takes: one the team lets nobody keep stops it, and so does one of teammates' features alone, each saying so. */
    @Test
    fun everyToolSaysItIsTheTeamThatLetsNothingStay() {
        teamLayers("不留")
        val project = workspace.current!!
        val before = project.layers.map { it.name }
        for (spec in AnalysisActions.SPECS.filter(::makesLayer)) for (key in layerKeys(spec).keys) {
            val layer = params(spec).getValue(key).jsonPrimitive.content
            keep(Level.ALL, of = layer, one = Level.NONE)
            assertEquals(AnalysisActions.NOT_KEPT, failure(run(spec.id, params(spec))), "${spec.id}, $key")
            keep(Level.ALL, of = layer, one = Level.OWN)
            val id = project.layers.single { it.name == layer }.id
            project.data { it.sql("UPDATE ${ProjectFormat.ROWS_TABLE} SET owner = 'other ' || owner WHERE layer_id = '$id'") }
            assertEquals(AnalysisActions.TEAMMATES, failure(run(spec.id, params(spec))), "${spec.id}, $key")
            project.data { it.sql("UPDATE ${ProjectFormat.ROWS_TABLE} SET owner = substr(owner, 7) WHERE layer_id = '$id'") }
        }
        // Counting by a field's values makes no layer either.
        keep(Level.NONE)
        val counted = done(run(AnalysisActions.SUMMARIZE, JsonObject(mapOf("layer" to JsonPrimitive(POINTS), "how" to JsonPrimitive("field"), "group_by" to JsonPrimitive("类")))))
        assertTrue(ToolResult.FIGURES in counted || ToolResult.COMMON in counted, counted.keys.toString())
        assertEquals(before, workspace.current!!.layers.map { it.name }, "nothing was made")
    }
}
