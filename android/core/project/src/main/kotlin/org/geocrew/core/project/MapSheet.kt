package org.geocrew.core.project

import kotlin.math.ceil
import kotlin.math.floor
import org.geocrew.core.project.Shapes.Box
import org.geocrew.core.project.Shapes.Xy

/** The sizes of paper a map is laid out on, by their [short] and [long] side in millimetres. */
enum class SheetSize(val short: Double, val long: Double) { A4(210.0, 297.0), A3(297.0, 420.0) }

/**
 * A map laid out on a sheet of [size] at a scale (ADR 0006's map for paper): the
 * ground, in metres of a projected CRS, round [centre] at 1:[scale] in a frame,
 * with room round it for the title, the grid's figures and the legend, and with
 * [block] for a title block under them. What is
 * on the sheet is in millimetres from its top left corner, y downwards.
 */
class MapSheet(val landscape: Boolean, val scale: Int, val centre: Xy, val size: SheetSize = SheetSize.A4, val block: Boolean = false) {
    val width: Double = if (landscape) size.long else size.short
    val height: Double = if (landscape) size.short else size.long

    /** The frame the ground is drawn in. */
    val frame = Box(SIDE, TOP, width - SIDE, height - BOTTOM - if (block) BLOCK else 0.0)

    /** The same sheet of other ground, round [centre]. */
    fun at(centre: Xy): MapSheet = MapSheet(landscape, scale, centre, size, block)

    /** How many sheets like this one it takes to cover [view]: columns and rows. */
    fun gridOver(view: Box): Pair<Int, Int> {
        fun of(wide: Double, one: Double) = ceil(wide / one * (1 - 1e-9)).coerceIn(1.0, 1e6).toInt()
        return of(view.maxX - view.minX, ground.maxX - ground.minX) to of(view.maxY - view.minY, ground.maxY - ground.minY)
    }

    /** Sheets like this one side by side that cover [view], its middle in theirs: from the north-west along each row. */
    fun over(view: Box): List<MapSheet> {
        val (columns, rows) = gridOver(view)
        val (wide, high) = ground.maxX - ground.minX to ground.maxY - ground.minY
        val middle = Xy((view.minX + view.maxX) / 2, (view.minY + view.maxY) / 2)
        return (0 until rows).flatMap { r -> (0 until columns).map { c -> at(Xy(middle.x + (c - (columns - 1) / 2.0) * wide, middle.y - (r - (rows - 1) / 2.0) * high)) } }
    }

    /** The ground in the frame, in metres. */
    val ground: Box = ((frame.maxX - frame.minX) * scale / 2000 to (frame.maxY - frame.minY) * scale / 2000).let { (w, h) ->
        Box(centre.x - w, centre.y - h, centre.x + w, centre.y + h)
    }

    /** Where on the sheet a place on the ground comes. */
    fun place(p: Xy): Xy = Xy(frame.minX + (p.x - ground.minX) * 1000 / scale, frame.maxY - (p.y - ground.minY) * 1000 / scale)

    /** The grid's metres between two lines: round, and [GRID_APART] millimetres or more on the sheet. */
    val gridStep: Double = round(GRID_APART * scale / 1000, STEPS, up = true)

    /** The eastings, and the northings, the grid's lines are at. */
    val eastings: List<Double> get() = multiples(ground.minX, ground.maxX, gridStep)
    val northings: List<Double> get() = multiples(ground.minY, ground.maxY, gridStep)

    /** How many metres the scale bar shows: round, and [BAR] millimetres or less on the sheet. */
    val bar: Double = round(BAR * scale / 1000, STEPS, up = false)

    companion object {
        private const val SIDE = 15.0
        private const val TOP = 24.0
        private const val BOTTOM = 48.0

        /** How much higher the foot is with a title block in it. */
        internal const val BLOCK = 18.0
        private const val GRID_APART = 25.0
        private const val BAR = 50.0

        private val STEPS = listOf(1.0, 2.0, 5.0)

        // Smaller than this, a sheet is wider than a zone of a projection such as Gauss-Kruger's is good for.
        const val SMALLEST = 2_500_000

        /** The scales a map is made at, the biggest first: 1:100 to 1:2 500 000. */
        val SCALES: List<Int> = generateSequence(100) { it * 10 }.takeWhile { it <= SMALLEST }
            .flatMap { listOf(it, it * 2, it * 5 / 2, it * 5) }.filter { it <= SMALLEST }.toList()

        /**
         * The sheet that holds all of [view] (metres) at the biggest scale it
         * can: on its side when the view is wider than high, or as [landscape]
         * says. Null when none of [SCALES] holds it.
         */
        fun of(view: Box, size: SheetSize = SheetSize.A4, block: Boolean = false, landscape: Boolean? = null): MapSheet? {
            val centre = Xy((view.minX + view.maxX) / 2, (view.minY + view.maxY) / 2)
            val across = landscape ?: (view.maxX - view.minX > view.maxY - view.minY)
            val frame = MapSheet(across, 1000, centre, size, block).frame
            val least = maxOf((view.maxX - view.minX) / (frame.maxX - frame.minX), (view.maxY - view.minY) / (frame.maxY - frame.minY)) * 1000
            // By more than reckoning may be off.
            return SCALES.firstOrNull { it * (1 + 1e-9) >= least }?.let { MapSheet(across, it, centre, size, block) }
        }

        // The round number, one of [steps] times a power of ten, next to [x]: at or above it, or at or below.
        private fun round(x: Double, steps: List<Double>, up: Boolean): Double {
            val all = (-3..9).flatMap { p -> steps.map { it * Math.pow(10.0, p.toDouble()) } }
            return if (up) all.first { it >= x * (1 - 1e-9) } else all.last { it <= x * (1 + 1e-9) }
        }

        private fun multiples(from: Double, to: Double, step: Double): List<Double> =
            (ceil(from / step).toLong()..floor(to / step).toLong()).map { it * step }
    }
}
