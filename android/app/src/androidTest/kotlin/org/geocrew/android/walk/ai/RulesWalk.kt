package org.geocrew.android.walk.ai

import org.geocrew.android.R
import org.geocrew.android.ThemeMode
import org.geocrew.android.walk.FakeModel
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.After
import org.junit.Test

/** "From now on": kept as a setting that goes back when its rule is off, or as words the model is told; the page that shows, turns off, changes and deletes them. */
class RulesWalk : Walk() {
    private val model = FakeModel()

    @After
    fun away() {
        model.close()
        graph.rules.rules.forEach { graph.rules.remove(it.id) }
        graph.ai.set("", "", "")
        graph.ai.agree("")
    }

    private fun ask(chinese: String, english: String) {
        type(R.string.ai_ask, if (look.chinese) chinese else english)
        hideKeyboard()
        tap(R.string.ai_send)
    }

    @Test
    fun aSettingAndWords() {
        val before = graph.settings.trackStep
        val (step, brief) = if (look.chinese) "以后轨迹都二十米记一个点" to "以后都用一句话回答" else "Always keep a track point every twenty metres" to "From now on answer in one sentence"
        graph.ai.set(model.address, "walk-1", "no-key")
        graph.ai.agree(graph.ai.agreement)
        val sample = Sample(look.chinese).also { it.make(this) }
        open(sample.project)
        tap(R.string.map_ai)
        model.calls("rule.add" to """{"text": "$step", "setting": "track_metres", "value": "20", "this_project": true}""")
        ask(step, step)
        see(R.string.ai_will_do)
        shot("the-card")
        tap(R.string.ai_run)
        see(R.string.ai_done)
        until("the setting to hold") { graph.settings.trackStep == 20 }
        model.calls("rule.add" to """{"text": "$brief"}""")
        ask(brief, brief)
        tap(R.string.ai_run)
        until("both rules") { graph.rules.rules.size == 2 }
        model.says("OK")
        ask("你好", "Hello")
        see("OK")
        check(brief in model.asked.last().toString().substringBefore("\"role\":\"user\"")) { "the model was not told the rule" }

        tap(R.string.rules)
        until("the project it holds in") { showsPart(sample.project) }
        shot("rules")
        tap(brief)
        see(R.string.rule_change)
        type(R.string.rule_text, "$brief.")
        shot("change")
        hideKeyboard()
        tap(R.string.rule_today)
        tap(R.string.save)
        see("$brief.")
        // The setting's rule off: the setting is as it was.
        act("rule.change", """{"id": "${graph.rules.rules.first().id}", "on": false}""")
        until("the setting to go back") { graph.settings.trackStep == before }
        shot("one-off")
        tap(R.string.delete, beside = step)
        shot("delete")
        tap(R.string.delete)
        // The conversation behind still has the words.
        until("the rule to go") { graph.rules.rules.none { it.text == step } }
        gone(R.string.rule_delete_title)
        tap(R.string.rule_make)
        shot("a-new-one")
        tap(R.string.cancel)
    }

    /** What the user sets by hand wins over a rule. */
    @Test
    fun setByHand() {
        val was = graph.settings.themeMode
        open()
        act("rule.add", """{"text": "light", "setting": "theme", "value": "light"}""")
        until("the light theme") { graph.settings.themeMode == ThemeMode.LIGHT }
        tap(R.string.settings)
        tap(R.string.theme_dark)
        until("the rule off") { graph.rules.rules.single().let { !it.on } }
        check(graph.settings.themeMode == ThemeMode.DARK)
        scrollTo(R.string.rules)
        tap(R.string.rules)
        shot("off-by-hand")
        graph.settings.setTheme(was)
    }
}
