package org.geocrew.core.project.maps

/**
 * MapTiler Cloud's maps with the user's own key: the one service with a key
 * whose terms let GeoCrew show its maps (docs/compliance.md, section 4). They
 * ask for its credit with links and its logo on the map, and that no picture
 * of the map is kept.
 */
object MapTiler {
    /** The [MapSource.provider] of its maps, and the name its key is kept under. */
    const val ID = "maptiler"

    const val SITE = "https://www.maptiler.com"

    /** Where all its tiles come from, and its key may go. */
    const val TILES = "https://api.maptiler.com/"

    /** The maps to choose from, by the ids MapTiler gives them. */
    enum class Style(val id: String, val map: String, val picture: String) {
        SATELLITE("satellite", "satellite-v4", "jpg"),
        HYBRID("hybrid", "hybrid-v4", "jpg"),
        OUTDOOR("outdoor", "outdoor-v4", "png"),
        TOPO("topo", "topo-v4", "png"),
        STREETS("streets", "streets-v4", "png");

        companion object {
            fun of(id: String?): Style? = entries.firstOrNull { it.id == id }
        }
    }

    /** Whether [key] could be a key: what its account page gives has letters, digits, - and _ only. */
    fun isKey(key: String): Boolean = Regex("[A-Za-z0-9_-]{8,128}").matches(key)

    /** Where MapTiler says of [style] how far in it goes and whom to credit; it answers only to a good [key]. */
    fun about(style: Style, key: String): String = "${TILES}maps/${style.map}/tiles.json?key=$key"

    /** The map of [style], as [about] has it. */
    fun source(id: String, name: String, style: Style, about: TileJson): MapSource {
        // Tiles of 512, drawn from twice as many pixels: names stay sharp, and there is a quarter of the tiles to ask (and pay) for.
        val url = "${TILES}maps/${style.map}/{z}/{x}/{y}@2x.${style.picture}?key={key}"
        val credit = about.credit + CREDIT.filter { must -> about.credit.none { must.text.removePrefix("© ") in it.text } }
        return MapSource(id, name, url, about.maxZoom?.coerceIn(MapSource.ZOOMS) ?: MapSource.USUAL_ZOOM, credit, tileSize = 512, provider = ID)
    }

    /** What has to stand on every map of its. */
    private val CREDIT = listOf(
        Credit("© MapTiler", "https://www.maptiler.com/copyright/"),
        Credit("© OpenStreetMap contributors", "https://www.openstreetmap.org/copyright"),
    )
}
