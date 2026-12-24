package org.geocrew.core.project

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.project.Shapes.Box
import org.geocrew.core.project.Shapes.Xy

/**
 * How maps are laid out on paper, whatever the place: what a template keeps
 * (ADR 0006). [landscape], [scale] and [srs] are null for what suits the
 * place. The title block says [number], [unit], [author] and [checker], with
 * the title, the scale, the CRS and the date; [locator] is the corner the
 * small map goes in. [split] says how one place makes several sheets.
 */
data class PrintLayout(
    val size: SheetSize = SheetSize.A4,
    val landscape: Boolean? = null,
    val scale: Int? = null,
    val srs: String? = null,
    val rasters: Boolean = true,
    val block: Boolean = false,
    val number: String = "",
    val unit: String = "",
    val author: String = "",
    val checker: String = "",
    val locator: Corner? = null,
    val split: Split = Split.ONE,
    /** Of [Split.FEATURES], the layer whose features each get a sheet. */
    val layer: String? = null,
    /** PNG in place of PDF, with so many dots to the inch. */
    val picture: Boolean = false,
    val dots: Int = 300,
) {
    /** Where on the map the small one goes. */
    enum class Corner(val key: String, val right: Boolean, val low: Boolean) { TOP_LEFT("top_left", false, false), TOP_RIGHT("top_right", true, false), BOTTOM_LEFT("bottom_left", false, true), BOTTOM_RIGHT("bottom_right", true, true) }

    /** One sheet; as many side by side as cover the place at the scale; one for each feature of a layer. */
    enum class Split(val key: String) { ONE("one"), GRID("grid"), FEATURES("features") }

    fun json(): JsonObject = buildJsonObject {
        put("size", size.name)
        landscape?.let { put("landscape", it) }
        scale?.let { put("scale", it) }
        srs?.let { put("srs", it) }
        put("rasters", rasters)
        put("block", block)
        for ((key, text) in listOf("number" to number, "unit" to unit, "author" to author, "checker" to checker)) if (text.isNotEmpty()) put(key, text)
        locator?.let { put("locator", it.key) }
        put("split", split.key)
        layer?.let { put("layer", it) }
        put("format", if (picture) "png" else "pdf")
        put("dots", dots)
    }

    /** One of the sheets a place makes: its [name] when it is of a feature, and which of how many ([at], from 1). */
    class Leaf(val sheet: MapSheet, val name: String?, val at: Int)

    /**
     * The sheets that show [view] (metres), or [features], the name and the
     * box of each, when each gets its own: in the biggest of the usual scales
     * that holds it, or in [scale], over as many sheets as it takes. What
     * cannot be laid out is told by [Unfit].
     */
    fun sheets(view: Box, features: List<Pair<String?, Box>> = emptyList()): List<Leaf> {
        scale?.let { if (it !in SMALLEST_NUMBER..MapSheet.SMALLEST) throw Unfit(Why.SCALE) }
        fun one(box: Box): MapSheet = scale?.let { s -> MapSheet(landscape ?: (box.maxX - box.minX > box.maxY - box.minY), s, Xy((box.minX + box.maxX) / 2, (box.minY + box.maxY) / 2), size, block) }
            ?: MapSheet.of(box, size, block, landscape) ?: throw Unfit(Why.TOO_WIDE)
        fun over(sheet: MapSheet, box: Box): List<MapSheet> {
            val (columns, rows) = sheet.gridOver(box)
            if (columns.toLong() * rows > MOST) throw Unfit(Why.TOO_MANY, columns.toLong() * rows)
            return sheet.over(box)
        }
        val leaves = when (split) {
            Split.ONE -> listOf(null to one(view))
            Split.GRID -> {
                if (scale == null) throw Unfit(Why.SCALE)
                over(one(view), view).map { null to it }
            }
            Split.FEATURES -> {
                if (features.isEmpty()) throw Unfit(Why.NO_FEATURES)
                if (features.size > MOST) throw Unfit(Why.TOO_MANY, features.size.toLong())
                features.flatMap { (name, box) ->
                    // Some ground round it, and round a point or a small one so much that its neighbours show.
                    val long = maxOf(box.maxX - box.minX, box.maxY - box.minY)
                    val by = maxOf(long * MARGIN, if (scale == null) (LEAST_GROUND - long) / 2 else LEAST_MARGIN, LEAST_MARGIN)
                    val wide = Box(box.minX - by, box.minY - by, box.maxX + by, box.maxY + by)
                    val sheet = one(wide)
                    // At a scale of the user's own, one bigger than the paper goes over several.
                    (if (scale == null) listOf(sheet) else over(sheet, if (sheet.gridOver(box) == 1 to 1) box else wide)).map { name to it }
                }.also { if (it.size > MOST) throw Unfit(Why.TOO_MANY, it.size.toLong()) }
            }
        }
        return leaves.mapIndexed { i, (name, sheet) -> Leaf(sheet, name, i + 1) }
    }

    enum class Why { TOO_WIDE, TOO_MANY, SCALE, NO_FEATURES }

    /** Why a place cannot be laid out so; [count] is how many sheets it would take. */
    class Unfit(val why: Why, val count: Long = 0) : Exception("$why $count")

    companion object {
        /** The most sheets made at a time. */
        const val MOST = 200

        private const val SMALLEST_NUMBER = 10
        private const val MARGIN = 0.05
        private const val LEAST_MARGIN = 10.0
        private const val LEAST_GROUND = 400.0
        private val DOTS = 72..600

        /** What [json] wrote; what is missing or makes no sense is as in a new one. */
        fun of(o: JsonObject): PrintLayout {
            fun part(key: String) = o[key] as? JsonPrimitive
            fun text(key: String) = part(key)?.contentOrNull?.trim()?.take(100).orEmpty()
            val plain = PrintLayout()
            return PrintLayout(
                size = SheetSize.entries.firstOrNull { it.name == text("size") } ?: plain.size,
                landscape = part("landscape")?.booleanOrNull,
                scale = part("scale")?.doubleOrNull?.toInt()?.takeIf { it in SMALLEST_NUMBER..MapSheet.SMALLEST },
                srs = text("srs").ifEmpty { null },
                rasters = part("rasters")?.booleanOrNull ?: plain.rasters,
                block = part("block")?.booleanOrNull ?: plain.block,
                number = text("number"), unit = text("unit"), author = text("author"), checker = text("checker"),
                locator = Corner.entries.firstOrNull { it.key == text("locator") },
                split = Split.entries.firstOrNull { it.key == text("split") } ?: plain.split,
                layer = text("layer").ifEmpty { null },
                picture = text("format") == "png",
                dots = part("dots")?.intOrNull?.takeIf { it in DOTS } ?: plain.dots,
            )
        }
    }
}
