package org.geocrew.android

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.geocrew.core.project.TableLook
import org.geocrew.core.project.TableSort

class TableGridTest {
    private val names = listOf("fid", "点名", "岩性", "深度")
    private val natural = listOf(88.dp, 100.dp, 120.dp, 90.dp)

    @Test
    fun pinnedColumnsComeFirstAndHiddenOnesNotAtAll() {
        val look = TableLook(pinned = listOf("岩性"), hidden = setOf("fid"), widths = mapOf("深度" to 200), sorts = listOf(TableSort("删了"), TableSort("深度", false), TableSort("点名")))
        val shown = gridColumns(names, natural, look, 300.dp)
        assertEquals(listOf(2, 1, 3), shown.map { it.place })
        assertEquals(listOf(120.dp, 100.dp, 200.dp), shown.map { it.width })
        assertEquals(listOf(0, 2, 1), shown.map { it.turn }, "a column that is gone takes no turn")
        assertEquals(listOf(true, true, false), shown.map { it.ascending })
    }

    @Test
    fun aNarrowTableFillsThePage() {
        assertEquals(500.dp, gridColumns(names, natural, TableLook(), 500.dp).fold(0.dp) { sum, c -> sum + c.width })
        assertEquals(90.dp, gridColumns(names, natural, TableLook(), 300.dp).last().width)
    }

    @Test
    fun pinnedColumnsLeaveRoomForTheOthers() {
        assertEquals(50f, pinnedShift(50, pinned = 100f, most = 240f))
        // 300 of them, 240 at most: the first 60 go out of sight like any other.
        assertEquals(0f, pinnedShift(40, pinned = 300f, most = 240f))
        assertEquals(40f, pinnedShift(100, pinned = 300f, most = 240f))
    }

    @Test
    fun aReplacementAsksForWhatIsNotChosen() {
        val form = ReplaceForm("点", field = "", shown = listOf(1, 2), picked = emptyList(), filtered = false)
        assertNull(form.of, "all or those found: not chosen for the user")
        form.find = "灰岩"
        form.of = ReplaceOf.SHOWN
        assertNull(form.asked, "no column")
        form.field = "岩性"
        assertEquals("""{"layer":"点","field":"岩性","find":"灰岩","with":"","fids":[1,2]}""", form.asked.toString())
        form.with = "灰岩"
        assertNull(form.asked, "nothing would change")
        form.with = "白云岩"
        form.of = ReplaceOf.ALL
        assertEquals("""{"layer":"点","field":"岩性","find":"灰岩","with":"白云岩"}""", form.asked.toString())
        // Rows picked are what it is for; those a layer's filter hides are never touched.
        val picked = ReplaceForm("点", field = "岩性", shown = null, picked = listOf(7), filtered = true)
        picked.find = "a"
        assertEquals(ReplaceOf.PICKED, picked.of)
        assertNotNull(picked.asked?.get("fids"))
        picked.of = ReplaceOf.ALL
        assertEquals("filtered", picked.asked?.get("of").toString().trim('"'))
    }
}
