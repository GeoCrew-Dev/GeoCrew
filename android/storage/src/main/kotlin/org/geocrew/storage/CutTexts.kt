package org.geocrew.storage

import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.geology.CutAttitude
import org.geocrew.core.geology.CutBoundary
import org.geocrew.core.geology.CutLine
import org.geocrew.core.geology.CutProblem
import org.geocrew.core.geology.CutSection
import org.geocrew.core.geology.CutUnit
import org.geocrew.core.geology.CutWords
import org.geocrew.core.project.Planes
import org.geocrew.core.project.Shapes.Xy

/** Something said under a section cut from the map; [wrong] when part of it cannot be relied on. */
class CutNote(val text: String, val wrong: Boolean)

/** The words a section cut from the map is drawn with, and what is said under it, on its page and in its files alike, Chinese or English. */
object CutTexts {
    fun words(zh: Boolean): CutWords =
        if (zh) CutWords("高程（米）", "水平", "垂直", "剖面方向", "A" to "A′", SectionTexts::attitude) else CutWords("Height (m)", "Across", "Up", "Going", "A" to "A′", SectionTexts::attitude)

    fun title(name: String, zh: Boolean): String = "$name ${if (zh) "图切剖面" else "section"}"

    private fun metres(v: Double) = if (v >= 100) "%.0f".format(Locale.ROOT, v) else "%.1f".format(Locale.ROOT, v)

    // The stretches of one kind, the first few by where they are.
    private fun where(problems: List<CutProblem>, kind: CutProblem.Kind, zh: Boolean): String? {
        val of = problems.filter { it.kind == kind }
        if (of.isEmpty()) return null
        val named = of.take(3).joinToString(if (zh) "、" else ", ") { "${metres(it.from)}–${metres(it.to)}" }
        return if (zh) "$named 米" + (if (of.size > 3) " 等 ${of.size} 处" else "") else "$named m" + if (of.size > 3) " and ${of.size - 3} more" else ""
    }

    fun notes(made: CutMade, high: Int, zh: Boolean): List<CutNote> = buildList {
        fun say(wrong: Boolean, chinese: String, english: String) { add(CutNote(if (zh) chinese else english, wrong)) }
        val s = made.section
        where(s.problems, CutProblem.Kind.NO_HEIGHT, zh)?.let { say(true, "$it 没有高程，这几段没有画", "No height at $it: nothing is drawn there") }
        where(s.problems, CutProblem.Kind.TWO_UNITS, zh)?.let {
            val under = s.problems.flatMap { q -> q.hidden }.distinct().take(3).map { n -> n.ifEmpty { "?" } }
            say(true, "$it 有几块地层面叠在一起，画的是小的那块，下面的${under.joinToString("、")}没画", "Units lie over each other at $it: the smaller is drawn, ${under.joinToString(", ")} under it is not")
        }
        where(s.problems, CutProblem.Kind.NO_UNIT, zh)?.let { say(false, "$it 没有地层面，空着", "No unit at $it: left blank") }
        if (s.units.isNotEmpty()) {
            if (s.attitudes.isEmpty()) say(false, "没有可用的产状，地层分界不往下画", "No attitude to go by: the lines between units are not drawn down")
            else say(false, "向下的虚线按剖面上最近的产状画，是推测的", "Dashed lines run down as the nearest attitude on the section does; they are inferred")
        }
        if (high > 1) say(false, "高度放大了 $high 倍，图上的坡和倾角都比真的陡，写的产状是量的数", "Heights are $high times too large, so slopes and dips look steeper than they are; the attitudes written are as measured")
        if (made.far > 0) say(false, "${made.far} 个产状沿走向到剖面线超过 ${metres(made.reach)} 米，或者走向碰不到剖面线，没有用", "${made.far} attitudes are left out: along their strike the line is more than ${metres(made.reach)} m away, or never met")
        if (made.none > 0) say(false, "${made.none} 个点没有填产状，或者填得不对，没有用", "${made.none} points have no attitude, or one that cannot be: left out")
    }
}

/** A [CutMade] as JSON, for the assistant and for the page that draws it. */
object CutNumbers {
    /** The numbers of [made], rounded; [whole] adds the line, the ground and the planes, all in full, for [read] to have it again. */
    fun of(made: CutMade, whole: Boolean = false): JsonObject = buildJsonObject {
        fun n(v: Double) = if (whole) v else Math.round(v * 100) / 100.0
        fun JsonObjectBuilder.plane(p: Planes.Plane) {
            if (!whole) return
            put("dip", p.dip)
            p.dipDirection?.let { put("dip_direction", it) }
        }
        val s = made.section
        put("length", n(s.line.length))
        put("azimuth", n(s.line.azimuth(0.0)))
        val known = s.ground.mapNotNull { it.second }
        put("lowest", known.minOrNull()?.let { JsonPrimitive(n(it)) } ?: JsonNull)
        put("highest", known.maxOrNull()?.let { JsonPrimitive(n(it)) } ?: JsonNull)
        putJsonArray("units") { for (u in s.units) addJsonObject { put("fid", u.id); put("name", u.name); if (u.rock != u.name) put("rock", u.rock); put("from", n(u.from)); put("to", n(u.to)) } }
        putJsonArray("faults") {
            for (b in s.boundaries) addJsonObject {
                put("fid", b.id)
                put("name", b.name)
                put("at", n(b.at))
                s.height(b.at)?.let { put("height", n(it)) }
                b.plane?.let { put("apparent_dip", n(Planes.apparentDip(it, s.line.azimuth(b.at)).first)); plane(it) }
            }
        }
        putJsonArray("attitudes") {
            for (a in s.attitudes) addJsonObject {
                put("fid", a.id)
                put("at", n(a.at))
                put("away", n(a.away))
                val (dip, way) = Planes.apparentDip(a.plane, s.line.azimuth(a.at))
                put("apparent_dip", n(dip))
                way?.let { put("towards", n(it)) }
                plane(a.plane)
            }
        }
        put("reach", n(made.reach))
        put("too_far", made.far)
        put("no_plane", made.none)
        putJsonArray("problems") { for (q in s.problems) addJsonObject { put("what", q.kind.name.lowercase()); put("from", n(q.from)); put("to", n(q.to)); if (q.hidden.isNotEmpty()) putJsonArray("hidden") { q.hidden.forEach { add(it) } } } }
        if (whole) {
            putJsonArray("line") { for (p in s.line.points) addJsonArray { add(p.x); add(p.y) } }
            putJsonArray("ground") { for ((at, h) in s.ground) addJsonArray { add(at); add(h) } }
        }
    }

    /** The section [of] wrote whole; null for anything else. */
    fun read(o: JsonObject): CutMade? {
        fun JsonObject.number(key: String) = (this[key] as? JsonPrimitive)?.doubleOrNull
        fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
        fun JsonObject.id() = (this["fid"] as? JsonPrimitive)?.longOrNull ?: 0
        fun rows(key: String) = (o[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        fun pairs(key: String) = (o[key] as? JsonArray)?.map { p -> (p as JsonArray).map { (it as? JsonPrimitive)?.doubleOrNull } }
        fun JsonObject.plane() = number("dip")?.let { Planes.Plane(number("dip_direction"), it) }
        val line = CutLine((pairs("line") ?: return null).map { (x, y) -> Xy(x ?: return null, y ?: return null) })
        val ground = (pairs("ground") ?: return null).map { (at, h) -> (at ?: return null) to h }
        val units = rows("units").map { u -> CutUnit(u.text("name").orEmpty(), u.text("rock") ?: u.text("name").orEmpty(), u.number("from") ?: return null, u.number("to") ?: return null, u.id()) }
        val faults = rows("faults").map { b -> CutBoundary(b.text("name").orEmpty(), b.number("at") ?: return null, b.plane(), b.id()) }
        val attitudes = rows("attitudes").map { a -> CutAttitude(a.number("at") ?: return null, a.number("away") ?: 0.0, a.plane() ?: return null, a.id()) }
        val problems = rows("problems").mapNotNull { q -> CutProblem.Kind.entries.firstOrNull { it.name.lowercase() == q.text("what") }?.let { CutProblem(it, q.number("from") ?: 0.0, q.number("to") ?: 0.0, (q["hidden"] as? JsonArray).orEmpty().mapNotNull { h -> (h as? JsonPrimitive)?.contentOrNull }) } }
        return CutMade(CutSection.again(line, ground, units, faults, attitudes, problems), (o.number("too_far") ?: 0.0).toInt(), (o.number("no_plane") ?: 0.0).toInt(), o.number("reach") ?: 0.0)
    }
}
