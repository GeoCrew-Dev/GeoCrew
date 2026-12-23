package org.geocrew.core.project

import org.geocrew.core.project.Shapes.Xy

/**
 * The straight way on foot from where the phone is to a place (ADR 0015):
 * [metres] of it, setting off at [bearing] degrees clockwise from true north;
 * no bearing when there is no way left to go. [accuracy] is how far off the
 * phone's position may be, in metres, null when it does not say.
 */
data class WayTo(val metres: Double, val bearing: Double?, val accuracy: Double?) {
    enum class Stage {
        /** Still on the way. */
        AWAY,

        /** The place is within what the position may be off: which way it lies cannot be told. */
        NEAR,

        /** There, by a position good enough to say so. */
        HERE,
    }

    val stage: Stage
        get() {
            val off = accuracy ?: UNKNOWN
            return when {
                off <= GOOD && metres <= maxOf(off, REACHED) -> Stage.HERE
                metres <= off -> Stage.NEAR
                else -> Stage.AWAY
            }
        }

    /** Which of the eight winds the bearing is nearest to: 0 north, 1 northeast, clockwise to 7 northwest. */
    val wind: Int? get() = bearing?.let { Math.floorMod(Math.round(it / 45), 8L).toInt() }

    /** How far to turn clockwise, from 0 up to 360 degrees, to face the place when facing [heading] (from true north). */
    fun turn(heading: Double): Double? = bearing?.let { ((it - heading) % 360 + 360) % 360 }

    companion object {
        // Metres: a position this good can say one is there; one is there from this near; what is taken when the phone does not say.
        private const val GOOD = 15.0
        private const val REACHED = 5.0
        private const val UNKNOWN = 15.0

        /** The way from [from] to [to], both longitude and latitude. */
        fun of(from: Xy, to: Xy, accuracy: Double?): WayTo =
            WayTo(Geodesic.distance(from, to), Geodesic.azimuth(from, to), accuracy?.takeIf { it.isFinite() && it > 0 })
    }
}
