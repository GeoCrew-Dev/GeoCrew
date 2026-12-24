package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class LayerFormTest {
    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test
    fun aRuleReadsAsItIsWritten() {
        val rule = FieldRule(FieldRule.Default(FieldRule.Kind.EXPR, "round(longitude(), 3)"), required = true, unique = true, check = "\"倾角\" <= 90", message = "倾角不会超过 90")
        val form = LayerForm.with(null, "f1", rule)
        assertEquals(
            json("""{"fields": {"f1": {"default": {"kind": "expr", "expr": "round(longitude(), 3)"}, "required": true, "unique": true, "check": "\"倾角\" <= 90", "message": "倾角不会超过 90"}}}"""),
            form,
        )
        assertEquals(mapOf("f1" to rule), LayerForm.rules(form))
        assertEquals(json("{}"), LayerForm.with(form, "f1", null))
    }

    /** What a newer version put there is not this one's to throw away. */
    @Test
    fun whatIsNotKnownStays() {
        val form = json("""{"tabs": [1], "fields": {"f1": {"required": true, "hint": "看标签"}, "f2": {"default": {"kind": "moon"}}, "f3": "?"}}""")
        assertEquals(mapOf("f1" to FieldRule(required = true)), LayerForm.rules(form))
        val now = LayerForm.with(form, "f1", FieldRule(unique = true))
        assertEquals(json("""{"tabs": [1], "fields": {"f1": {"hint": "看标签", "unique": true}, "f2": {"default": {"kind": "moon"}}, "f3": "?"}}"""), now)
        assertEquals(json("""{"tabs": [1], "fields": {"f1": {"hint": "看标签"}, "f2": {"default": {"kind": "moon"}}, "f3": "?"}}"""), LayerForm.with(now, "f1", null))
    }

    /** A message with no condition says nothing; an expression that is not there makes no default. */
    @Test
    fun halvesAreNone() {
        assertNull(FieldRule.of(json("""{"message": "填错了"}""")))
        assertNull(FieldRule.of(json("""{"default": {"kind": "expr"}}""")))
        assertNull(FieldRule.of(json("""{"default": {"kind": "value", "value": " "}, "required": "yes"}""")))
        assertNull(FieldRule.of(null))
    }

    /** Only the field's own name in double quotes changes: a word in single quotes is a value. */
    @Test
    fun expressionsFollowARenamedField() {
        val form = json("""{"fields": {"f1": {"check": "\"倾角\" <= 90 AND \"岩性\" <> '倾角'"}, "f2": {"default": {"kind": "expr", "expr": "\"倾角\" + 1"}}, "f3": {"default": {"kind": "value", "value": "\"倾角\""}}}}""")
        assertEquals(
            json("""{"fields": {"f1": {"check": "\"倾角°\" <= 90 AND \"岩性\" <> '倾角'"}, "f2": {"default": {"kind": "expr", "expr": "\"倾角°\" + 1"}}, "f3": {"default": {"kind": "value", "value": "\"倾角\""}}}}"""),
            LayerForm.renamed(form, "倾角", "倾角°"),
        )
        assertEquals(form, LayerForm.renamed(form, "走向", "走"))
    }

    @Test
    fun aCopyHasItsOwnIds() {
        val form = json("""{"order": 1, "fields": {"a": {"required": true}, "b": {"unique": true}}}""")
        assertEquals(json("""{"order": 1, "fields": {"x": {"required": true}}}"""), LayerForm.moved(form, mapOf("a" to "x")))
    }
}
