package org.geocrew.storage

import java.util.UUID
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.ProjectFormat.quote
import org.geocrew.nativelib.VectorDataset

/** A map a project shows under its layers: which one ([source]), what it was called when it was put there, and how it shows. */
data class Basemap(val id: String, val source: String, val name: String, val visible: Boolean = true, val opacity: Double = 1.0)

/**
 * The maps under a project's layers (ADR 0015, 0017), several over each other:
 * kept in the project, on this phone only, as the display of its layers is. A
 * source is `tianditu:` with one of Tianditu's (img, vec, ter and their labels
 * cia, cva, cta), or `own:` with the id of a map on this phone's list; neither
 * an address nor a key is kept here. Each one's place, whether it shows and how
 * opaque it is are in the display table under `basemap:<id>`, as every other
 * node of the layer tree has them. A project that never changed them has
 * Tianditu's imagery and its labels, under the ids img and cia.
 */
class Basemaps internal constructor(
    private val from: () -> VectorDataset,
    /** Puts them, by id and the first on top, in their places among the layers, the one moved given; false in a project whose basemaps are all under them. */
    private val arrange: (wanted: List<String>, moved: String?) -> Boolean = { _, _ -> false },
) {
    private val dataset: VectorDataset get() = from()

    private val made get() = rows(dataset, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = '${ProjectFormat.BASEMAPS_TABLE}'").isNotEmpty()

    /** Whether the project says which it has, rather than having the usual ones for want of a word. */
    val chosen: Boolean get() = made

    /** Them all, the one on top first. */
    val list: List<Basemap>
        get() {
            val display = readDisplay(dataset)
            val rows = if (made) {
                rows(dataset, "SELECT id, source, name FROM ${ProjectFormat.BASEMAPS_TABLE} ORDER BY rowid").map { Basemap(it["id"].orEmpty(), it["source"].orEmpty(), it["name"].orEmpty()) }
            } else {
                USUAL
            }
            // One another program put in without a place goes under those that have one.
            return rows.sortedBy { display[key(it.id)]?.sort ?: Int.MAX_VALUE }.map { b -> display[key(b.id)]?.let { b.copy(visible = it.visible, opacity = it.opacity) } ?: b }
        }

    /** Puts [source], called [name], at place [at] (0 on top): when not said, over the others but under Tianditu's place names on top. Saved at once, as all of these are. */
    fun add(source: String, name: String, at: Int? = null): Basemap {
        val now = list
        val added = made(source, name, now)
        val place = at ?: if (source in LABELS) 0 else now.indexOfFirst { it.source !in LABELS }.let { if (it < 0) now.size else it }
        write(now.toMutableList().apply { add(place.coerceIn(0, now.size), added) })
        return added
    }

    /** Takes [id] off the project; the map stays on the phone's list. */
    fun remove(id: String) = write(list - find(id))

    /** Moves [id] to place [to], 0 on top. */
    fun move(id: String, to: Int) {
        val one = find(id)
        val rest = list - one
        require(to in 0..rest.size) { "a place is from 0 to ${rest.size}" }
        write(rest.toMutableList().apply { add(to, one) }, moved = id)
    }

    /**
     * Has the project show [sources] (each with its name), the first on top, and no others. One it had already keeps how
     * opaque it is, and shows; [looks] says of a source otherwise, whether it shows and how opaque it is.
     */
    fun replace(sources: List<Pair<String, String>>, looks: Map<String, Pair<Boolean, Double>> = emptyMap()) {
        val before = list.associateBy { it.source }
        val now = ArrayList<Basemap>()
        for ((source, name) in sources) now += before[source]?.takeIf { b -> now.none { it.id == b.id } }?.copy(visible = true) ?: made(source, name, now)
        write(now.map { b -> looks[b.source]?.let { (visible, opacity) -> b.copy(visible = visible, opacity = opacity.coerceIn(0.0, 1.0)) } ?: b })
    }

    private fun find(id: String): Basemap = requireNotNull(list.firstOrNull { it.id == id }) { "there is no basemap $id" }

    private fun made(source: String, name: String, others: List<Basemap>): Basemap {
        require(SOURCE.matches(source)) { "a source is tianditu: with one of its maps, or own: with a map's id" }
        require(others.none { it.source == source }) { "$source is there already" }
        require(others.size < MOST) { "at most $MOST basemaps" }
        // The usual ones keep the ids they had before projects said which they have.
        val usual = USUAL.firstOrNull { it.source == source }?.id?.takeIf { id -> others.none { it.id == id } }
        return Basemap(usual ?: UUID.randomUUID().toString(), source, name.trim().take(ProjectFormat.MAX_NAME))
    }

    private fun write(now: List<Basemap>, moved: String? = null) = dataset.transaction {
        dataset.sql(ProjectFormat.BASEMAPS_SCHEMA)
        dataset.sql(ProjectFormat.DISPLAY_SCHEMA)
        dataset.sql("DELETE FROM ${ProjectFormat.BASEMAPS_TABLE}")
        val ids = now.joinToString(", ") { quote(it.id) }
        val keys = now.joinToString(", ") { quote(key(it.id)) }
        dataset.sql("DELETE FROM ${ProjectFormat.DISPLAY_TABLE} WHERE layer_id LIKE '$PREFIX%'" + if (ids.isEmpty()) "" else " AND layer_id NOT IN ($keys)")
        for (b in now) {
            dataset.sql("INSERT INTO ${ProjectFormat.BASEMAPS_TABLE} (id, source, name) VALUES (${quote(b.id)}, ${quote(b.source)}, ${quote(b.name)})")
            dataset.sql("INSERT OR IGNORE INTO ${ProjectFormat.DISPLAY_TABLE} (layer_id) VALUES (${quote(key(b.id))})")
            dataset.sql("UPDATE ${ProjectFormat.DISPLAY_TABLE} SET visible = ${if (b.visible) 1 else 0}, opacity = ${b.opacity} WHERE layer_id = ${quote(key(b.id))}")
        }
        if (!arrange(now.map { it.id }, moved)) {
            for ((i, b) in now.withIndex()) dataset.sql("UPDATE ${ProjectFormat.DISPLAY_TABLE} SET sort = $i WHERE layer_id = ${quote(key(b.id))}")
        }
    }

    companion object {
        internal const val PREFIX = "basemap:"

        /** A basemap's row in the display table. */
        fun key(id: String) = PREFIX + id

        /** What a project has that never said. The names are for people who open the file; the app has its own for these. */
        val USUAL = listOf(Basemap("cia", "tianditu:cia", "天地图注记"), Basemap("img", "tianditu:img", "天地图影像"))

        /** The most a project may have over each other: each is asked for whole, over the phone's connection. */
        const val MOST = 10

        private val LABELS = setOf("tianditu:cia", "tianditu:cva", "tianditu:cta")
        private val SOURCE = Regex("tianditu:(img|cia|vec|cva|ter|cta)|own:\\S+")
    }
}
