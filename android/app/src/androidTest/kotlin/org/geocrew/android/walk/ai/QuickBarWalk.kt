package org.geocrew.android.walk.ai

import org.geocrew.android.R
import org.geocrew.android.walk.FakeModel
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.After
import org.junit.Test

/** Buttons of the user's own on the map: a sentence saved from the toolbar's page, steps saved from the assistant and done again with no model, moved, changed and deleted. */
class QuickBarWalk : Walk() {
    private val model = FakeModel()

    @After
    fun away() {
        model.close()
        graph.ai.set("", "", "")
        graph.ai.agree("")
    }

    @Test
    fun aSentenceAndSteps() {
        val (asks, hides) = if (look.chinese) "今天几个" to "关掉露头" else "Count" to "Hide"
        graph.ai.set(model.address, "walk-1", "no-key")
        graph.ai.agree(graph.ai.agreement)
        val sample = Sample(look.chinese).also { it.make(this) }
        open(sample.project)
        tap(R.string.map_menu)
        tap(R.string.menu_map)
        tap(R.string.toolbar_edit)
        tap(R.string.quick_make)
        type(R.string.quick_name, asks)
        type(R.string.quick_words, if (look.chinese) "今天采了几个点" else "How many points today")
        shot("a-sentence")
        hideKeyboard()
        tap(R.string.save)
        see(asks)
        tap(R.string.move_up, beside = asks)
        shot("toolbar")
        tap(R.string.back)

        // Pressed on the map, it is asked at once.
        model.calls("data.query" to """{"kind": "point", "made": "today"}""")
        shot("on-the-map")
        tap(asks)
        see(counted(R.plurals.ai_answer_undated, 24))
        shot("asked")

        // Steps done once are kept, and done again without the model; layer.display can be undone, so at one press.
        model.calls("layer.display" to """{"layer": "${sample.points}", "visible": false}""")
        type(R.string.ai_ask, if (look.chinese) "把露头关掉" else "Hide the outcrops")
        hideKeyboard()
        tap(R.string.ai_send)
        tap(R.string.ai_run)
        see(R.string.ai_done)
        tap(R.string.quick_keep)
        type(R.string.quick_name, hides)
        hideKeyboard()
        shot("the-steps")
        tap(R.string.save)
        see(R.string.quick_made)
        tap(R.string.close)
        val asked = model.asked.size
        act("layer.display", """{"layer": "${sample.points}", "visible": true}""")
        tap(hides)
        see(words(R.string.quick_done, hides))
        shot("done-again")
        check(model.asked.size == asked) { "the model was asked" }

        tap(R.string.map_menu)
        tap(R.string.menu_map)
        tap(R.string.toolbar_edit)
        tap(hides)
        see(R.string.quick_change)
        shot("change")
        tap(R.string.cancel)
        tap(R.string.toolbar_remove, beside = hides)
        shot("delete")
        tap(R.string.delete)
        gone(hides)
        see(asks)
    }
}
