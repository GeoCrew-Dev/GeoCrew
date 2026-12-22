package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.runBlocking
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.LongWork
import org.junit.Test
import org.junit.runner.RunWith

/** The analysis tools stopped part way (ADR 0010): nothing of what they were making is left, and everything else goes on. */
@RunWith(AndroidJUnit4::class)
class AnalysisStopTest : AnalysisBench("analysis-stop") {
    // A run that is asked to stop at its [at]th look, and counts them.
    private class StopsAt(private val at: Int) : LongWork() {
        var looks = 0
            private set

        override fun stopping(): Boolean = ++looks >= at
    }

    private fun run(spec: ActionSpec, work: LongWork): Outcome =
        runBlocking(LongWork.current.asContextElement(work)) { registry.invoke(Caller.USER, spec.id, params(spec)) }

    private val temporary = File(System.getProperty("java.io.tmpdir")!!)

    // All a tool stopped part way could leave behind it: layers, tables, rows, files, and steps to take back.
    private fun state(): Map<String, Any?> {
        val project = workspace.current!!
        return mapOf(
            "layers" to project.layers.map { it.toString() },
            "tables" to project.data { ds -> ds.sql("SELECT name, sql FROM sqlite_master ORDER BY name") },
            "counts" to project.layers.map { project.count(it.name) },
            "temporary" to temporary.list().orEmpty().filter { it.startsWith("geocrew") }.sorted(),
            "undo" to registry.canUndo(Workspace.PROJECT_SCOPE),
            "redo" to registry.canRedo(Workspace.PROJECT_SCOPE),
        )
    }

    // Leaves one unsaved step to take back and one to make again in a layer no tool is given.
    private fun halfEdited() {
        layer("在改的", "field-point", listOf(""""点名": "原来"""" to point(0.001, 0.001)))
        for (n in 1..2) done(run(Editing.ADD, """{"layer": "在改的", "geometry": ${point(0.002, 0.001 * n)}, "properties": {"点名": "新$n"}}"""))
        assertIs<Outcome.Done>(run(ActionRegistry.UNDO, """{"scope": "${Workspace.PROJECT_SCOPE}"}"""))
    }

    /** Every tool there is, stopped at its first look, half way and at its last: what it had begun is gone, and the next run is as ever. */
    @Test
    fun aStoppedToolLeavesNothingAndTheNextRunIsAsEver() {
        layers("停")
        for (l in LAYERS) filter(l, FILTER) // with a filter on every one of the tools has something to make
        halfEdited()
        for (spec in AnalysisActions.SPECS) {
            val whole = StopsAt(Int.MAX_VALUE)
            val out = run(spec, whole)
            val expected = result(spec, out)
            // It looks before and after it reads a layer, and at each feature it writes, or before and after GDAL.
            assertTrue(whole.looks > (if (madeBy(out).isEmpty()) 2 else 4), "${spec.id} looks ${whole.looks} times")
            val before = state()
            assertEquals(true to true, before["undo"] to before["redo"], "there is something to keep")
            for (at in setOf(1, whole.looks / 3, whole.looks / 2, whole.looks - 1, whole.looks)) {
                assertFailsWith<LongWork.Stopped>("${spec.id} at look $at of ${whole.looks}") { run(spec, StopsAt(at)) }
                assertEquals(before, state(), "${spec.id} stopped at look $at of ${whole.looks}")
            }
            assertEquals(expected, result(spec, run(spec, LongWork())), "${spec.id} after it was stopped")
        }
        assertIs<Outcome.Done>(run(ActionRegistry.REDO, """{"scope": "${Workspace.PROJECT_SCOPE}"}"""))
        assertEquals(3, features("在改的").size)
    }

    /** Asked to stop when the layer is being put away: it is too late, and the user is told so and gets the whole layer. */
    @Test
    fun askedTooLateAToolMakesItsWholeLayer() {
        layers("晚了")
        val work = LongWork()
        val late = object : LongWork() {
            // Never stops of itself; what the user's word comes to is asked of the run once it is over.
            override fun stopping() = false
        }
        val buffer = AnalysisActions.SPECS.single { it.id == AnalysisActions.BUFFER }
        val made = madeBy(run(buffer, late)).single()
        assertEquals(false, late.stop(), "past stopping")
        assertEquals(6, features(made).size, "the points that have a place")
        // And in time: nothing is made.
        assertEquals(true, work.stop())
        val names = workspace.current!!.layers.map { it.name }
        assertFailsWith<LongWork.Stopped> { run(buffer, work) }
        assertEquals(names, workspace.current!!.layers.map { it.name })
    }
}
