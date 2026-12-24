package org.geocrew.core.ai

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Rules the user set: which hold, what the model is told, and what becomes of the settings while they hold and after. */
class RulesTest {
    private val day = LocalDate.of(2026, 12, 24)
    private val dark = Rule("1", "以后都用深色", "theme", "dark")
    private val short = Rule("2", "以后都用一句话回答")
    private val here = Rule("3", "这个工程里泉点都记水温", project = "p1", projectName = "北坡", until = day)

    @Test
    fun whichHold() {
        assertEquals(listOf(true, false, false, false), listOf(here.holds("p1", day), here.holds("p1", day.plusDays(1)), here.holds("p2", day), here.holds(null, day)), "through its last day, in its project only")
        assertEquals(false, dark.copy(on = false).holds(null, day))
        assertEquals("", Rules.told(listOf(dark, here), "p2", day), "a setting is no word to the model")
        assertTrue(Rules.told(listOf(short, dark, here), "p1", day).endsWith("\n- 以后都用一句话回答\n- 这个工程里泉点都记水温"))
        // The latest stay when there are too many.
        val many = List(60) { Rule("$it", "规则$it ".padEnd(150, '。')) }
        val told = Rules.told(many, null, day)
        assertTrue("规则59 " in told && "规则0 " !in told && told.length < Rules.MOST_TOLD + 150)
    }

    // A phone's settings, turned by rules.
    private class Phone(val settings: MutableMap<String, String>) {
        var before = emptyMap<String, String>()

        fun turn(rules: List<Rule>, open: String?, today: LocalDate) {
            val t = Rules.turn(rules, open, today, before) { settings[it] }
            settings += t.set
            before = t.before
        }
    }

    @Test
    fun aSettingIsPutBackWhenItsRuleEnds() {
        val phone = Phone(mutableMapOf("theme" to "system", "snapping" to "on"))
        val rule = dark.copy(project = "p1", until = day)
        phone.turn(listOf(rule), "p1", day)
        assertEquals("dark", phone.settings["theme"])
        phone.turn(listOf(rule), "p1", day)
        phone.turn(listOf(rule), "p2", day)
        assertEquals("system", phone.settings["theme"], "in another project it is as it was")
        phone.turn(listOf(rule), "p1", day)
        phone.turn(listOf(rule), "p1", day.plusDays(1))
        assertEquals(mapOf("theme" to "system", "snapping" to "on") to emptyMap<String, String>(), phone.settings to phone.before)
    }

    @Test
    fun theLatestOfTwoHoldsAndWhatWasBeforeBothComesBack() {
        val phone = Phone(mutableMapOf("theme" to "system"))
        val light = Rule("9", "白天用浅色", "theme", "light")
        phone.turn(listOf(dark), null, day)
        phone.turn(listOf(dark, light), null, day)
        assertEquals("light", phone.settings["theme"])
        phone.turn(listOf(dark), null, day)
        assertEquals("dark", phone.settings["theme"])
        phone.turn(emptyList(), null, day)
        assertEquals("system", phone.settings["theme"])
        // A rule for something this version has no setting for changes nothing.
        phone.turn(listOf(Rule("7", "x", "warp", "9")), null, day)
        assertEquals(mapOf("theme" to "system"), phone.settings.toMap())
    }

    @Test
    fun whatTheUserSetsByHandWins() {
        val rules = Rules.overruled(listOf(dark, short, dark.copy(id = "5", project = "p2")), "theme", "system", "p1", day)
        assertEquals(listOf(false, true, true), rules.map { it.on }, "the ones that hold it here, and no other")
        assertEquals(listOf(true, false, false), rules.map { it.overruled })
        // Dark everywhere, light in this one, and dark by hand here: only the light one is over.
        val both = Rules.overruled(listOf(dark, dark.copy(id = "6", value = "light", project = "p1")), "theme", dark.value!!, "p1", day)
        assertEquals(listOf(true, false), both.map { it.on })
    }

    @Test
    fun keptAndReadAgain() {
        val rules = listOf(dark, short.copy(on = false), here)
        assertEquals(rules, Rules.read(Rules.write(rules)))
        assertEquals(emptyList(), Rules.read("x"))
        assertEquals(false, Rules.read("""{"rules": [{"id": "1", "text": "a", "until": "soon"}]}""").single().on)
    }
}
