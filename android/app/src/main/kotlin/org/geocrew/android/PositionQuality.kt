package org.geocrew.android

import android.content.Context
import android.location.Location
import java.math.BigDecimal
import java.math.RoundingMode
import org.geocrew.core.project.Geodesic
import org.geocrew.core.project.PositionField
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.project.gnss.Reading
import org.geocrew.core.project.gnss.Solution

/** Added as one like an attitude: the fields for how each point was found ([PositionField]). */
const val POSITION = "position"

/** Whether this position is good enough for a point to be kept finer than the usual seventh decimal of a degree, a centimetre. */
internal val Fix.fine: Boolean get() = accuracy != null && accuracy < 0.5f

/** Whether ([longitude], [latitude]) is where this fix was, and not a place the map has been moved to since. */
internal fun Fix.at(longitude: Double, latitude: Double): Boolean = Geodesic.distance(Xy(longitude, latitude), Xy(this.longitude, this.latitude)) < SAME_PLACE_M

/** What the fields of a point put at [fix] say; without what is not known of it. */
internal fun positionValues(context: Context, fix: Fix): Map<PositionField, String> = listOfNotNull(
    fix.accuracy?.let { PositionField.ERROR to rounded(it.toDouble(), if (it < 1f) 3 else 1) },
    PositionField.SOURCE to sourceWords(context, fix),
    fix.height?.let { PositionField.HEIGHT to rounded(it, if (fix.receiver) 3 else 1) },
).toMap()

/** What found [fix], in the app's language: the phone, or the receiver's solution, and of how many readings it is the mean. */
internal fun sourceWords(context: Context, fix: Fix): String {
    val by = context.getString(
        when {
            !fix.receiver -> R.string.position_by_phone
            fix.solution == Solution.FIXED -> R.string.position_by_fixed
            fix.solution == Solution.FLOAT -> R.string.position_by_float
            fix.solution == Solution.DIFFERENTIAL -> R.string.position_by_differential
            fix.solution == Solution.SINGLE -> R.string.position_by_single
            else -> R.string.position_by_receiver
        },
    )
    val mean = fix.average ?: return by
    val error = mean.error ?: return by
    return context.getString(R.string.position_by_average, by, mean.used, fineText(error.toFloat()))
}

/** The solution of a receiver's position; null for one of the phone's own. */
internal val Location.solution: Solution? get() = extras?.getString(Receiver.SOLUTION)?.let { name -> Solution.entries.firstOrNull { it.name == name } }

/** This position as one of many on a spot. */
internal fun Location.toReading() = Reading(longitude, latitude, if (hasAltitude()) altitude else null, if (hasAccuracy()) accuracy.toDouble() else null, solution)

// The map gives back where it was sent to within a hair.
private const val SAME_PLACE_M = 0.005

private fun rounded(x: Double, places: Int): String = BigDecimal.valueOf(x).setScale(places, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
