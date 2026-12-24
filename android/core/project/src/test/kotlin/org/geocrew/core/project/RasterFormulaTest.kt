package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RasterFormulaTest {
    private fun of(text: String, vararg values: Double) = RasterFormula(text).at(values)

    // Each worked out by hand.
    @Test
    fun `sums go as on paper`() {
        assertEquals(7.0, of("1 + 2 * 3"))
        assertEquals(9.0, of("(1 + 2) * 3"))
        assertEquals(-4.0, of("-2 ^ 2"))
        assertEquals(512.0, of("2 ^ 3 ^ 2"), "from the right")
        assertEquals(0.25, of("2^-2"))
        assertEquals(2.0, of("10 - 5 - 3"), "from the left")
        assertEquals(30.48, of("a*0.3048", 100.0), 1e-9)
        assertEquals(1.0, of("7 % 3"))
        assertEquals(1500.0, of("1.5e3"))
        assertEquals(0.5, of(".5"))
    }

    @Test
    fun `rasters are told apart and only those named are asked for`() {
        assertEquals(12.5, of("A - B", 20.0, 7.5))
        assertEquals(setOf(0, 2), RasterFormula("c / A").rasters)
        assertEquals(emptySet(), RasterFormula("1").rasters)
    }

    @Test
    fun `conditions are 1 and 0`() {
        assertEquals(1.0, of("if(A > 30, 1, 0)", 30.5))
        assertEquals(0.0, of("if(A > 30, 1, 0)", 30.0))
        assertEquals(1.0, of("A >= 10 and A < 20", 10.0))
        assertEquals(0.0, of("A >= 10 and A < 20", 20.0))
        assertEquals(1.0, of("not A = 3 or B <> 2", 3.0, 1.0))
        assertEquals(3.0, of("(A > 1) + (A > 2) + (A > 3)", 4.0))
    }

    @Test
    fun `functions with angles in degrees`() {
        assertEquals(0.5, of("sin(30)"), 1e-12)
        assertEquals(45.0, of("atan(1)"), 1e-12)
        assertEquals(2.0, of("min(A, 2, 5)", 3.0))
        assertEquals(5.0, of("max(A, 2, 5)", 3.0))
        assertEquals(-3.0, of("round(A)", -2.5))
        assertEquals(1.24, of("round(1.235, 2)"), 1e-12)
        assertEquals(3.0, of("log10(1000)"), 1e-12)
        assertEquals(1500.0, of("floor(A / 100) * 100", 1599.9))
    }

    @Test
    fun `no data stays no data unless asked about`() {
        val none = Double.NaN
        assertTrue(of("A + 1", none).isNaN())
        assertTrue(of("if(A > 1, 5, 6)", none).isNaN())
        assertTrue(of("min(A, 2)", none).isNaN())
        assertTrue(of("A > 1 or 1", none).isNaN())
        assertEquals(0.0, of("fill(A, 0)", none))
        assertEquals(7.0, of("if(nodata(A), B, A)", none, 7.0))
        assertTrue(of("1 / A", 0.0).isNaN(), "nothing divided by")
        assertTrue(of("sqrt(A)", -1.0).isNaN())
    }

    @Test
    fun `full width signs from a Chinese keyboard count`() {
        assertEquals(4.0, of("（Ａ＋１）×２", 1.0))
        assertEquals(1.0, of("if（A≥3，1，0）", 3.0))
        assertEquals(2.0, of("A ÷ 2 − 1", 6.0))
    }

    @Test
    fun `what cannot be read says where`() {
        fun bad(text: String) = assertFailsWith<RasterFormula.Bad>(text) { RasterFormula(text) }.let { it.why to it.what }
        assertEquals(RasterFormula.Why.EMPTY to "", bad("  "))
        assertEquals(RasterFormula.Why.UNKNOWN_NAME to "高程", bad("高程 * 2"))
        assertEquals(RasterFormula.Why.UNKNOWN_NAME to "D", bad("A - D"))
        assertEquals(RasterFormula.Why.UNKNOWN_NAME to "avg", bad("avg(A)"))
        assertEquals(RasterFormula.Why.UNEXPECTED to "", bad("(A + 1"))
        assertEquals(RasterFormula.Why.UNEXPECTED to ")", bad("A + 1)"))
        assertEquals(RasterFormula.Why.UNEXPECTED to "2", bad("A 2"))
        assertEquals(RasterFormula.Why.UNEXPECTED to "", bad("A +"))
        assertEquals(RasterFormula.Why.UNEXPECTED to "#", bad("#A"))
        assertEquals(RasterFormula.Why.ARGUMENTS to "if", bad("if(A > 1, 2)"))
    }
}
