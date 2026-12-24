package org.geocrew.core.action

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.FormLayer.Shape
import org.geocrew.core.action.ToolForm.Problem

class ToolFormTest {
    private fun spec(params: String) =
        ActionSpec("analysis.try", "Try", "A tool to try the form on", Json.parseToJsonElement(params).jsonObject, Risk.EDIT, Stability.PREVIEW)

    // A tool with one of each kind of slot.
    private val buffer = spec(
        """{"type": "object", "additionalProperties": false, "required": ["layer", "metres"], "properties": {
            "layer": {"type": "string", "x-layer": "vector"},
            "metres": {"type": "number", "x-unit": "m", "exclusiveMinimum": 0, "maximum": 100000, "default": 100},
            "by": {"type": "string", "x-field-of": "layer", "x-field-type": "number"},
            "ends": {"enum": ["round", "flat"], "default": "flat"},
            "segments": {"type": "integer", "minimum": 1, "maximum": 64},
            "dissolve": {"type": "boolean"},
            "name": {"type": "string"}}}""",
    )

    // A project as it comes: a mixed table, a layer of no geometry, a name with a comma, a DEM, a layer with no fields.
    private val layers = listOf(
        FormLayer("断层", Shape.LINE, listOf(FormField("名称", false), FormField("倾角", true))),
        FormLayer("野外点", Shape.POINT, listOf(FormField("点名", false), FormField("高程", true), FormField("深度", true))),
        FormLayer("样品, 第二批", Shape.POINT, emptyList()),
        FormLayer("导入的", Shape.MIXED, listOf(FormField("x", true))),
        FormLayer("清单", Shape.TABLE, listOf(FormField("编号", true))),
        FormLayer("dem", Shape.DEM),
        FormLayer("地层", Shape.AREA, listOf(FormField("代号", false))),
    )

    @Test
    fun eachPropertyIsASlotInTheSchemasOrder() {
        val form = ToolForm(buffer, layers)
        assertEquals(listOf("layer", "metres", "by", "ends", "segments", "dissolve", "name"), form.slots.map { it.name })
        assertEquals(ToolForm.LayerSlot("layer", true, "vector"), form.slots[0])
        assertEquals(ToolForm.NumberSlot("metres", true, whole = false, unit = "m", maximum = 100000.0, above = 0.0), form.slots[1])
        assertEquals(ToolForm.FieldSlot("by", false, "layer", "number"), form.slots[2])
        assertEquals(listOf("round", "flat"), (form.slots[3] as ToolForm.ChoiceSlot).options.map { it.content })
        assertEquals(ToolForm.NumberSlot("segments", false, whole = true, unit = null, minimum = 1.0, maximum = 64.0), form.slots[4])
        assertTrue(form.slots[5] is ToolForm.SwitchSlot)
        assertTrue(form.slots[6] is ToolForm.TextSlot)
    }

    @Test
    fun aLayerSlotOffersOnlyTheLayersOfItsKind() {
        fun offered(kind: String) = ToolForm(spec("""{"type": "object", "properties": {"l": {"type": "string", "x-layer": "$kind"}}}"""), layers)
            .let { f -> f.layersFor(f.slots.single() as ToolForm.LayerSlot) }
        // A GEOMETRY table holds all three; a table of no geometry and a raster are no vector layer.
        assertEquals(listOf("断层", "野外点", "样品, 第二批", "导入的", "地层"), offered("vector"))
        assertEquals(listOf("野外点", "样品, 第二批", "导入的"), offered("point"))
        assertEquals(listOf("断层", "导入的"), offered("line"))
        assertEquals(listOf("导入的", "地层"), offered("area"))
        assertEquals(listOf("dem"), offered("dem"))
        assertEquals(listOf("断层", "导入的", "地层"), offered("line_or_area"))
        assertEquals(emptyList(), offered("bogus"))
        // A project with nothing of the kind: a required layer stays empty, and is missing.
        val none = ToolForm(buffer, listOf(FormLayer("清单", Shape.TABLE)))
        val start = none.start()
        assertNull(start["layer"])
        assertEquals(Problem.MISSING, none.problem(none.slots[0], start))
        assertNull(none.params(start))
    }

    @Test
    fun theFormOpensOnDefaultsAndTheFirstLayerThatFits() {
        val form = ToolForm(buffer, layers)
        val start = form.start()
        assertEquals("断层", start["layer"])
        assertEquals("100", start["metres"])
        assertNull(start["by"], "an optional field is left for the user")
        assertEquals("flat", start["ends"])
        assertNull(start["segments"])
        assertEquals("false", start["dissolve"])
        // A default layer that is not in the project, or not of the kind, gives way to the first that fits.
        val odd = spec("""{"type": "object", "required": ["l"], "properties": {"l": {"type": "string", "x-layer": "area", "default": "野外点"}}}""")
        assertEquals("导入的", ToolForm(odd, layers).start()["l"])
    }

    @Test
    fun aFieldSlotFollowsItsLayer() {
        val form = ToolForm(
            spec(
                """{"type": "object", "required": ["layer", "by"], "properties": {"layer": {"type": "string", "x-layer": "point"},
                "by": {"type": "string", "x-field-of": "layer", "x-field-type": "number"}, "label": {"type": "string", "x-field-of": "layer", "x-field-type": "text"},
                "any": {"type": "string", "x-field-of": "layer"}}}""",
            ),
            layers,
        )
        val by = form.slots[1] as ToolForm.FieldSlot
        val start = form.start()
        assertEquals("野外点", start["layer"])
        assertEquals(listOf("高程", "深度"), form.fieldsFor(by, start))
        assertEquals("高程", start["by"], "a required field takes the first that fits")
        assertEquals(listOf("点名"), form.fieldsFor(form.slots[2] as ToolForm.FieldSlot, start))
        assertEquals(listOf("点名", "高程", "深度"), form.fieldsFor(form.slots[3] as ToolForm.FieldSlot, start))

        // Another field picked, then another layer: a field the layer has not goes; the layer's first takes its place.
        val picked = form.change(start + ("by" to "深度"))
        assertEquals("深度", picked["by"])
        val moved = form.change(picked + ("layer" to "导入的"))
        assertEquals("x", moved["by"])
        // A layer with no field of the type: none, and the slot is missing.
        val bare = form.change(moved + ("layer" to "样品, 第二批"))
        assertNull(bare["by"])
        assertEquals(Problem.MISSING, form.problem(by, bare))
        // A field typed by hand that the layer lacks is not offered.
        assertEquals(Problem.NOT_OFFERED, form.problem(by, start + ("by" to "点名")))
    }

    @Test
    fun aFieldKnownByItsNameIsNeverAnotherOne() {
        fun opens(names: String) = ToolForm(
            spec(
                """{"type": "object", "required": ["layer", "by"], "properties": {"layer": {"type": "string", "x-layer": "point"},
                "by": {"type": "string", "x-field-of": "layer", "x-field-type": "number", "x-field-names": $names}}}""",
            ),
            layers,
        ).let { it to it.start() }
        assertEquals("深度", opens("""["depth", "深度"]""").second["by"], "not 高程, which comes first")
        val (form, start) = opens("""["倾角", "点名"]""")
        assertNull(start["by"], "no number field of that name: the user picks")
        assertEquals(Problem.MISSING, form.problem(form.slots[1], start))
        assertEquals("高程", form.change(start + ("by" to "高程"))["by"], "what the user picked stays")
    }

    @Test
    fun aNumberIsOnlyOneWrittenAsANumberAndWithinItsLimits() {
        val form = ToolForm(buffer, layers)
        val metres = form.slots[1]
        val segments = form.slots[4]
        val start = form.start()
        fun metres(text: String) = form.problem(metres, start + ("metres" to text))
        fun segments(text: String) = form.problem(segments, start + ("segments" to text))
        // Kotlin's toDouble takes 12D and 1f, and NaN: none of them is a distance.
        for (text in listOf("12D", "1f", "NaN", "Infinity", "0x1F", "1,5", "５", "12 m", "--3", "1e")) assertEquals(Problem.NOT_A_NUMBER, metres(text), text)
        assertNull(metres(" 3.2e-7 "), "a tiny distance is a number, and above 0")
        assertNull(metres(".5"))
        assertNull(metres("5."))
        assertNull(metres("100000"))
        assertEquals(Problem.TOO_LARGE, metres("100000.001"))
        assertEquals(Problem.TOO_SMALL, metres("0"), "exclusiveMinimum: 0 itself is out")
        assertEquals(Problem.TOO_SMALL, metres("-1e-9"))
        assertEquals(Problem.MISSING, metres("  "))
        assertNull(segments(""), "optional: left out")
        assertEquals(Problem.NOT_WHOLE, segments("2.5"))
        assertNull(segments("2.0"), "JSON Schema counts 2.0 as whole")
        assertEquals(Problem.TOO_SMALL, segments("0"))
        assertNull(segments("64"))
        assertEquals(Problem.TOO_LARGE, segments("65"))
        assertEquals(1e-7, ToolForm.numberOf("1E-7"))
    }

    @Test
    fun theParamsAreTheActionsAndFitItsSchema() {
        val form = ToolForm(buffer, layers)
        val values = form.start() + mapOf("layer" to "样品, 第二批", "metres" to "3.2e-7", "ends" to "round", "segments" to "8", "dissolve" to "true", "name" to "  缓冲 ")
        val params = form.params(values)!!
        assertEquals(
            Json.parseToJsonElement("""{"layer": "样品, 第二批", "metres": 3.2E-7, "ends": "round", "segments": 8, "dissolve": true, "name": "缓冲"}"""),
            params,
        )
        assertEquals(JsonPrimitive(8L), params["segments"])
        assertNull(Schema.check(buffer.params, params))
        // A choice keeps the type the action gave it.
        val levels = ToolForm(spec("""{"type": "object", "required": ["n"], "properties": {"n": {"enum": [1, 2.5, "多"]}}}"""), layers)
        assertEquals(JsonObject(mapOf("n" to JsonPrimitive(2.5))), levels.params(mapOf("n" to "2.5")))
        assertEquals(Problem.NOT_OFFERED, levels.problem(levels.slots.single(), mapOf("n" to "3")))
        // Anything wrong: no params.
        assertNull(form.params(values + ("metres" to "12D")))
        assertNull(form.params(values + ("ends" to "square")))
    }

    @Test
    fun theLayerPickedIsOneTheSlotTakes() {
        val form = ToolForm(buffer, layers.map { if (it.name == "断层") it.copy(filtered = 3) else it })
        val slot = form.slots[0] as ToolForm.LayerSlot
        assertEquals(3, form.picked(slot, form.start())?.filtered)
        assertNull(form.picked(slot, mapOf("layer" to "dem")), "a raster is no vector layer")
        assertNull(form.picked(slot, emptyMap()))
    }

    @Test
    fun whatWasFilledInStaysWhenTheProjectsLayersChange() {
        val filled = ToolForm(buffer, layers).let { it.put(it.put(it.put(it.start(), "layer", "野外点"), "by", "深度"), "metres", "25,") }
        // A sync brings a layer in, first in the list, and a point into a filtered one: all as typed, also what is half typed.
        val more = listOf(FormLayer("新来的", Shape.POINT, listOf(FormField("数", true)))) + layers.map { if (it.name == "野外点") it.copy(filtered = 7) else it }
        assertEquals(filled, ToolForm(buffer, more).keep(filled))
        // The layer was renamed or deleted by a teammate: none is picked in its place, nor a field, and the rest stays.
        val less = ToolForm(buffer, layers.filter { it.name != "野外点" })
        val kept = less.keep(filled)
        assertEquals(filled - "layer" - "by", kept)
        assertEquals(Problem.MISSING, less.problem(less.slots[0], kept))
        // Only the field went.
        val noField = ToolForm(buffer, layers.map { l -> if (l.name == "野外点") l.copy(fields = l.fields.filter { it.name != "深度" }) else l })
        assertEquals(filled - "by", noField.keep(filled))
    }

    @Test
    fun theFormsKeysAreLeftAloneByTheSchemaCheck() {
        val params = Json.parseToJsonElement("""{"layer": "断层", "metres": 5}""").jsonObject
        assertNull(Schema.check(buffer.params, params))
    }

    @Test
    fun shapesAreTakenFromOgrsGeometryTypes() {
        assertEquals(Shape.POINT, FormLayer.shapeOf("Point"))
        assertEquals(Shape.POINT, FormLayer.shapeOf("MultiPoint25D"))
        assertEquals(Shape.LINE, FormLayer.shapeOf("MULTILINESTRING"))
        assertEquals(Shape.AREA, FormLayer.shapeOf("Polygon"))
        assertEquals(Shape.MIXED, FormLayer.shapeOf("Geometry"))
        assertEquals(Shape.MIXED, FormLayer.shapeOf("GeometryCollection"))
        assertEquals(Shape.TABLE, FormLayer.shapeOf(null))
        assertEquals(Shape.TABLE, FormLayer.shapeOf("None"))
    }

    @Test
    fun aLayerIsReadFromProjectCurrentAndLayerInfo() {
        val layer = Json.parseToJsonElement("""{"name": "样品, 第二批", "id": "a1", "geometry": "MultiPoint", "visible": false}""").jsonObject
        val info = Json.parseToJsonElement(
            """{"fields": [{"name": "Au", "type": "real"}, {"name": "编号", "type": "string"}, {"name": "n", "type": "Integer64"},
                {"name": "", "type": "real"}, {"type": "real"}, {"name": 7, "type": "real"}, "坏", {"name": "日期", "type": "date"},
                {"name": "说不清"}]}""",
        ).jsonObject
        assertEquals(
            FormLayer("样品, 第二批", Shape.POINT, listOf(FormField("Au", true), FormField("编号", false), FormField("n", true), FormField("日期", false), FormField("说不清", false))),
            FormLayer.of(layer, info),
        )
        // With a filter on, how many features it lets through, none too; or that it cannot be used.
        fun read(info: String) = FormLayer.of(layer, Json.parseToJsonElement(info).jsonObject)!!
        assertEquals(12 to false, read("""{"count": 340, "filtered": 12}""").let { it.filtered to it.badFilter })
        assertEquals(0 to false, read("""{"count": 340, "filtered": 0}""").let { it.filtered to it.badFilter })
        assertEquals(null to true, read("""{"count": 340, "filter_broken": true}""").let { it.filtered to it.badFilter })
        // No info: no fields; no geometry: a table; no name: nothing.
        assertEquals(FormLayer("表", Shape.TABLE), FormLayer.of(Json.parseToJsonElement("""{"name": "表", "geometry": null}""").jsonObject, null))
        assertNull(FormLayer.of(Json.parseToJsonElement("""{"name": "", "geometry": "Point"}""").jsonObject, info))
        assertNull(FormLayer.of(Json.parseToJsonElement("""{"geometry": "Point"}""").jsonObject, info))
    }

    @Test
    fun aToolsResultSaysItsLayerAndWhatWasLeftOut() {
        val asked = Json.parseToJsonElement("""{"layer": "断层", "metres": 50, "name": "断层_缓冲"}""").jsonObject
        fun of(output: String) = ToolResult.of(Json.parseToJsonElement(output), asked)
        assertEquals(ToolResult("断层_缓冲(2)", 3, ToolResult.EMPTY), of("""{"layer": "断层_缓冲(2)", "left_out": 3, "why": "empty"}"""))
        // The name it was asked for when it names none; nothing left out says no reason.
        assertEquals(ToolResult("断层_缓冲", 0, null), of("""{"left_out": 0, "why": "empty"}"""))
        assertEquals(ToolResult("断层_缓冲", 0, null), ToolResult.of(null, asked))
        // A count that is no count is none: text, negative, a fraction below one, too large; a fraction above one is cut.
        assertEquals(0, of("""{"left_out": "3"}""").leftOut)
        assertEquals(0, of("""{"left_out": -2}""").leftOut)
        assertEquals(0, of("""{"left_out": 0.4}""").leftOut)
        assertEquals(0, of("""{"left_out": 1e12}""").leftOut)
        assertEquals(2, of("""{"left_out": 2.9}""").leftOut)
        // A reason a tool makes up is kept for the dialog to say in general words.
        assertEquals("far", of("""{"left_out": 1, "why": "far"}""").why)
        // Not an object, and no name asked for: nothing to name.
        assertEquals(ToolResult(null, 0, null), ToolResult.of(JsonPrimitive(true), JsonObject(emptyMap())))
    }

    @Test
    fun aToolThatMakesNoLayerGivesItsFiguresInOrderAndTheMostCommonValues() {
        val asked = Json.parseToJsonElement("""{"layer": "采样点", "field": "品位"}""").jsonObject
        val r = ToolResult.of(
            Json.parseToJsonElement(
                """{"figures": {"features": "4", "min": "3.2e-7", "sd": 0.5, "mean": "1.00001"},
                "common": [{"value": "砂岩", "count": 2}, {"value": "", "count": 1}, {"value": "页岩", "count": "1"},
                {"value": "灰岩", "count": 0}, {"value": "泥岩", "count": 1}, "x"]}""",
            ),
            asked,
        )
        assertNull(r.layer)
        // Only text figures, in the order given; a number where text is due is dropped, not shown as 0.5.
        assertEquals(listOf("features" to "4", "min" to "3.2e-7", "mean" to "1.00001"), r.figures)
        // A blank value, a count that is text, a count below one and an entry that is no object are dropped.
        assertEquals(listOf("砂岩" to 2, "泥岩" to 1), r.common)
        assertEquals(emptyList<Pair<String, String>>(), ToolResult.of(null, asked).figures)
        // A name typed for figures alone names no layer: none was made.
        val named = Json.parseToJsonElement("""{"layer": "采样点", "name": "岩性数"}""").jsonObject
        assertNull(ToolResult.of(Json.parseToJsonElement("""{"figures": {"features": "4"}}"""), named).layer)
    }

    @Test
    fun aToolThatMakesSeveralLayersSaysHowManyMore() {
        val asked = Json.parseToJsonElement("""{"layer": "采样点", "field": "岩性"}""").jsonObject
        fun of(output: String) = ToolResult.of(Json.parseToJsonElement(output), asked)
        assertEquals(ToolResult("采样点_砂岩", 0, null, more = 2), of("""{"layer": "采样点_砂岩", "new_layers": ["采样点_砂岩", "采样点_泥岩", "采样点_灰岩"], "left_out": 0}"""))
        // One layer, none listed, or a list of no names: no more.
        assertEquals(0, of("""{"layer": "a", "new_layers": ["a"]}""").more)
        assertEquals(0, of("""{"layer": "a"}""").more)
        assertEquals(0, of("""{"layer": "a", "new_layers": [1, null, {}]}""").more)
        assertEquals(1, of("""{"layer": "a", "new_layers": ["a", 7, "b"]}""").more)
    }

    @Test
    fun aCrsSlotStartsAtItsDefaultAndTakesAnyDefinition() {
        val form = ToolForm(
            spec(
                """{"type": "object", "required": ["layer", "srs"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "srs": {"type": "string", "x-crs": true, "default": "EPSG:4490"},
                    "other": {"type": "string", "x-crs": false}}}""",
            ),
            layers,
        )
        assertEquals(ToolForm.CrsSlot("srs", true), form.slots[1])
        assertTrue(form.slots[2] is ToolForm.TextSlot, "x-crs false is plain text")
        val start = form.start()
        assertEquals("EPSG:4490", start["srs"])
        // A PROJ string is taken as it is, spaces inside and all; an empty one is missing.
        val proj = "+proj=tmerc +lat_0=0 +lon_0=114 +k=1 +x_0=500000 +y_0=0 +ellps=GRS80 +units=m +no_defs"
        assertEquals(proj, form.params(start + ("srs" to " $proj "))!!["srs"]!!.let { (it as JsonPrimitive).content })
        assertEquals(Problem.MISSING, form.problem(form.slots[1], start + ("srs" to "  ")))
        assertNull(form.params(start + ("srs" to "")))
    }

    @Test
    fun aToolsResultSaysWhenItIsOnlyAnEstimate() {
        val asked = Json.parseToJsonElement("""{"layer": "点", "srs": "EPSG:2383"}""").jsonObject
        fun of(output: String) = ToolResult.of(Json.parseToJsonElement(output), asked)
        assertTrue(of("""{"layer": "点_2383", "estimate": true}""").estimate)
        assertEquals(false, of("""{"layer": "点_2383", "estimate": "true"}""").estimate, "text is no flag")
        assertEquals(false, of("""{"layer": "点_2383"}""").estimate)
    }

    // As analysis.extract has them: a condition on a layer's features, and features picked by hand that no form asks for.
    private val extract = spec(
        """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
            "layer": {"type": "string", "x-layer": "vector"},
            "filter": {"type": "string", "x-filter-of": "layer"},
            "fids": {"type": "array", "items": {"type": "integer"}, "x-hidden": true},
            "name": {"type": "string"}}}""",
    )

    @Test
    fun aConditionIsAlwaysAskedForAndGoesWithItsLayer() {
        val form = ToolForm(extract, layers)
        assertEquals(listOf("layer", "filter", "name"), form.slots.map { it.name }, "what is hidden is not asked")
        val slot = form.slots[1] as ToolForm.FilterSlot
        val start = form.start()
        assertEquals("断层", start["layer"])
        assertNull(start["filter"], "none is guessed")
        assertEquals(Problem.MISSING, form.problem(slot, start))
        assertNull(form.params(start), "with nothing said, there is nothing to run")
        assertEquals(listOf(FormField("名称", false), FormField("倾角", true)), form.fieldsOf(slot, start))
        assertEquals(emptyList(), form.fieldsOf(slot, emptyMap()))

        val steep = form.put(start, "filter", "\"倾角\" > 60")
        assertEquals("""{"layer":"断层","filter":"\"倾角\" > 60"}""", form.params(steep).toString())
        assertEquals("\"倾角\" > 60", form.put(steep, "name", "陡的")["filter"], "another slot leaves it")
        assertEquals("\"倾角\" > 60", form.put(steep, "layer", "断层")["filter"], "so does the same layer")
        val moved = form.put(steep, "layer", "野外点")
        assertNull(moved["filter"], "野外点 has no 倾角")
        assertNull(form.params(moved))
    }

    @Test
    fun whatIsGivenIsNotAskedForAndGoesAlong() {
        val fids = Json.parseToJsonElement("[3, 5]")
        // One picked by hand and named with a comma, of a layer this form is not even told of.
        val form = ToolForm(extract, emptyList(), mapOf("layer" to JsonPrimitive("样品, 第二批"), "filter" to null, "fids" to fids))
        assertEquals(listOf("name"), form.slots.map { it.name })
        assertEquals("""{"layer":"样品, 第二批","fids":[3,5]}""", form.params(form.start()).toString(), "what is given as null is left out")
        assertEquals("""{"layer":"样品, 第二批","fids":[3,5],"name":"选的"}""", form.params(form.put(form.start(), "name", " 选的 ")).toString())
        assertNull(Schema.check(extract.params, form.params(form.start())!!))
    }

    @Test
    fun aToolSaysThatOnlySavedFeaturesWentAlong() {
        val said = ToolResult.of(Json.parseToJsonElement("""{"layer": "新的", "left_out": 2, "why": "teammate", "saved_only": true}"""), JsonObject(emptyMap()))
        assertEquals(true, said.savedOnly)
        assertEquals(2 to ToolResult.TEAMMATE, said.leftOut to said.why)
        assertEquals(false, ToolResult.of(Json.parseToJsonElement("""{"layer": "新的", "saved_only": "true"}"""), JsonObject(emptyMap())).savedOnly)
    }

    @Test
    fun whatATeamKeepsIsCountedBesideWhatElseWasLeftOut() {
        val said = ToolResult.of(Json.parseToJsonElement("""{"layer": "新的", "left_out": 2, "why": "empty", "teammates_left_out": 5}"""), JsonObject(emptyMap()))
        assertEquals(Triple(2, ToolResult.EMPTY, 5), Triple(said.leftOut, said.why, said.teammates))
        assertEquals(0, ToolResult.of(Json.parseToJsonElement("""{"layer": "新的", "teammates_left_out": "5"}"""), JsonObject(emptyMap())).teammates)
    }

    private val conditional = """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
        "layer": {"type": "string", "x-layer": "point"},
        "how": {"type": "string", "enum": ["length", "points", "field"], "default": "length"},
        "metres": {"type": "number", "minimum": 1, "default": 100, "x-when": {"how": ["length"]}},
        "points": {"type": "string", "x-layer": "point", "x-when": {"how": ["points"]}},
        "within": {"type": "number", "description": "In metres.", "x-when": {"how": ["points", "field"]}, "x-optional": true},
        "by": {"type": "string", "x-field-of": "layer", "x-when": {"how": ["field"]}},
        "round": {"type": "boolean", "default": false, "x-when": {"how": ["length"]}},
        "to": {"type": "integer", "x-when": {"round": ["true"]}}}}"""

    @Test
    fun aParameterThatDoesNotCountIsNotShownNeededOrGiven() {
        val form = ToolForm(spec(conditional), layers)
        val start = form.start()
        fun names(values: Map<String, String>) = form.shown(values).map { it.name }
        assertEquals(listOf("layer", "how", "metres", "round"), names(start))
        // What was typed wrong and then hidden does not stand in the way, nor go to the action.
        val wrong = start + mapOf("metres" to "abc", "within" to "x", "to" to "1.5")
        assertNull(form.params(wrong))
        val points = wrong + mapOf("how" to "points", "points" to "", "within" to "")
        assertEquals(listOf("layer", "how", "points", "within"), names(points))
        assertNull(form.params(points), "the points are needed now")
        val given = form.params(points + ("points" to form.layersFor(form.slots.first() as ToolForm.LayerSlot).first()))!!
        assertEquals(setOf("layer", "how", "points"), given.keys, "within may be left out")
        assertNull(Schema.check(form.spec.params, given))
        // Back again, the wrong number is still there and still wrong.
        assertNull(form.params(points + ("how" to "length")))
        // Left empty, a choice is its default.
        assertEquals(names(start), names(start - "how"))
        assertEquals(names(start), names(start + ("how" to "")))
    }

    @Test
    fun aParameterThatHangsOnAHiddenOneIsHiddenToo() {
        val form = ToolForm(spec(conditional), layers)
        val round = form.start() + ("round" to "true")
        assertEquals(listOf("layer", "how", "metres", "round", "to"), form.shown(round).map { it.name })
        assertNull(form.params(round), "how many is needed")
        assertEquals(false, form.shown(round + ("how" to "points")).any { it.name == "to" })
        // Two that hang on each other are shown rather than asked for ever.
        val each = """{"type": "object", "properties": {"a": {"type": "string", "default": "x", "x-when": {"b": ["y"]}}, "b": {"type": "string", "default": "y", "x-when": {"a": ["x"]}}}}"""
        assertEquals(listOf("a", "b"), ToolForm(spec(each), layers).let { f -> f.shown(f.start()).map { it.name } })
    }

    @Test
    fun aFieldThatCountsOnlyAtTimesIsLeftForTheUser() {
        val form = ToolForm(spec(conditional), layers)
        val values = form.change(form.start() + ("how" to "field"))
        assertNull(values["by"])
        assertNull(form.params(values))
        val by = form.slots.single { it.name == "by" } as ToolForm.FieldSlot
        val first = form.fieldsFor(by, values).first()
        assertEquals(first, form.params(values + ("by" to first))!!["by"]!!.jsonPrimitive.content)
    }

    @Test
    fun aModelIsToldWhenEachParameterCounts() {
        val told = ToolForm.told(Json.parseToJsonElement(conditional).jsonObject).getValue("properties").jsonObject
        fun of(name: String) = told.getValue(name).jsonObject["description"]?.jsonPrimitive?.content
        assertEquals("Only when how is length; needed then.", of("metres"))
        assertEquals("Only when how is points or field; may be left out then. In metres.", of("within"))
        assertNull(of("layer"))
        val plain = Json.parseToJsonElement("""{"type": "object", "properties": {"a": {"type": "string"}}}""").jsonObject
        assertEquals(plain, ToolForm.told(plain))
        assertTrue("Only when how is length; needed then." in ActionManual(listOf(spec(conditional))).action(spec(conditional).id)!!)
    }

    @Test
    fun twoLayersOpenOnTwoDifferentOnesOrTheSecondIsLeftForTheUser() {
        fun opens(first: String, second: String, among: List<FormLayer> = layers) = ToolForm(
            spec("""{"type": "object", "required": ["layer", "other"], "properties": {"layer": {"type": "string", "x-layer": "$first"}, "other": {"type": "string", "x-layer": "$second"}}}"""), among,
        ).start()
        // As merge layers opened on the same one twice, and said so only once run.
        assertEquals(mapOf("layer" to "断层", "other" to "野外点"), opens("vector", "vector"))
        assertEquals(mapOf("layer" to "野外点", "other" to "样品, 第二批"), opens("point", "point"))
        assertEquals(mapOf("layer" to "野外点", "other" to "断层"), opens("point", "vector"))
        // A mixed layer would do for both, but there is only the one.
        val one = layers.filter { it.name == "导入的" }
        assertEquals(mapOf("layer" to "导入的"), opens("line", "area", one))
        assertNull(ToolForm(spec("""{"type": "object", "required": ["a", "b"], "properties": {"a": {"type": "string", "x-layer": "line"}, "b": {"type": "string", "x-layer": "area"}}}"""), one).let { it.params(it.start()) })
        // A raster is no layer of the other kind, whatever its name.
        val named = listOf(FormLayer("一", Shape.POINT), FormLayer("一", Shape.DEM))
        assertEquals(mapOf("layer" to "一", "other" to "一"), opens("point", "dem", named))
    }

    @Test
    fun severalLayersArePickedInTheirOrderAndNoneForTheUser() {
        val rasters = layers + FormLayer("影像", Shape.IMAGE) + FormLayer("dem 2", Shape.DEM)
        val form = ToolForm(spec("""{"type": "object", "required": ["rasters"], "properties": {"rasters": {"type": "array", "items": {"type": "string"}, "x-layers": "raster", "minItems": 2}}}"""), rasters)
        val slot = form.slots.single() as ToolForm.LayersSlot
        assertEquals(listOf("dem", "影像", "dem 2"), form.layersFor(slot))
        assertEquals(emptyMap(), form.start())
        assertNull(form.params(form.start()))
        assertNull(form.params(form.put(form.start(), "rasters", "影像")), "one is too few")
        val two = form.put(form.start(), "rasters", "影像\ndem")
        assertEquals("""{"rasters":["影像","dem"]}""", form.params(two).toString())
        // One taken out of the project meanwhile is no longer picked, the other still is.
        assertEquals(mapOf("rasters" to "dem"), ToolForm(form.spec, layers).keep(two))
        assertNull(form.params(form.put(two, "rasters", "影像\n没有的")))
        // A picture is offered where any raster goes, not where heights are wanted.
        fun offered(kind: String) = ToolForm(spec("""{"type": "object", "properties": {"l": {"type": "string", "x-layer": "$kind"}}}"""), rasters).let { f -> f.layersFor(f.slots.single() as ToolForm.LayerSlot) }
        assertEquals(listOf("dem", "dem 2"), offered("dem"))
        assertEquals(listOf("dem", "影像", "dem 2"), offered("raster"))
    }

    // As GDAL 3.12 prints them for gdal raster hillshade and viewshed.
    @Test
    fun aParameterIsAsGdalDescribesIt() {
        val gdal = GdalArguments(Json.parseToJsonElement("""{"name": "raster hillshade", "args": [
            {"name": "zfactor", "type": "real", "min_value": 0.0, "min_value_is_included": false},
            {"name": "altitude", "type": "real", "default": 45.0, "min_value": 0.0, "max_value": 90.0},
            {"name": "variant", "type": "string", "choices": ["regular", "combined", "Igor"], "default": "regular"},
            {"name": "no-edges", "type": "boolean"}, {"name": "position", "type": "real_list"}]}""").jsonObject)
        assertEquals("""{"type":"number","exclusiveMinimum":0.0}""", gdal.property("zfactor").toString())
        assertEquals("""{"type":"number","default":45.0,"minimum":0.0,"maximum":90.0,"x-unit":"deg"}""", gdal.property("altitude", Json.parseToJsonElement("""{"x-unit": "deg"}""").jsonObject).toString())
        assertEquals("""{"type":"string","enum":["combined","regular"],"default":"regular"}""", gdal.property("variant", choices = listOf("combined", "regular")).toString())
        assertEquals("""{"type":"boolean"}""", gdal.property("no-edges").toString())
        for (wrong in listOf<() -> Any>({ gdal.property("none") }, { gdal.property("position") }, { gdal.property("variant", choices = listOf("other")) })) assertTrue(runCatching { wrong() }.isFailure)
    }
}
