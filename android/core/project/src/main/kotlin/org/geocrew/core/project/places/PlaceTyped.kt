package org.geocrew.core.project.places

import kotlin.math.abs
import org.geocrew.core.project.Degrees

/** Longitude and latitude typed into one box, as people paste them: "110.08, 34.48", "34.48N 110.08E", "东经110°5′ 北纬34°29′". */
object PlaceTyped {
    // Between the two: a comma or the like, else where a hemisphere or its word begins the second, else a space.
    private val BETWEEN = listOf(Regex("[,，;；/]"), Regex("(?<=[0-9°′″'\"度分秒])\\s*(?=[东西南北])"), Regex("(?<=[EWNSewns东西南北经纬])\\s+"), Regex("\\s+"))

    /** The places [text] may mean, longitude first; none when it is no pair of coordinates, two when nothing tells which number is which. */
    fun read(text: String): List<Pair<Double, Double>> {
        val plain = text.trim().trim('(', ')', '（', '）', '[', ']').trim()
        for (between in BETWEEN) {
            val (a, b) = plain.split(between).map { it.trim() }.filter { it.isNotEmpty() }.takeIf { it.size == 2 } ?: continue
            val found = listOfNotNull(place(a, b), place(b, a))
            if (found.isEmpty()) continue
            // China, all of it, has longitudes that are no latitudes there: the other way round is somewhere else in the world.
            return found.distinct().let { all -> all.filter { (x, y) -> x in 73.0..136.0 && y in 3.0..54.0 }.ifEmpty { all } }
        }
        return emptyList()
    }

    /** Whether [text] is a pair of plane coordinates, as 36500123, 3378123: those need their coordinate system said. */
    fun plane(text: String): Boolean {
        val numbers = text.trim().trim('(', ')', '（', '）').split(Regex("[,，;；/\\s]+")).filter { it.isNotEmpty() }.map { it.trimStart('X', 'Y', 'x', 'y', '=').toDoubleOrNull() }
        return numbers.size == 2 && numbers.all { it != null && abs(it) >= 10_000 && abs(it) < 1e9 }
    }

    private fun place(longitude: String, latitude: String): Pair<Double, Double>? {
        val x = Degrees.parse(longitude, Degrees.Axis.LONGITUDE)?.takeIf { abs(it) <= 180 } ?: return null
        val y = Degrees.parse(latitude, Degrees.Axis.LATITUDE)?.takeIf { abs(it) <= 90 } ?: return null
        return x to y
    }
}
