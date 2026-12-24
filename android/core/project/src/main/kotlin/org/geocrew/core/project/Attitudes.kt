package org.geocrew.core.project

/**
 * The fields a layer keeps a plane's attitude in, known by their names in
 * Chinese or English: a number field for the dip direction and one for the dip,
 * and the strike's when the layer has one.
 */
object Attitudes {
    val DIP_DIRECTION_NAMES = setOf("倾向", "dip direction", "dipdirection", "dip_direction", "dipdir", "dip dir")
    val DIP_NAMES = setOf("倾角", "dip", "dip angle", "dip_angle", "dipangle")
    val STRIKE_NAMES = setOf("走向", "strike")

    /** Whether a field called [name] plainly holds strikes, not dip directions: 走向, 节理走向, Strike (°). */
    fun isStrike(name: String): Boolean = name.trim().lowercase().let { n -> ("走向" in n && "倾" !in n) || Regex("(?<![a-z])strike(?![a-z-])").containsMatchIn(n) }

    private val NUMBER_TYPES = setOf("integer", "integer64", "real")

    /**
     * The names of the dip direction and dip fields among [fields] (each a name
     * and its type), or null without both.
     */
    fun of(fields: List<Pair<String, String?>>): Pair<String, String>? {
        fun find(names: Set<String>) = fields.firstOrNull { (name, type) -> type in NUMBER_TYPES && name.trim().lowercase() in names }?.first
        return (find(DIP_DIRECTION_NAMES) ?: return null) to (find(DIP_NAMES) ?: return null)
    }
}
