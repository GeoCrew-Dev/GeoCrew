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
}
