package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PixelRunsTest {
    private fun PixelRuns.all(): List<List<Int>> =
        squares.flatMap { s -> buildList { s.forEach { owner, line, from, to -> add(listOf(owner, line, from, to)) } } }

    @Test
    fun aRunIsCutWhereSquaresMeetAndNoSquareHoldsPixelsOfAnother() {
        val runs = PixelRuns()
        runs.add(7, 999, 998, 2001) // over three squares
        runs.add(8, 1000, 1000, 1000) // the square below the second
        runs.add(9, 5, 3, 2) // nothing
        assertEquals(1004L + 1, runs.size)
        assertEquals(
            listOf(listOf(7, 999, 998, 999), listOf(7, 999, 1000, 1999), listOf(7, 999, 2000, 2001), listOf(8, 1000, 1000, 1000)),
            runs.all(),
        )
        for (s in runs.squares) {
            assertTrue(s.right / PixelRuns.SIDE == s.left / PixelRuns.SIDE && s.bottom / PixelRuns.SIDE == s.top / PixelRuns.SIDE)
        }
        assertEquals(listOf(2L, 1000L, 2L, 1L), runs.squares.map { it.size })
    }

    @Test
    fun manyRunsComeBackAsTheyWentIn() {
        // Untidy: the same pixels for two owners, one column wide, lines out of order, far apart.
        val runs = PixelRuns()
        val put = (0 until 500).map { i -> listOf(i % 3, (i * 7919) % 997, (i * 31) % 400, (i * 31) % 400 + i % 5) }
        for ((owner, line, from, to) in put) runs.add(owner, line, from, to)
        assertEquals(put, runs.all())
        assertEquals(put.sumOf { it[3] - it[2] + 1 }.toLong(), runs.size)
        val s = runs.squares.single()
        assertEquals(listOf(put.minOf { it[2] }, put.maxOf { it[3] }, put.minOf { it[1] }, put.maxOf { it[1] }), listOf(s.left, s.right, s.top, s.bottom))
    }

    @Test
    fun aFewPixelsFarApartAreReadOneByOneAndManyTogetherAsABlock() {
        val few = PixelRuns()
        for (i in 0 until 10) few.add(i, i * 90, i * 100, i * 100)
        assertFalse(few.squares.single().asBlock, "ten pixels over 900 by 800")
        val many = PixelRuns()
        for (l in 0 until 50) many.add(0, l, 0, 49)
        assertTrue(many.squares.single().asBlock, "a full block of 50 by 50")
        val one = PixelRuns()
        one.add(0, 3, 3, 3)
        assertFalse(one.squares.single().asBlock, "one pixel")
    }
}
