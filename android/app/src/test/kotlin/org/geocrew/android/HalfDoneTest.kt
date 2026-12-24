package org.geocrew.android

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.edit.FormDraft
import org.junit.Test
import org.maplibre.android.geometry.LatLng

// What of the map and of a form is not saved: that is asked about when it is left, and kept as the user types.
class HalfDoneTest {
    private val opened = FormNow(mapOf("点名" to "D008", "描述" to ""), "108.75", "34", "569289.3", "3763915", byXY = false, files = emptyList())

    @Test
    fun aFormNobodyTouchedHasNothingToLose() {
        assertNull(unsavedIn(opened, opened))
        // The other way of writing the same place, and a field the form has besides, empty.
        assertNull(unsavedIn(opened.copy(byXY = true), opened.copy(byXY = true)))
        assertNull(unsavedIn(opened.copy(texts = opened.texts + ("备注" to "")), opened))
        assertNull(unsavedIn(opened.copy(files = null), opened.copy(files = null)))
    }

    @Test
    fun aWordAPhotoAndACoordinateAreEachSomething() {
        assertEquals(FormDraft.Typed(mapOf("描述" to "灰"), was = mapOf("描述" to "")), unsavedIn(opened.copy(texts = opened.texts + ("描述" to "灰")), opened))
        assertEquals(FormDraft.Typed(mapOf("点名" to ""), was = mapOf("点名" to "D008")), unsavedIn(opened.copy(texts = opened.texts + ("点名" to "")), opened), "emptied counts")
        assertEquals(FormDraft.Typed(longitude = "108.75", latitude = "34.1"), unsavedIn(opened.copy(latitude = "34.1"), opened))
        assertEquals(FormDraft.Typed(easting = "569290", northing = "3763915"), unsavedIn(opened.copy(byXY = true, easting = "569290"), opened))
        val photo = JsonObject(mapOf("file" to JsonPrimitive("ab")))
        assertEquals(FormDraft.Typed(files = listOf(photo)), unsavedIn(opened.copy(files = listOf(photo)), opened))
        assertEquals(FormDraft.Typed(files = emptyList(), filesWere = listOf("ab")), unsavedIn(opened, opened.copy(files = listOf(photo))), "one taken away")
    }

    /** What was gone on with is for the feature it was typed for, and for no other. */
    @Test
    fun anotherFeatureDoesNotGetTheWordsOfTheFirst() {
        val half = HalfDone()
        val words = FormDraft.Typed(mapOf("描述" to "灰岩"))
        half.again = Triple("露头", 7L, words)
        assertEquals(words, half.againFor("露头", 7))
        assertNull(half.againFor("露头", 8))
        assertNull(half.againFor("露头", null))
        assertNull(half.againFor("断层", 7))
    }

    private val data = MapProject().apply {
        layers = listOf("""{"name": "露头", "id": "a"}""", """{"name": "断层", "id": "b"}""").map { Json.parseToJsonElement(it).jsonObject }
    }

    @Test
    fun whatIsHalfDoneOnTheMap() {
        val (adding, draw, form) = Triple(PlacingState(), DrawingState(), SelectedState())
        fun now() = halfDone(data, adding, draw, form)
        assertNull(now())
        // A feature looked at is nothing until something is typed.
        form.selected = "露头" to 7L
        assertNull(now())
        form.half.typed = FormDraft.Typed(mapOf("描述" to "灰岩"))
        assertEquals(FormDraft(FormDraft.Kind.FEATURE, "a", "露头", 0, 7, typed = form.half.typed), now())
        // A record under it, its own form open above: that counts by itself too.
        form.half.record = Triple("断层", null, FormDraft.Typed(mapOf("倾向" to "13")))
        assertEquals("b" to true, now()?.let { it.record?.tableId to (it.typed != null) })
        form.half.typed = null
        assertEquals(FormDraft(FormDraft.Kind.FEATURE, "a", "露头", 0, 7, record = FormDraft.Record("b", "断层", null, FormDraft.Typed(mapOf("倾向" to "13")))), now())
        form.half.record = null
        form.selected = null
        // A line begun is nothing until it has a vertex; reshaping one, nothing until it is changed.
        draw.start("断层", area = false)
        assertNull(now())
        draw.addVertex(LatLng(34.0, 108.75))
        assertEquals(FormDraft(FormDraft.Kind.DRAWING, "b", "断层", 0, vertices = listOf(108.75 to 34.0)), now())
        val shape = draw.drawing!!.copy(vertices = listOf(LatLng(34.0, 108.75), LatLng(34.1, 108.8)))
        draw.drawing = null
        draw.draft = shape
        assertEquals(FormDraft.Kind.SHAPE to 2, now()?.let { it.kind to it.vertices.size })
        draw.draft = null
        // A point placed is where it is, with nothing typed yet.
        adding.draft = Draft("露头", 108.75, 34.0, JsonObject(emptyMap()))
        assertEquals(FormDraft(FormDraft.Kind.POINT, "a", "露头", 0, vertices = listOf(108.75 to 34.0)), now())
        adding.draft = Draft("没有的", 108.75, 34.0, JsonObject(emptyMap()))
        assertNull(now())
    }

    @Test
    fun aShapeGoneOnWithIsAskedAboutBeforeItIsDropped() {
        val draw = DrawingState()
        val d = Drawing("断层", false, listOf(LatLng(34.0, 108.75), LatLng(34.1, 108.8)))
        draw.goOn(d)
        assertEquals(d, draw.drawing)
        draw.cancel()
        assertEquals(true to d, draw.cancelling to draw.drawing)
    }
}
