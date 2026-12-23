package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.geocrew.core.project.Shapes.Xy

class GridTest {
    @Test
    fun cellsCoverTheBoxFromItsLowerLeftRowOneAtTheTop() {
        // 25 by 10 m in 10 m cells: three columns (the last reaching 5 m past) and one row.
        val box = Shapes.Box(500000.5, 3300000.25, 500025.5, 3300010.25)
        val cells = Grid.cells(box, 10.0)!!
        assertEquals(3, cells.size)
        assertEquals(listOf(1 to 1, 1 to 2, 1 to 3), cells.map { it.row to it.column })
        assertEquals(Xy(500020.5, 3300000.25), cells[2].ring[0])
        assertEquals(Xy(500030.5, 3300010.25), cells[2].ring[2])
        // 20 m high in 10 m cells: row 1 is the upper one.
        val tall = Grid.cells(Shapes.Box(0.0, 0.0, 10.0, 20.0), 10.0)!!
        assertEquals(10.0, tall.first { it.row == 1 }.ring[0].y)
        assertEquals(0.0, tall.first { it.row == 2 }.ring[0].y)
        // A box as wide as three cells but for a millionth of a metre, as one out of another CRS is: no fourth column for it; a centimetre is one more.
        assertEquals(3, Grid.cells(Shapes.Box(0.0, 0.0, 300.000001, 100.0000004), 100.0)!!.size)
        assertEquals(4, Grid.cells(Shapes.Box(0.0, 0.0, 300.01, 100.0), 100.0)!!.size)
        // A box of no size still gets one cell.
        assertEquals(1, Grid.cells(Shapes.Box(5.0, 5.0, 5.0, 5.0), 1.0)!!.size)
        // 1 km by 1 km in 1 m cells is a million: refused.
        assertNull(Grid.cells(Shapes.Box(0.0, 0.0, 1000.0, 1000.0), 1.0))
        assertEquals(Long.MAX_VALUE, Grid.count(Shapes.Box(0.0, 0.0, 1e12, 1.0), 1.0))
    }
}
