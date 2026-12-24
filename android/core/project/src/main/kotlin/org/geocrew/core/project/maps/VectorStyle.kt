package org.geocrew.core.project.maps

/**
 * How vector tiles are drawn when they come with no style, as those in a file
 * do: the layers of the schemas most tiles are made in (OpenMapTiles,
 * Protomaps, Shortbread) by what they are, any other in a colour of its own,
 * so that a file of the user's own data shows too.
 */
object VectorStyle {
    enum class Shape {
        AREA, LINE, POINT,

        /** The name of what is there, written at a point, or along a line. */
        NAME,
    }

    /**
     * One layer to draw, the first at the bottom: the features of [shape] in the tiles' layer [from]; with [kinds], only those
     * one of whose [KIND_FIELDS] is one of them. [width] is by zoom, pairs of zoom and pixels: a line's width, a point's radius, or how big a name is written.
     */
    data class Rule(
        val from: String, val shape: Shape, val color: String, val opacity: Float = 1f, val width: List<Pair<Int, Float>> = emptyList(), val kinds: List<String> = emptyList(),
        val minZoom: Int = 0,
        /** For a name: whether it is written along a line. */
        val along: Boolean = false,
    )

    /** The fields the schemas say a road's kind in. */
    val KIND_FIELDS = listOf("class", "kind", "highway")

    private enum class Part { LAND, GREEN, WATER, BUILDING, ROAD, BORDER, OTHER, NAMES }

    private val WORDS = listOf(
        // Names first: water_name and place_labels are no water and no land.
        Part.NAMES to listOf("label", "_name", "place", "poi", "housenumber", "peak", "address", "注记", "地名"),
        Part.WATER to listOf("water", "ocean", "river", "lake", "stream", "hydro", "水", "河", "湖"),
        Part.ROAD to listOf("transport", "road", "street", "highway", "rail", "transit", "aeroway", "ferr", "path", "道路", "公路", "铁路"),
        Part.BUILDING to listOf("building", "建筑", "房屋"),
        Part.BORDER to listOf("bound", "admin", "border", "境界", "行政"),
        Part.GREEN to listOf("landcover", "land_cover", "landuse", "land_use", "park", "wood", "forest", "natural", "vegetation", "植被", "绿地"),
        Part.LAND to listOf("earth", "land"),
    )

    private val MAJOR = listOf("motorway", "trunk", "primary", "highway", "major_road")
    private val MIDDLE = listOf("secondary", "tertiary", "medium_road")

    // For layers of a name that says nothing: apart from each other, and from what is drawn above.
    private val OTHERS = listOf("#7a5c99", "#b0563f", "#3f7f7a", "#96702c", "#5a6fa8", "#a34f7c")

    private fun part(name: String): Part = name.lowercase().let { n -> WORDS.firstOrNull { (_, words) -> words.any { it in n } }?.first ?: Part.OTHER }

    /** The fields a name is looked for in, the first there is one in taken: in Chinese, or else in English. */
    fun nameFields(chinese: Boolean): List<String> =
        if (chinese) listOf("name:zh-Hans", "name:zh", "name_zh", "name", "name:latin", "name_en") else listOf("name:en", "name_en", "name:latin", "name")

    /** What to draw of tiles whose layers are [names], bottom first. */
    fun rules(names: List<String>): List<Rule> {
        val parts = names.groupBy(::part)
        var next = 0
        return Part.entries.flatMap { part ->
            val of = parts[part].orEmpty()
            when (part) {
                Part.LAND -> of.map { Rule(it, Shape.AREA, "#f7f4ee") }
                Part.GREEN -> of.map { Rule(it, Shape.AREA, "#cfe3bf", 0.7f) }
                Part.WATER -> of.flatMap { listOf(Rule(it, Shape.AREA, "#a9cde8"), Rule(it, Shape.LINE, "#7fb3da", width = listOf(6 to 0.6f, 12 to 1.2f, 16 to 3f))) }
                Part.BUILDING -> of.map { Rule(it, Shape.AREA, "#d9cfc3", minZoom = 13) }
                // Each road dark first and light over it, so that it shows on land and water; the big ones over the small.
                Part.ROAD -> of.map { Rule(it, Shape.LINE, "#a89f92", width = listOf(8 to 0.6f, 12 to 1.6f, 16 to 7f)) } +
                    of.map { Rule(it, Shape.LINE, "#ffffff", width = listOf(8 to 0f, 12 to 0.8f, 16 to 5.5f), minZoom = 9) } +
                    of.map { Rule(it, Shape.LINE, "#fbe08a", width = listOf(8 to 0.8f, 12 to 2f, 16 to 7f), kinds = MIDDLE, minZoom = 8) } +
                    of.map { Rule(it, Shape.LINE, "#f0a857", width = listOf(5 to 0.8f, 12 to 3f, 16 to 9f), kinds = MAJOR, minZoom = 4) }
                Part.BORDER -> of.map { Rule(it, Shape.LINE, "#8c7aa8", width = listOf(3 to 0.8f, 12 to 1.6f)) }
                Part.OTHER -> of.flatMap {
                    val color = OTHERS[next++ % OTHERS.size]
                    listOf(Rule(it, Shape.AREA, color, 0.2f), Rule(it, Shape.LINE, color, width = listOf(6 to 1f, 14 to 2f)), Rule(it, Shape.POINT, color, width = listOf(6 to 2f, 14 to 4f)))
                }
                // Over all else. Those of single houses and shops only close in, where there is room for them.
                Part.NAMES -> of.filterNot { "number" in it || "address" in it }.map {
                    val small = listOf("poi", "road", "street", "transport").any { w -> w in it.lowercase() }
                    Rule(it, Shape.NAME, if ("water" in it.lowercase()) "#3f6f94" else "#3d3a36", width = if (small) listOf(12 to 11f, 17 to 13f) else listOf(4 to 11f, 10 to 14f, 14 to 16f), minZoom = if ("poi" in it.lowercase()) 14 else if (small) 11 else 0, along = small && "poi" !in it.lowercase())
                }
            }
        }
    }
}
