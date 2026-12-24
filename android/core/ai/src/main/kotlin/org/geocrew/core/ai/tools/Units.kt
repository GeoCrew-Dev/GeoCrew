package org.geocrew.core.ai.tools

import java.math.BigDecimal
import java.math.MathContext

/** A unit: what it measures ([kind]), its [names] (the first is how it is said), and how many of the kind's own unit it is. */
class Unit(val kind: String, val names: List<String>, val size: BigDecimal)

/**
 * Turns a value from one unit into another of the same kind. The factors are the definitions: the international foot and
 * pound, 1 mu = 10000/15 square metres, the standard atmosphere. Temperatures have no common zero and go by their own rule.
 */
object Units {
    private val MC = MathContext.DECIMAL128
    private fun ratio(a: String, b: String) = a.toBigDecimal().divide(b.toBigDecimal(), MC)
    private fun kind(name: String, vararg units: Pair<String, BigDecimal>) = units.map { (names, size) -> Unit(name, names.split('|'), size) }
    private infix fun String.by(size: String) = this to size.toBigDecimal()

    val ALL: List<Unit> = kind(
        "length", "m|metre|meter|米|公尺" by "1", "km|kilometre|kilometer|千米|公里" by "1000", "dm|分米" by "0.1", "cm|centimetre|centimeter|厘米|公分" by "0.01",
        "mm|millimetre|millimeter|毫米" by "0.001", "um|µm|μm|micron|微米" by "0.000001", "ft|foot|feet|英尺" by "0.3048", "in|inch|inches|英寸" by "0.0254", "yd|yard|码" by "0.9144",
        "mi|mile|miles|英里" by "1609.344", "nmi|nautical mile|海里" by "1852", "里|市里" by "500", "丈" to ratio("10", "3"), "尺|市尺" to ratio("1", "3"),
    ) + kind(
        "area", "m²|m2|sq m|平方米|平米" by "1", "km²|km2|平方千米|平方公里" by "1000000", "ha|hectare|公顷" by "10000", "mu|亩|市亩" to ratio("10000", "15"),
        "cm²|cm2|平方厘米" by "0.0001", "acre|acres|英亩" by "4046.8564224", "sq ft|ft2|ft²|平方英尺" by "0.09290304", "sq mi|mi2|平方英里" by "2589988.110336",
    ) + kind(
        "volume", "m³|m3|立方米|方" by "1", "L|l|litre|liter|升" by "0.001", "mL|ml|毫升" by "0.000001", "cm³|cm3|cc|立方厘米" by "0.000001", "km³|km3|立方千米" by "1000000000",
        "万m³|万立方米|万方" by "10000", "ft³|ft3|立方英尺" by "0.028316846592", "ML|megalitre|megaliter|兆升" by "1000", "GL|gigalitre|gigaliter" by "1000000", "gal|US gallon|美制加仑" by "0.003785411784",
    ) + kind(
        "flow", "L/s|l/s|升每秒|升/秒" by "0.001", "m³/s|m3/s|立方米每秒|方每秒" by "1", "m³/h|m3/h|立方米每小时|方每小时" to ratio("1", "3600"), "m³/d|m3/d|立方米每天|方每天|t/d|吨每天" to ratio("1", "86400"),
        "L/min|l/min|升每分钟|升/分" to ratio("1", "60000"),
    ) + kind(
        "mass", "kg|kilogram|千克|公斤" by "1", "g|gram|克" by "0.001", "mg|毫克" by "0.000001", "t|tonne|吨" by "1000", "斤|市斤" by "0.5", "lb|pound|磅" by "0.45359237", "oz|ounce|盎司" by "0.028349523125",
    ) + kind(
        "content", "g/t|ppm|mg/kg|克每吨|克/吨" by "1", "ppb|µg/kg|ug/kg|十亿分之一" by "0.001", "%|percent|百分之一" by "10000", "‰|permil|千分之一" by "1000",
    ) + kind(
        "angle", "°|deg|degree|degrees|度" by "1", "′|arcmin|分" to ratio("1", "60"), "″|arcsec|角秒" to ratio("1", "3600"), "rad|radian|弧度" to 180.0.toBigDecimal().divide(Math.PI.toBigDecimal(), MC),
        "gon|grad|百分度" by "0.9", "密位" by "0.06",
    ) + kind(
        "pressure", "Pa|pa|帕" by "1", "hPa|hpa|百帕" by "100", "kPa|kpa|千帕" by "1000", "MPa|mpa|兆帕" by "1000000", "bar|巴" by "100000", "mbar|毫巴" by "100", "atm|标准大气压" by "101325",
        "mmHg|毫米汞柱" by "133.322387415", "psi" by "6894.757293168",
    ) + kind(
        "speed", "m/s|米每秒|米/秒" by "1", "km/h|kph|公里每小时|千米每小时" to ratio("1", "3.6"), "m/d|米每天|米/天" to ratio("1", "86400"), "cm/s|厘米每秒" by "0.01", "mph|英里每小时" by "0.44704", "kn|knot|节" to ratio("1852", "3600"),
    ) + kind(
        "time", "s|sec|second|seconds|秒" by "1", "min|minute|minutes|分钟" by "60", "h|hour|hours|小时" by "3600", "d|day|days|天|日" by "86400", "week|weeks|周|星期" by "604800",
    ) + kind("temperature", "°C|C|celsius|摄氏度" by "1", "°F|F|fahrenheit|华氏度" by "1", "K|kelvin|开尔文" by "1")

    /** The unit called [name], in Chinese or English; capitals count only where they tell two apart: mPa is not MPa, nor MG mg. */
    fun of(name: String): Unit? {
        val n = name.trim()
        return ALL.firstOrNull { n in it.names } ?: ALL.filter { u -> u.names.any { it.equals(n, ignoreCase = true) } }.distinct().singleOrNull()
            ?.takeUnless { u -> n.length > 1 && n[0] in "mM" && n.drop(1).lowercase() in PREFIXED && u.names[0].first() != n[0] }
    }

    // What milli and mega are both said of.
    private val PREFIXED = setOf("l", "pa", "g")

    fun convert(value: BigDecimal, from: String, to: String): BigDecimal {
        val a = of(from) ?: throw BadSum("no unit \"$from\" is known")
        val b = of(to) ?: throw BadSum("no unit \"$to\" is known")
        if (a.kind != b.kind) throw BadSum("$from measures ${a.kind}, $to ${b.kind}: one cannot be turned into the other")
        if (a.kind != "temperature") return value.multiply(a.size, MC).divide(b.size, MC)
        val celsius = when (a.names[0]) { "°F" -> value.subtract("32".toBigDecimal()).multiply(ratio("5", "9"), MC); "K" -> value.subtract("273.15".toBigDecimal()); else -> value }
        if (celsius < "-273.15".toBigDecimal()) throw BadSum("colder than absolute zero")
        return when (b.names[0]) { "°F" -> celsius.multiply("1.8".toBigDecimal()).add("32".toBigDecimal()); "K" -> celsius.add("273.15".toBigDecimal()); else -> celsius }
    }
}
