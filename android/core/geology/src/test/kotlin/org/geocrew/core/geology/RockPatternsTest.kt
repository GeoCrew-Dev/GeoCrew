package org.geocrew.core.geology

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.project.Shapes.Xy

class RockPatternsTest {
    @Test
    fun aRockIsKnownByWhatItIsNotByWhatItIsLike() {
        val expected = mapOf(
            "砂岩" to "sandstone", "灰色中层状细粒石英砂岩" to "fine-sandstone", "粉砂岩" to "siltstone", "砂质泥岩" to "mudstone", "泥质灰岩" to "limestone", "泥灰岩" to "marl",
            "灰岩夹页岩" to "limestone", "薄层页岩，局部夹灰岩透镜体" to "shale", "砾岩" to "conglomerate", "断层角砾岩" to "breccia", "花岗片麻岩" to "gneiss", "黑云母二长花岗岩" to "granite",
            "粉质黏土" to "clay", "粉砂" to "sand", "第四系覆盖" to "covered", "大理岩化灰岩" to "limestone", "煤" to "coal", "硅质页岩" to "chert", "变质砂岩" to "quartzite",
            "Grey sandstone with shale" to "sandstone", "Sandy limestones" to "limestone", "SILTSTONE" to "siltstone", "limestone breccia" to "breccia", "clay" to "clay",
            "砂岩、泥岩" to "sandstone", "砂岩/泥岩" to "sandstone", "砂岩，泥岩" to "sandstone", "花岗岩风化残积土" to "covered", "粉煤灰" to "fill", "煤矸石" to "fill", "水泥砂浆" to "fill",
            "砂岩与泥岩互层" to "sandstone", "Coarse-grained sandstone" to "coarse-sandstone",
        )
        for ((said, id) in expected) assertEquals(id, RockPatterns.of(said)?.id, said)
        for (said in listOf(null, "", "  ", "D2x", "未定", "claymore", "灰色", "???")) assertNull(RockPatterns.of(said), "$said")
    }

    @Test
    fun eachPatternIsItsOwnAndSaysItsNameInBothLanguages() {
        assertEquals(RockPatterns.ALL.size, RockPatterns.ALL.map { it.id }.toSet().size)
        assertEquals(RockPatterns.ALL.size, RockPatterns.ALL.map { it.name(true) }.toSet().size)
        for (p in RockPatterns.ALL) {
            assertTrue(p.strokes.isNotEmpty() && p.width in 1.0..8.0 && p.height in 0.5..8.0, p.id)
            if (p.id != "evaporite" && p.id != "peat") assertEquals(p.id, RockPatterns.of(p.name(false))?.id, p.name(false))
        }
        for (zh in listOf("砾岩", "白云岩", "玄武岩", "黄土", "填土")) assertEquals(zh, RockPatterns.of(zh)!!.name(true))
    }

    // A paper that keeps which hundredths of a mm of a line of the drawing were inked.
    private class Hits : FigurePaper {
        val lines = ArrayList<List<Xy>>()
        var clipped = 0
        override fun circle(centre: Xy, radius: Double, fill: Int?, rim: Int?, width: Double) { lines += listOf(centre) }
        override fun inside(rings: List<List<Xy>>, draw: () -> Unit) { clipped++; draw() }
        override fun area(rings: List<List<Xy>>, color: Int) { lines += rings }
        override fun line(points: List<Xy>, width: Double, color: Int, dashes: List<Double>) { lines += points }
        override fun text(text: String, at: Xy, size: Double, color: Int, bold: Boolean, turn: Double, halo: Int?) = Unit
        override fun width(text: String, size: Double, bold: Boolean) = 0.0
        override fun within(box: org.geocrew.core.project.Shapes.Box, draw: () -> Unit) = draw()
    }

    @Test
    fun tilesFillTheWholeShapeFromTheSamePlaceWhateverTheShape() {
        val bricks = assertNotNull(RockPatterns.byId("limestone"))
        val square = listOf(Xy(-3.0, 2.0), Xy(9.0, 2.0), Xy(9.0, 11.0), Xy(-3.0, 11.0))
        val one = Hits().also { it.fill(listOf(square), bricks, 0) }
        assertEquals(1, one.clipped)
        // A bed joint every 1.5 mm from top to bottom, over the whole width.
        for (y in listOf(3.0, 4.5, 6.0, 7.5, 9.0, 10.5)) {
            val joints = one.lines.filter { l -> l.size == 2 && l.all { Math.abs(it.y - y) < 1e-9 } }
            assertTrue(joints.minOf { it.first().x } <= -3.0 && joints.maxOf { it.last().x } >= 9.0, "$y")
        }
        // Next to it, the joints run on: tiles are laid from one place for all.
        val beside = Hits().also { it.fill(listOf(square.map { p -> Xy(p.x + 12, p.y + 0.7) }), bricks, 0) }
        assertTrue(beside.lines.any { l -> l.size == 2 && l.all { it.y == 4.5 } })
        // Nothing to fill is nothing drawn.
        assertEquals(0, Hits().also { it.fill(emptyList(), bricks, 0); it.fill(listOf(listOf(Xy(0.0, 0.0), Xy(1.0, 1.0))), bricks, 0) }.lines.size)
    }

    @Test
    fun aTileHasWhatComesInFromItsNeighbours() {
        // A dash of mudstone from 2.4 to 4.4 in a tile 4 wide comes in again from -1.6 to 0.4.
        val whole = RockPatterns.byId("mudstone")!!.whole.filterIsInstance<Stroke.Line>().map { it.points.first().x to it.points.last().x }
        assertTrue(whole.any { Math.abs(it.first + 1.6) < 1e-9 && Math.abs(it.second - 0.4) < 1e-9 }, "$whole")
        assertEquals(3, whole.size)
    }
}
