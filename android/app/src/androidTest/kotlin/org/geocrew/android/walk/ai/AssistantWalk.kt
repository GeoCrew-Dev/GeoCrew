package org.geocrew.android.walk.ai

import org.geocrew.android.R
import org.geocrew.android.walk.FakeModel
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.After
import org.junit.Test

/** The assistant with a model service set: agreeing to where the words go, the card before anything is done, and what was done. */
class AssistantWalk : Walk() {
    private val model = FakeModel()

    @After
    fun away() {
        model.close()
        graph.ai.set("", "", "")
        graph.ai.agree("")
    }

    @Test
    fun makesALayer() {
        val name = if (look.chinese) "泉点" else "Springs"
        graph.ai.set(model.address, "walk", "no-key")
        graph.ai.agree("")
        model.calls("layer.create" to """{"name": "$name", "template": "field-point", "language": "${if (look.chinese) "zh" else "en"}"}""")
        open(Sample(look.chinese).also { it.make(this) }.project)
        tap(R.string.map_ai)
        type(R.string.ai_ask, if (look.chinese) "建一个泉点图层" else "Make a layer for springs")
        shot("asking")
        tap(R.string.ai_send)
        see(R.string.ai_agree)
        shot("where-it-goes")
        tap(R.string.ai_agree)
        see(R.string.ai_will_do)
        shot("card")
        tap(R.string.ai_run)
        see(R.string.ai_send)
        shot("done")
        tap(R.string.close)
        tap(R.string.map_menu)
        tap(R.string.map_layers)
        see(name)
    }

    /** Questions about the data: counted, named and put in order on the phone, seen on the map and in the table; what was found is not sent. */
    @Test
    fun asksAboutTheData() {
        val sample = Sample(look.chinese).also { it.make(this) }
        val (name, dip) = if (look.chinese) "点名" to "倾角" else "Name" to "Dip"
        graph.ai.set(model.address, "walk", "no-key")
        graph.ai.agree(graph.ai.agreement)
        val steep = """{"layer": "${sample.points}", "where": [{"field": "$dip", "is": ">", "value": "60"}], "order": "$dip", "down": true, "take": 3}"""
        model.calls("data.query" to steep)
        open(sample.project)
        tap(R.string.map_ai)
        type(R.string.ai_ask, if (look.chinese) "倾角大于 60 的有几个，最陡的在哪" else "How many dip over 60, and where is the steepest")
        hideKeyboard()
        tap(R.string.ai_send)
        // Of the 23 with a dip, 7 are over 60; the steepest, 84 degrees, is the twentieth (worked out by hand from Sample).
        see(counted(R.plurals.ai_answer_count, 7))
        see("${sample.points} · $dip > 60")
        see("$dip 84")
        shot("answer")
        check(model.asked.none { "D020" in it.toString() || "\"84\"" in it.toString() }) { "what was found was sent to the model" }
        tap("D020")
        see(name)
        see("D020")
        shot("on-the-map")
        tap(R.string.close)

        // Imported features are of a day not known: said, not counted as today's.
        model.calls("data.query" to """{"layer": "${sample.points}", "made": "today"}""")
        tap(R.string.map_ai)
        type(R.string.ai_ask, if (look.chinese) "今天采了几个露头" else "How many outcrops today")
        hideKeyboard()
        tap(R.string.ai_send)
        see(counted(R.plurals.ai_answer_undated, 24))
        shot("today")

        model.calls("data.query" to steep)
        type(R.string.ai_ask, if (look.chinese) "倾角大于 60 的列出来" else "List those that dip over 60")
        hideKeyboard()
        tap(R.string.ai_send)
        see(counted(R.plurals.ai_answer_count, 7))
        tap(R.string.ai_answer_table)
        see("D020")
        see(counted(R.plurals.files_picked, 7))
        shot("in-the-table")
    }
}
