package org.geocrew.core.project

import org.geocrew.core.project.Shapes.Xy

/**
 * The places where PROJ's database says how Beijing 1954 lies to WGS 84
 * (EPSG:15918 to 15921, 15935 and 15936), each the box it is good for, in
 * degrees, and how many [metres] off it may still be. Everywhere else a
 * longitude and latitude on Beijing 1954 is taken for the same on WGS 84,
 * some tens of metres off: what lies across the edge of one of these is in
 * two pieces there, [LEAST_STEP] to [MOST_STEP] metres apart.
 */
enum class Beijing54(private val box: Shapes.Box, val metres: Int) {
    ORDOS(Shapes.Box(107.0, 35.0, 110.01, 39.0), 1),
    TARIM(Shapes.Box(77.45, 37.0, 88.0, 41.99), 1),
    BEIBU_GULF(Shapes.Box(107.15, 17.81, 110.17, 21.69), 10),
    PEARL_RIVER(Shapes.Box(110.13, 18.31, 116.76, 22.89), 15),
    YELLOW_SEA(Shapes.Box(119.23, 31.23, 125.06, 37.4), 15),
    ;

    /**
     * Where some features on Beijing 1954 lie: the [places] any of them is in,
     * and whether some of them, or a part of one, is in none ([outside]).
     */
    data class Lie(val places: Set<Beijing54>, val outside: Boolean) {
        /** Whether they are moved by different amounts on the way to WGS 84: a step runs through them. */
        val torn: Boolean get() = places.size + (if (outside) 1 else 0) > 1

        /** How far off they may be; null when that is not known. */
        val metres: Int? get() = if (outside || places.isEmpty()) null else places.maxOf { it.metres }

        operator fun plus(other: Lie) = Lie(places + other.places, outside || other.outside)
    }

    companion object {
        const val LEAST_STEP = 45
        const val MOST_STEP = 75

        /** Whether a CRS named [name] is on Beijing 1954, not on New Beijing. */
        fun on(name: String?): Boolean = Datums.rough(name) == "Beijing 1954"

        /** The place [at] (longitude, latitude) is in; null for none. */
        fun of(at: Xy): Beijing54? = entries.firstOrNull { it.box.contains(at) }

        /** Where [positions] (longitude, latitude) lie; null for none. */
        fun lie(positions: Iterable<Xy>): Lie? {
            val places = HashSet<Beijing54>()
            var outside = false
            var any = false
            for (p in positions) {
                any = true
                of(p)?.let(places::add) ?: run { outside = true }
            }
            return if (any) Lie(places, outside) else null
        }
    }
}
