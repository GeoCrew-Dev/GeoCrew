package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType

class PositionFieldsTest {
    @Test
    fun `the fields are known by their names in either language, however the brackets are typed`() {
        val zh = listOf(Field("点名", FieldType.STRING), Field("定位误差(米)", FieldType.REAL), Field("定位方式", FieldType.STRING), Field("椭球高（米）", FieldType.REAL))
        assertEquals(mapOf(PositionField.ERROR to "定位误差(米)", PositionField.SOURCE to "定位方式", PositionField.HEIGHT to "椭球高（米）"), PositionField.found(zh))
        val en = listOf(Field("position error (M)", FieldType.REAL), Field(" Position from", FieldType.STRING))
        assertEquals(mapOf(PositionField.ERROR to "position error (M)", PositionField.SOURCE to " Position from"), PositionField.found(en))
    }

    @Test
    fun `a field that means something else, or cannot take it, is left alone`() {
        // Most take 高程 for the height above the sea, which is tens of metres off the ellipsoidal one; centimetres are not metres.
        val fields = listOf(
            Field("高程", FieldType.REAL), Field("海拔", FieldType.REAL), Field("定位误差（厘米）", FieldType.REAL), Field("Height", FieldType.REAL),
            Field("椭球高", FieldType.STRING), Field("定位方式", FieldType.STRING, options = listOf("RTK", "手持")),
        )
        assertEquals(emptyMap(), PositionField.found(fields))
        assertTrue(PositionField.taken(listOf("点名", "椭球高")))
        assertFalse(PositionField.taken(listOf("点名", "高程", "误差")))
    }

    private val fields = mapOf(PositionField.ERROR to "误差", PositionField.SOURCE to "方式", PositionField.HEIGHT to "高")

    @Test
    fun `coordinates changed by hand take back what was said of the position`() {
        val original = mapOf("误差" to "", "方式" to "", "高" to "", "描述" to "")
        val texts = original.toMutableMap()
        val note = PositionNote(fields, original)
        note.found(mapOf(PositionField.ERROR to "0.02", PositionField.SOURCE to "固定解", PositionField.HEIGHT to "482.445"), texts)
        assertEquals(mapOf("误差" to "0.02", "方式" to "固定解", "高" to "482.445", "描述" to ""), texts)
        texts["描述"] = "砂岩"
        texts["方式"] = "固定解，树下"
        note.byHand(texts)
        // What the user wrote themselves is theirs.
        assertEquals(mapOf("误差" to "", "方式" to "固定解，树下", "高" to "", "描述" to "砂岩"), texts)
        // Told once: changed again, nothing more goes.
        texts["误差"] = "0.02"
        note.byHand(texts)
        assertEquals("0.02", texts["误差"])
    }

    @Test
    fun `a point there already loses what was said of its place when other coordinates are typed, and gets it back with its own`() {
        val original = mapOf("误差" to "0.03", "方式" to "固定解", "高" to "500.1")
        val texts = original.toMutableMap()
        val note = PositionNote(fields, original)
        // The phone's own position under a roof: no height.
        note.found(mapOf(PositionField.ERROR to "20", PositionField.SOURCE to "手机"), texts)
        assertEquals(mapOf("误差" to "20", "方式" to "手机", "高" to ""), texts)
        note.byHand(texts)
        assertEquals(mapOf("误差" to "", "方式" to "", "高" to ""), texts)
        note.byHand(texts, back = true)
        assertEquals(original, texts)
        // Opened, a digit of the longitude typed over and put back; then another place, with what the user says of it.
        note.byHand(texts)
        note.byHand(texts, back = true)
        assertEquals(original, texts)
        note.byHand(texts)
        texts["方式"] = "图上量的"
        note.byHand(texts)
        assertEquals(mapOf("误差" to "", "方式" to "图上量的", "高" to ""), texts)
        note.byHand(texts, back = true)
        assertEquals(mapOf("误差" to "0.03", "方式" to "图上量的", "高" to "500.1"), texts)
    }
}
