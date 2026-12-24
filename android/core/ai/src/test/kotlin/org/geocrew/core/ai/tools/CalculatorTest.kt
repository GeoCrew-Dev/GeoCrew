package org.geocrew.core.ai.tools

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CalculatorTest {
    // Worked out by hand.
    @Test
    fun worksOutSums() {
        val sums = mapOf(
            "0.1 + 0.2" to "0.3", "1 + 2 * 3" to "7", "(1 + 2) * 3" to "9", "10 - 4 - 3" to "3", "2^3^2" to "512", "-2^2" to "-4", "2 ^ -1" to "0.5", "2**10" to "1024", "mod(7, 3)" to "1", "120*15%+8" to "26", "100-20%+3" to "102.8", "15%+2" to "2.15", "1000*(1+5%)" to "1050", "-5%" to "-0.05", "１０％" to "0.1", "azimuth(1, 1)" to "45", "azimuth(-1, 0)" to "270", "azimuth(0, -5)" to "180",
            "1,234.5 × 2" to "2469", "１２ ÷ ５" to "2.4", "（3＋4）*2" to "14", "1/3" to "0.333333333333", "1e3 + .5" to "1000.5", "max(3, 9, 4) - min(3, 2)" to "7", "avg(1, 2, 6)" to "3",
            "max(100,200)" to "200", "sum(1,200, 3)" to "204", "1,200 + max(1,300)" to "1500", "sqrt(2)^2" to "2", "sin(30)" to "0.5", "cos(60) + tan(45)" to "1.5", "sin(180)" to "0", "asin(0.5)" to "30", "atan2(1, -1)" to "135",
            "round(2.345, 2)" to "2.35", "round(2.5)" to "3", "floor(-1.5)" to "-2", "2 * π" to "6.28318530718", "4^0.5" to "2", "120 * sin(35)" to "68.8291723621",
        )
        for ((sum, is_) in sums) assertEquals(is_, Calculator.work(sum), sum)
    }

    @Test
    fun saysWhyThereIsNoAnswer() {
        for (sum in listOf("", "1 +", "1 / 0", "7 % 3", "50%(2+3)", "mod(5, 0)", "azimuth(0, 0)", "0^-1", "(1 + 2", "1 2", "2 apples", "frob(2)", "sqrt(-1)", "tan(90)", "ln(0)", "asin(2)", "sqrt 4", "sqrt(1, 2)", "1..2", ".", "1,23", "9^9^9^9", "(".repeat(400) + "1", "-".repeat(400) + "1", "1".repeat(600))) {
            assertFailsWith<BadSum>(sum) { Calculator.work(sum) }
        }
        assertTrue("division by zero" in assertFailsWith<BadSum> { Calculator.work("3/(2-2)") }.message!!)
    }

    @Test
    fun turnsUnitsIntoOthers() {
        fun of(v: String, from: String, to: String) = Calculator.shown(Units.convert(v.toBigDecimal(), from, to))
        assertEquals("3.048", of("10", "英尺", "米"))
        assertEquals("15", of("1", "公顷", "亩"))
        assertEquals("666.666666667", of("1", "亩", "m2"))
        assertEquals("172.8", of("2", "L/s", "m³/d"))
        assertEquals("98.6", of("37", "℃".let { "°C" }, "F"))
        assertEquals("-40", of("-40", "华氏度", "摄氏度"))
        assertEquals("0.5", of("500", "ppb", "g/t"))
        assertEquals("180", Calculator.shown(Units.convert(Calculator.value("pi"), "rad", "度")))
        for ((from, to) in listOf("米" to "公斤", "furlong" to "m", "m" to "")) assertFailsWith<BadSum> { of("1", from, to) }
        assertEquals("5000", of("5", "ML", "m³"))
        assertEquals("1000", of("1", "KM", "M"))
        // Milli or mega: not guessed.
        for (u in listOf("mPa", "MG", "Mg")) assertNull(Units.of(u), u)
        assertFailsWith<BadSum> { of("-300", "°C", "K") }
    }

    @Test
    fun noNameMeansTwoUnits() {
        val twice = Units.ALL.flatMap { it.names }.groupBy { it }.filter { it.value.size > 1 }.keys
        assertEquals(emptySet(), twice)
    }
}
