package org.geocrew.storage

import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.JsonObject
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.packedFeatures
import org.geocrew.core.project.BadFunction
import org.geocrew.core.project.Calls
import org.geocrew.core.project.Functions
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Nearest
import org.geocrew.core.project.Places
import org.geocrew.core.project.ProjectFormat.identifier
import org.geocrew.core.project.ProjectFormat.quote
import org.geocrew.core.project.ShapeValues
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.nativelib.VectorDataset

/**
 * Expressions with GeoCrew's own functions (ADR 0007, [Functions]), made
 * ready for SQLite. The queries run in the SQLite that is part of GDAL, where
 * the app can register no function; so before a query each call is worked out
 * here for every feature it is asked of, into a table of the connection's own
 * (temporary: in memory, not in the project's file), and stands in the query
 * as a look into that table. What was worked out for a layer's saved features
 * serves again until they change.
 *
 * Not thread-safe: used inside actions, which run one at a time.
 */
internal class Expressions(private val project: Project, private val today: () -> LocalDate = LocalDate::now, private val zone: () -> ZoneId = ZoneId::systemDefault) {
    // What was worked out for a layer's saved features: by the call as it is written, and all it goes by.
    private val saved = LinkedHashMap<String, String>()
    private var made = 0
    private var inMemory = false

    /**
     * [sql] as SQLite can run it on the table of layer [layer], where each row's
     * feature is its column fid. Good until something is written to the project.
     * Refused ([BadFunction]) when a function in it cannot be used so.
     */
    fun ready(layer: String, sql: String): String {
        val calls = Calls.of(sql)
        if (calls.calls.isEmpty()) return sql
        val stamp = "${stamp(layer)} ${today()} ${zone()}"
        // What went by older features, or by another day, is of no use any more.
        if (saved.size > MOST_KEPT) forget(saved.keys.toList())
        else forget(saved.keys.filter { it.startsWith("$layer\u0000") && !it.startsWith("$layer\u0000$stamp\u0000") })
        val source = Table(layer)
        val worked = ArrayList<String>()
        for (call in calls.calls) {
            val args = call.args { worked[it] }
            val others = if (call.function.layer) Calls.layers("${call.function.name}(${args.first()})").map(::stamp) else emptyList()
            val key = listOf(layer, stamp, others.toString(), call.function.name, args.joinToString("\u0000")).joinToString("\u0000")
            worked += saved[key]?.takeIf { call.function != TODAY } ?: work(source, layer, call.function, args).also { if (it.startsWith("(")) saved[key] = it }
        }
        return calls.text { worked[it] }
    }

    /**
     * Runs [block] on [sqls] as SQLite can run them on tables made of
     * [features] of layer [layer] ([batches], each a SELECT with a column fid
     * and one a field), which are not as they are saved.
     */
    fun <T> on(layer: String, features: List<Feature>, batches: List<String>, sqls: List<String>, block: (List<String>) -> T): T {
        val source = Rows(layer, features, batches)
        val made = ArrayList<String>()
        try {
            val ready = sqls.map { sql ->
                val calls = Calls.of(sql)
                val worked = ArrayList<String>()
                for (call in calls.calls) worked += work(source, layer, call.function, call.args { worked[it] }).also { if (it.startsWith("(")) made += it }
                calls.text { worked[it] }
            }
            return block(ready)
        } finally {
            drop(made)
        }
    }

    /** What stands for all that [sql], an expression for [layer], goes by besides the layer's own features: the other layers it looks at, and the day. */
    fun stampOf(sql: String): String {
        val calls = runCatching { Calls.of(sql) }.getOrNull()?.calls.orEmpty()
        return Calls.layers(sql).joinToString { stamp(it) } + if (calls.any { it.function == TODAY }) today() else ""
    }

    private fun stamp(layer: String): String = project.layers.firstOrNull { it.name == layer }?.let { "${it.id} ${project.changes.of(it.id)} ${it.srs}" } ?: "-"

    // Where a call's features come from: their arguments' values and their shapes, some of them at a time.
    private abstract inner class Source(val layer: String) {
        /** Gives [take] each feature's fid with what [args] come to for it, and its geometry when [shapes] says so, a page at a time. */
        abstract fun pages(args: List<String>, shapes: Boolean, take: (List<Row>) -> Unit)

        protected fun rowsOf(ds: VectorDataset, args: List<String>, from: String): LinkedHashMap<Long, List<Any?>> {
            val found = LinkedHashMap<Long, List<Any?>>()
            // As quote() writes them: text whatever the value, for GDAL takes a column's type from its first row; and every digit of a number.
            val columns = args.withIndex().joinToString("") { (i, a) -> ", quote($a) AS a$i" }
            for (r in rows(ds, "SELECT (fid + 0) AS row_fid$columns FROM $from")) {
                val fid = r["row_fid"]?.toDoubleOrNull()?.toLong() ?: continue
                found[fid] = args.indices.map { unquoted(r["a$it"]) }
            }
            return found
        }
    }

    private class Row(val fid: Long, val args: List<Any?>, val geometry: JsonObject?)

    // The saved features of a layer.
    private inner class Table(layer: String) : Source(layer) {
        override fun pages(args: List<String>, shapes: Boolean, take: (List<Row>) -> Unit) = project.data { ds ->
            val table = identifier(layer)
            val geometry = if (!shapes) null else rows(ds, "SELECT column_name FROM gpkg_geometry_columns WHERE table_name = ${quote(layer)}").firstNotNullOfOrNull { it["column_name"] }
            val size = sizeOf(ds, layer)
            val each = if (geometry == null) PAGE_ROWS else (PAGE_CORNERS * size.features / maxOf(size.vertices, 1)).coerceIn(1, PAGE_ROWS)
            var last = Long.MIN_VALUE
            while (true) {
                LongWork.check()
                val values = rowsOf(ds, args, "$table WHERE fid > $last ORDER BY fid LIMIT $each")
                if (values.isEmpty()) break
                val end = values.keys.last()
                val at = if (geometry == null) emptyMap() else packedFeatures(ds.sql("SELECT fid, ${identifier(geometry)} FROM $table WHERE fid > $last AND fid <= $end ORDER BY fid")).associate { it.fid to it.straight().geometry }
                take(values.map { (fid, a) -> Row(fid, a, at[fid]) })
                last = end
                if (values.size < each) break
            }
        }
    }

    // Features in hand, in tables made of their values.
    private inner class Rows(layer: String, private val features: List<Feature>, private val batches: List<String>) : Source(layer) {
        private val at by lazy { features.associateBy { it.fid } }

        override fun pages(args: List<String>, shapes: Boolean, take: (List<Row>) -> Unit) = project.data { ds ->
            for (batch in batches) {
                LongWork.check()
                take(rowsOf(ds, args, "($batch)").map { (fid, a) -> Row(fid, a, if (shapes) at[fid]?.geometry else null) })
            }
        }
    }

    // [function] of [args] worked out for the features of [source]: what to write in its place.
    private fun work(source: Source, layer: String, function: Functions.Function, args: List<String>): String {
        if (function.args.last == 0 && !function.shape) return literal(Functions.of(function.name, emptyList(), today(), zone()))
        val srs = if (function.shape) project.layers.firstOrNull { it.name == layer }?.srs ?: throw BadFunction(BadFunction.CRS, "${function.name}() cannot be used: $layer does not say its CRS") else null
        if (function.name == "distance_to" || function.name == "azimuth_to") checkPosition(function.name, args, srs!!)
        val named = if (function.layer) Other(function.name, Calls.layers("${function.name}(${args.single()})").singleOrNull() ?: throw BadFunction(BadFunction.ARGUMENTS, "${function.name} takes the name of a layer, as in ${function.example}")) else null
        val table = "geocrew_fn_${++made}"
        project.changes.known {
            project.data { ds ->
                // A temporary table that grows would otherwise go to a file in a folder Android has not got.
                if (!inMemory) ds.sql("PRAGMA temp_store = MEMORY")
                inMemory = true
                ds.sql("CREATE TEMP TABLE $table (f INTEGER PRIMARY KEY, v)")
            }
            try {
                source.pages(if (named == null) args else emptyList(), function.shape) { page ->
                    val values = when {
                        named != null -> named.of(page, srs!!, layer)
                        srs != null -> shapes(function.name, page, srs)
                        else -> page.map { Functions.of(function.name, it.args, today(), zone()) }
                    }
                    for (some in page.zip(values).filter { it.second != null }.chunked(INSERTED)) {
                        project.data { ds -> ds.sql("INSERT INTO temp.$table (f, v) VALUES " + some.joinToString { (row, v) -> "(${row.fid}, ${literal(v)})" }) }
                    }
                }
            } catch (e: Throwable) {
                drop(listOf("(SELECT v FROM temp.$table WHERE f = fid)"))
                throw e
            }
        }
        return "(SELECT v FROM temp.$table WHERE f = fid)"
    }

    // A position written out in numbers, in degrees for a layer in metres or the other way round, or its latitude first, would
    // quietly be some other place.
    private fun checkPosition(name: String, args: List<String>, srs: String) {
        val (x, y) = args.map { a -> a.trim().takeIf { WRITTEN.matches(it) }?.filterNot(Char::isWhitespace)?.toDoubleOrNull() ?: return }
        if (Across180.geographic(srs)) {
            if (kotlin.math.abs(x) <= 90 && kotlin.math.abs(y) in 90.0..180.0) throw BadFunction(BadFunction.ORDER, "$name: the longitude comes first, then the latitude")
            if (kotlin.math.abs(x) > 360 || kotlin.math.abs(y) > 90) throw BadFunction(BadFunction.DEGREES, "$name: the layer's coordinates are degrees, not metres")
        } else if (kotlin.math.abs(x) <= 180 && kotlin.math.abs(y) <= 180 && (x != 0.0 || y != 0.0)) {
            throw BadFunction(BadFunction.METRES, "$name: the layer's coordinates are metres ($srs), not degrees")
        }
    }

    // What function [name] of a feature's own shape comes to for each of [page], in CRS [srs].
    private fun shapes(name: String, page: List<Row>, srs: String): List<Any?> {
        if (name == "x" || name == "y") return page.map { r -> ShapeValues.middle(r.geometry)?.let { if (name == "x") it.x else it.y } }
        val at = Crs.transform(page.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE)
        if (name == "distance_to" || name == "azimuth_to") {
            val xy = DoubleArray(page.size * 2) { i -> Functions.number(page[i / 2].args[i % 2]) ?: Double.NaN }
            val to = Crs.transform(srs, Crs.LONGITUDE_LATITUDE, xy)
            return page.indices.map { i ->
                val target = Xy(to[2 * i], to[2 * i + 1])
                if (!target.x.isFinite() || !target.y.isFinite()) null else if (name == "distance_to") ShapeValues.distanceTo(at[i], target) else ShapeValues.azimuthTo(at[i], target)
            }
        }
        return at.map { g ->
            when (name) {
                "line_length" -> ShapeValues.lineLength(g)
                "area" -> ShapeValues.area(g)
                "perimeter" -> ShapeValues.perimeter(g)
                "longitude" -> ShapeValues.middle(g)?.x
                "latitude" -> ShapeValues.middle(g)?.y
                else -> throw IllegalStateException("there is no function $name")
            }
        }
    }

    // Another layer that function [function] looks at: its saved features' shapes, read once.
    private inner class Other(private val function: String, private val layer: String) {
        private var places: Map<Long, Int> = emptyMap()

        private val geometries: List<JsonObject?> = run {
            val own = project.layers.firstOrNull { it.name == layer } ?: throw BadFunction(BadFunction.LAYER, "$function: the project has no layer $layer")
            val srs = own.srs ?: throw BadFunction(BadFunction.CRS, "$function: $layer does not say its CRS")
            val read = project.target(layer).store.packed()
            val at = Crs.transform(read.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE)
            val some = at.indices.filter { Places.positions(at[it]).isNotEmpty() }
            places = some.withIndex().associate { (place, i) -> read[i].fid to place }
            some.map { at[it] }.also { found ->
                if (function == "in_area" && found.none { Shapes.areas(it).isNotEmpty() }) throw BadFunction(BadFunction.AREAS, "$function: $layer has no areas")
            }
        }
        private val boxes = geometries.map { if (Shapes.areas(it).isEmpty()) null else Shapes.box(it) }

        fun of(page: List<Row>, srs: String, of: String): List<Any?> {
            val at = Crs.transform(page.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE)
            return if (function == "in_area") at.map { g -> ShapeValues.place(g)?.let { if (within(it)) 1L else 0L } } else distances(at, if (of == layer) page.map { places[it.fid] ?: Nearest.NONE } else null)
        }

        // Also as the same place is written on the other side of the 180th meridian.
        private fun within(p: Xy): Boolean = TURNS.any { turn ->
            val q = Xy(p.x + turn, p.y)
            geometries.indices.any { i -> boxes[i]?.contains(q) == true && Shapes.inArea(q, geometries[i], boxes[i]) }
        }

        // Metres from the closest place of each of [shapes] to the nearest, but for the one at its place in [own], itself: in a
        // projection of the region round it, so that they are true to a few parts in ten thousand.
        private fun distances(shapes: List<JsonObject?>, own: List<Int>?): List<Double?> {
            val found = arrayOfNulls<Double>(shapes.size)
            val middles = shapes.map(ShapeValues::middle)
            for ((_, some) in shapes.indices.filter { middles[it] != null }.groupBy { i -> middles[i]!!.let { Math.floor(it.x / CELL) to Math.floor(it.y / CELL) } }) {
                LongWork.check()
                val metric = localMetres(some.map { middles[it]!!.x }.average(), some.map { middles[it]!!.y }.average())
                val near = Nearest(Crs.transform(geometries, Crs.LONGITUDE_LATITUDE, metric))
                val at = Crs.transform(some.map { shapes[it] }, Crs.LONGITUDE_LATITUDE, metric)
                for ((k, i) in some.withIndex()) {
                    if (k % 100 == 0) LongWork.check()
                    found[i] = near.of(at[k], own?.get(i) ?: Nearest.NONE)?.second
                }
            }
            return found.toList()
        }
    }

    private fun forget(keys: Collection<String>) {
        if (keys.isNotEmpty()) drop(keys.mapNotNull(saved::remove))
    }

    private fun drop(looks: Collection<String>) {
        if (looks.isEmpty()) return
        project.changes.known { project.data { ds -> for (look in looks) runCatching { ds.sql("DROP TABLE IF EXISTS temp." + look.substringAfter("temp.").substringBefore(' ')) } } }
    }

    companion object {
        private val TODAY = Functions.OWN.getValue("today")
        private val TURNS = listOf(0.0, 360.0, -360.0)

        // How wide the regions are that distances to another layer are measured in, in degrees.
        private const val CELL = 2.0
        private val WRITTEN = Regex("""[+-]?\s*\d+(\.\d*)?""")
        private const val PAGE_ROWS = 5_000L
        private const val PAGE_CORNERS = 100_000L
        private const val INSERTED = 500
        private const val MOST_KEPT = 200

        /** [v], a value a function gave, as SQL writes it. */
        fun literal(v: Any?): String = when (v) {
            null -> "NULL"
            is Double -> if (v.isFinite()) v.toString() else "NULL"
            is Number -> v.toString()
            else -> quote(v.toString())
        }

        /** What SQLite's quote() wrote, as the value it stands for: null, a Long, a Double or a String. */
        fun unquoted(s: String?): Any? = when {
            s == null || s == "NULL" -> null
            s.startsWith("'") -> s.substring(1, s.length - 1).replace("''", "'")
            s.startsWith("X'") -> null // binary: no function takes it
            else -> s.toLongOrNull() ?: s.toDoubleOrNull()?.takeIf { it.isFinite() }
        }
    }
}
