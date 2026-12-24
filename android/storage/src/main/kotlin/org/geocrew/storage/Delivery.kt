package org.geocrew.storage

import java.io.File
import kotlin.math.cos
import kotlin.math.hypot
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.packedFeatures
import org.geocrew.core.geology.Values
import org.geocrew.core.project.Areas
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Shapes.Box
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.project.Templates
import org.geocrew.nativelib.VectorDataset

/** What is looked for before a project is handed over, by its [id] in actions. */
enum class Wrong(val id: String) {
    NO_SHAPE("no_shape"),
    NO_NAME("no_name"),
    SAME_NAME("same_name"),
    NO_DESCRIPTION("no_description"),
    NO_PHOTO("no_photo"),

    /** A photo a teammate took, that has not come to this phone. */
    PHOTO_ELSEWHERE("photo_elsewhere"),
    OUTSIDE("outside"),
    OVERLAP("overlap"),
    GAP("gap"),
    ;

    companion object {
        fun of(id: String): Wrong? = entries.firstOrNull { it.id == id }
    }
}

/**
 * One thing found: in [layer], at feature [fid], called [name] (null for none).
 * [other] is the feature whose name is the same, or that lies over it. [size]
 * is how far outside it lies in metres, how many square metres lie over each
 * other or are left between, or how many photos are not here. [box] is where, in
 * degrees: west, south, east, north; a gap has no feature, only that.
 */
data class Finding(val what: Wrong, val layer: String, val fid: Long?, val name: String?, val other: Long? = null, val otherName: String? = null, val size: Double? = null, val box: List<Double>? = null)

/** What could not be looked at in [layer], and [why] (a code of [DeliveryCheck]). */
data class NotLooked(val what: Wrong, val layer: String, val why: String)

/** All that is wrong, layer by layer, what was not looked at, and how many features each layer has. */
class Findings(val found: List<Finding>, val notLooked: List<NotLooked>, val features: Map<String, Int>)

/**
 * The check before a project is handed over: what its saved [layers] lack.
 * All their features are looked at, those a filter hides too, as all of them go. Points
 * are asked for a name that no other has and for a photo; every feature of a
 * layer with a field for it, for a description. With [area], a layer of areas,
 * whatever has a corner outside it by more than a metre. Areas are looked at
 * for others lying over them and for ground left between them, from [least]
 * square metres on: also for a narrow strip open at its end, and in a layer
 * that fills most of [area], for whatever of that is left.
 */
class DeliveryCheck(
    private val project: Project,
    private val layers: List<Project.Layer>,
    private val area: Project.Layer? = null,
    private val kinds: Set<Wrong> = Wrong.entries.toSet(),
    private val nameField: String? = null,
    private val descriptionField: String? = null,
    private val least: Double = 1.0,
) {
    private val found = ArrayList<Finding>()
    private val notLooked = ArrayList<NotLooked>()

    fun run(): Findings {
        val counted = LinkedHashMap<String, Int>()
        val within = area?.takeIf { Wrong.OUTSIDE in kinds }?.let(::ground)
        layers.forEachIndexed { i, layer ->
            LongWork.at(i, layers.size)
            val features = project.target(layer.name).store.packed()
            counted[layer.name] = features.size
            look(layer, features, within)
        }
        // Each layer's in the order of [Wrong], a feature's in the layer's own.
        val order = layers.withIndex().associate { (i, l) -> l.name to i }
        return Findings(found.sortedWith(compareBy({ it.what }, { order[it.layer] })), notLooked, counted)
    }

    private fun look(layer: Project.Layer, features: List<Feature>, within: Within?) {
        val columns = project.target(layer.name).store.fields.map { it.name }
        val called = nameOf(columns, nameField)
        val about = descriptionField?.takeIf { it in columns } ?: Templates.all.firstNotNullOfOrNull { it.column(Templates.DESCRIPTION, columns) }
        val points = "POINT" in layer.geometry?.uppercase().orEmpty()
        fun name(f: Feature) = called?.let { Values.text(f.properties[it]) }
        fun add(what: Wrong, f: Feature, other: Feature? = null, size: Double? = null, box: List<Double>? = null) {
            if (what in kinds) found += Finding(what, layer.name, f.fid, name(f), other?.fid, other?.let(::name), size, box)
        }
        for (f in features) if (Shapes.box(f.geometry) == null) add(Wrong.NO_SHAPE, f)
        if (points) {
            if (called == null) {
                skip(Wrong.SAME_NAME, layer, NO_FIELD)
            } else {
                val first = HashMap<String, Feature>()
                for (f in features) {
                    val n = name(f)
                    // D001 and d001 are one name to a person, and to a phone's files.
                    val before = n?.let { first.putIfAbsent(it.lowercase(), f) }
                    if (n == null) add(Wrong.NO_NAME, f) else if (before != null) add(Wrong.SAME_NAME, f, before)
                }
            }
        }
        if (about == null) skip(Wrong.NO_DESCRIPTION, layer, NO_FIELD) else for (f in features) if (Values.text(f.properties[about]) == null) add(Wrong.NO_DESCRIPTION, f)
        if (Wrong.NO_PHOTO in kinds || Wrong.PHOTO_ELSEWHERE in kinds) {
            val held = project.data { ds -> AttachmentTables.holders(ds, layer.id).associateWith { AttachmentTables.of(ds, layer.id, it) } }
            for (f in features) {
                LongWork.check()
                val photos = held[f.fid].orEmpty().filter { it.type.startsWith("image/") }
                if (photos.isEmpty() && points) add(Wrong.NO_PHOTO, f)
                val gone = photos.count { !AttachmentFiles.fileOf(project.attachments, it.file, it.type).isFile }
                if (gone > 0) add(Wrong.PHOTO_ELSEWHERE, f, size = gone.toDouble())
            }
        }
        if (within != null) {
            if (layer.srs == null) skip(Wrong.OUTSIDE, layer, NO_CRS) else {
                val placed = Crs.transform(features.map { it.geometry }, layer.srs, Crs.LONGITUDE_LATITUDE)
                features.forEachIndexed { i, f ->
                    LongWork.check()
                    val g = placed[i] ?: return@forEachIndexed
                    val out = within.beyond(g)
                    if (out > LEAST_OUTSIDE) add(Wrong.OUTSIDE, f, size = out, box = Shapes.box(g)?.list())
                }
            }
        }
        if ("POLYGON" in layer.geometry?.uppercase().orEmpty() && (Wrong.OVERLAP in kinds || Wrong.GAP in kinds)) {
            val names = features.associate { it.fid to name(it) }
            areas(layer, features.filter { Shapes.box(it.geometry) != null }, names::get)
        }
    }

    private fun skip(what: Wrong, layer: Project.Layer, why: String) {
        if (what in kinds) notLooked += NotLooked(what, layer.name, why)
    }

    // The areas of [layer] laid over each other, and what a frame round them all has left once they are taken off it.
    private fun areas(layer: Project.Layer, features: List<Feature>, name: (Long) -> String?) {
        if (features.isEmpty()) return
        val srs = layer.srs
        val why = if (srs == null) NO_CRS else if (features.size > MOST_AREAS) TOO_MANY else null
        if (why != null || srs == null) return listOf(Wrong.OVERLAP, Wrong.GAP).forEach { skip(it, layer, why!!) }
        val east = Across180.east(features.map { it.geometry }, srs)
        val rows = features.mapIndexed { i, f -> f.fid to east[i]!! }
        val work = File.createTempFile("geocrew-areas", ".gpkg").also { it.delete() }
        val frame = File.createTempFile("geocrew-frame", ".gpkg").also { it.delete() }
        val made = File.createTempFile("geocrew-over", ".gpkg").also { it.delete() }
        val left = File.createTempFile("geocrew-left", ".gpkg").also { it.delete() }
        try {
            write(work, srs, rows)
            if (Wrong.OVERLAP in kinds) {
                overlay(algebraArgs("intersection", work, work, "b_", made, "made"), layer.name to work)
                val over = read(made).mapNotNull { f ->
                    val a = id(f, FID) ?: return@mapNotNull null
                    val b = id(f, "b_$FID") ?: return@mapNotNull null
                    // Each pair once, without each area over itself.
                    if (a >= b) null else Triple(a, b, f.geometry)
                }
                measured(over.map { it.third }, srs) { i, size, box ->
                    val (a, b) = over[i]
                    found += Finding(Wrong.OVERLAP, layer.name, a, name(a), b, name(b), size, box)
                }
            }
            if (Wrong.GAP in kinds) {
                val target = area?.takeIf { it.srs != null }?.let { a -> Crs.transform(project.target(a.name).store.packed().map { it.geometry }, a.srs!!, srs) }?.filterNotNull()?.filter { Shapes.kind(it) == Shapes.AREA }.orEmpty()
                val unfilled = if (target.isEmpty()) null else unfilled(layer, target, srs, work)
                val round = checkNotNull(Shapes.box(rows.flatMap { (_, g) -> Shapes.areas(g).flatten().flatten() }))
                val wide = maxOf(round.maxX - round.minX, round.maxY - round.minY) * 0.05
                val box = Box(round.minX - wide, round.minY - wide, round.maxX + wide, round.maxY + wide)
                write(frame, srs, listOf(0L to polygon(listOf(listOf(Xy(box.minX, box.minY), Xy(box.maxX, box.minY), Xy(box.maxX, box.maxY), Xy(box.minX, box.maxY), Xy(box.minX, box.minY))))))
                overlay(algebraArgs("erase", frame, work, null, left, "made"), layer.name to work)
                // What reaches the frame is the ground round the areas; the rest lies between them.
                val (outer, between) = read(left).flatMap { Shapes.areas(it.geometry) }.partition { rings -> rings.first().any { it.x == box.minX || it.x == box.maxX || it.y == box.minY || it.y == box.maxY } }
                val open = between + strips(outer, rows, srs)
                // In a work area it fills, what is left of that says it all; outside, what lies between as before.
                val ground = target.flatMap { Shapes.areas(it) }
                val gaps = if (unfilled == null) open else unfilled + open.filter { rings -> !Shapes.inAreas(rings.first().let { r -> Xy(r.sumOf { it.x } / r.size, r.sumOf { it.y } / r.size) }, ground) }
                measured(gaps.map(::polygon), srs) { _, size, at -> found += Finding(Wrong.GAP, layer.name, null, null, size = size, box = at) }
            }
        } catch (e: InvalidShapes) {
            found.removeAll { it.layer == layer.name && (it.what == Wrong.OVERLAP || it.what == Wrong.GAP) }
            listOf(Wrong.OVERLAP, Wrong.GAP).forEach { skip(it, layer, INVALID) }
        } finally {
            listOf(work, frame, made, left).forEach { it.delete() }
        }
    }

    // What the areas in [work] leave of the work area's [target], when they fill half of it or more; null for a layer not meant to, of lakes say.
    private fun unfilled(layer: Project.Layer, target: List<JsonObject>, srs: String, work: File): List<List<List<Xy>>>? {
        val frame = File.createTempFile("geocrew-frame", ".gpkg").also { it.delete() }
        val left = File.createTempFile("geocrew-left", ".gpkg").also { it.delete() }
        try {
            write(frame, srs, target.mapIndexed { i, g -> i.toLong() to g })
            overlay(algebraArgs("erase", frame, work, null, left, "made"), layer.name to work, area!!.name to frame)
            val rest = read(left).flatMap { Shapes.areas(it.geometry) }
            fun ground(shapes: List<JsonObject?>) = Crs.transform(shapes, srs, Crs.LONGITUDE_LATITUDE).sumOf { g -> Shapes.areas(g).sumOf { Areas.area(it) } }
            return rest.takeIf { ground(rest.map(::polygon)) <= ground(target) / 2 }
        } finally {
            frame.delete()
            left.delete()
        }
    }

    /**
     * Of the ground round the areas of [rows] ([outer]), the strips no wider than [STRIP] metres that run between two of
     * them for [ALONG] metres or more, though they are open at an end: what is lost of that ground when it is drawn in by
     * half a strip's width and let out again.
     */
    private fun strips(outer: List<List<List<Xy>>>, rows: List<Pair<Long, JsonObject>>, srs: String): List<List<List<Xy>>> {
        if (rows.size < 2 || outer.isEmpty()) return emptyList()
        val round = Crs.transform(listOf(polygon(outer.maxBy { it.first().size })), srs, Crs.LONGITUDE_LATITUDE).single()?.let(Shapes::box) ?: return emptyList()
        val metric = localMetres((round.minX + round.maxX) / 2, (round.minY + round.maxY) / 2)
        val ground = Crs.transform(outer.map(::polygon), srs, metric).filterNotNull()
        val areas = Crs.transform(rows.map { it.second }, srs, metric)
        val files = List(4) { File.createTempFile("geocrew-strip", ".gpkg").also { f -> f.delete() } }
        val (whole, small, back, lost) = files
        try {
            write(whole, metric, ground.mapIndexed { i, g -> i.toLong() to g })
            gdal(grown(whole, WORK_LAYER, -STRIP / 2, small, WORK_LAYER))
            // Out by a hair more, so that straight edges are met again.
            gdal(grown(small, WORK_LAYER, STRIP / 2 + 0.01, back, WORK_LAYER))
            gdal(algebraArgs("erase", whole, back, null, lost, "made"))
            val edges = areas.map { g -> Shapes.areas(g).flatten().let { r -> (Shapes.box(r.flatten()) ?: Box(0.0, 0.0, 0.0, 0.0)) to r } }
            val found = read(lost).flatMap { Shapes.areas(it.geometry) }.filter { rings ->
                LongWork.check()
                val along = HashMap<Int, Double>()
                for (ring in rings) ring.zipWithNext { a, b ->
                    val m = Xy((a.x + b.x) / 2, (a.y + b.y) / 2)
                    val whose = edges.indices.firstOrNull { i -> edges[i].let { (box, rs) -> m.x >= box.minX - NEAR && m.x <= box.maxX + NEAR && m.y >= box.minY - NEAR && m.y <= box.maxY + NEAR && rs.any { r -> on(m, r) } } }
                    if (whose != null) along.merge(whose, hypot(b.x - a.x, b.y - a.y), Double::plus)
                }
                along.values.count { it >= ALONG } >= 2
            }
            return Crs.transform(found.map(::polygon), metric, srs).flatMap { Shapes.areas(it) }
        } finally {
            files.forEach { it.delete() }
        }
    }

    private fun grown(from: File, layer: String, metres: Double, to: File, name: String): Array<String> =
        arrayOf("vector", "buffer", "--distance=${metresArg(metres)}", "--input-layer", layer, "--output-format", "GPKG", "--output-layer", name, from.path, to.path)

    // Whether [p] is on [ring], but for a few centimetres.
    private fun on(p: Xy, ring: List<Xy>): Boolean = (1 until ring.size).any { i -> away(p, ring[i - 1], ring[i]) <= NEAR }

    // Those of [shapes] of [least] square metres or more, the largest first: which it is, its size and its box in degrees.
    private fun measured(shapes: List<JsonObject?>, srs: String, each: (Int, Double, List<Double>?) -> Unit) {
        val placed = Crs.transform(shapes, srs, Crs.LONGITUDE_LATITUDE)
        val sizes = placed.map { g -> Shapes.areas(g).sumOf { Areas.area(it) } }
        for (i in shapes.indices.filter { sizes[it] >= maxOf(least, TOUCHING) }.sortedByDescending { sizes[it] }) each(i, sizes[i], Shapes.box(placed[i])?.list())
    }

    private fun write(file: File, srs: String, rows: List<Pair<Long, JsonObject>>) = VectorDataset.create(file.path, "GPKG").use { ds ->
        ds.createLayer(WORK_LAYER, "GEOMETRY", srs, """[{"name": "$FID", "type": "integer"}]""")
        ds.begin()
        for ((fid, g) in rows) {
            LongWork.check()
            ds.add(WORK_LAYER, buildJsonObject { put("geometry", g); put("properties", buildJsonObject { put(FID, fid) }) }.toString())
        }
        ds.commit()
    }

    private fun read(file: File): List<Feature> = if (!file.exists()) emptyList() else VectorDataset.open(file.path, update = false, wal = false).use { packedFeatures(it.features("made")) }
    private fun id(f: Feature, field: String): Long? = (f.properties[field] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.let { it.longOrNull ?: it.contentOrNull?.toDoubleOrNull()?.toLong() }

    private fun polygon(rings: List<List<Xy>>): JsonObject = buildJsonObject {
        put("type", "Polygon")
        put("coordinates", JsonArray(rings.map { r -> JsonArray(r.map { JsonArray(listOf(JsonPrimitive(it.x), JsonPrimitive(it.y))) }) }))
    }

    private fun Box.list() = listOf(minX, minY, maxX, maxY)

    private fun ground(layer: Project.Layer): Within? {
        val srs = layer.srs ?: throw NoCrs("${layer.name} does not say its CRS")
        val areas = Crs.transform(project.target(layer.name).store.packed().map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE).flatMap { Shapes.areas(it) }
        if (areas.isEmpty()) throw NotAreas("${layer.name} holds no areas")
        return Within(areas)
    }

    /** The ground of [areas] (in degrees), told in metres near its middle. */
    private class Within(areas: List<List<List<Xy>>>) {
        private val middle = checkNotNull(Shapes.box(areas.flatten().flatten())).let { Xy((it.minX + it.maxX) / 2, (it.minY + it.maxY) / 2) }
        private val wide = METRES * cos(Math.toRadians(middle.y))
        private fun metres(p: Xy) = Xy((p.x - middle.x) * wide, (p.y - middle.y) * METRES)
        private val areas = areas.map { rings -> rings.map { r -> r.map(::metres) } }

        /** How far the farthest corner of [g], or middle between two, lies outside, in metres; 0 for none. */
        fun beyond(g: JsonObject): Double {
            val rows = if (Shapes.kind(g) == Shapes.AREA) Shapes.areas(g).flatten() else Shapes.lines(g)
            val places = Shapes.points(g) + rows.flatten() + rows.flatMap { r -> r.zipWithNext { a, b -> Xy((a.x + b.x) / 2, (a.y + b.y) / 2) } }
            return places.maxOfOrNull { p -> metres(p).let { m -> if (Shapes.inAreas(m, areas)) 0.0 else edge(m) } } ?: 0.0
        }

        private fun edge(p: Xy): Double = areas.minOf { rings -> rings.minOf { r -> r.zipWithNext { a, b -> away(p, a, b) }.minOrNull() ?: Double.MAX_VALUE } }

    }

    companion object {
        /** Why something was not looked at: the layer has no field for it, says no CRS, has shapes that are not valid, or more areas than are laid over each other here. */
        const val NO_FIELD = "no_field"
        const val NO_CRS = "no_crs"
        const val INVALID = "invalid_shapes"
        const val TOO_MANY = "too_many"

        /** The most areas of a layer laid over each other: more take minutes, and cannot be stopped on the way. */
        const val MOST_AREAS = 3_000

        // How far [p] is from the line between [a] and [b].
        private fun away(p: Xy, a: Xy, b: Xy): Double {
            val dx = b.x - a.x
            val dy = b.y - a.y
            val long = dx * dx + dy * dy
            val t = if (long == 0.0) 0.0 else (((p.x - a.x) * dx + (p.y - a.y) * dy) / long).coerceIn(0.0, 1.0)
            return hypot(p.x - a.x - t * dx, p.y - a.y - t * dy)
        }

        // Neighbours that share an edge lie over each other by nothing, or by what rounding makes of it, in square metres.
        private const val TOUCHING = 0.01

        // A strip left open between two areas: the widest looked for, how long each has to run along it, and how close to an edge is on it, in metres.
        private const val STRIP = 10.0
        private const val ALONG = 20.0
        private const val NEAR = 0.05

        // A metre: less is how finely a point was set, or two CRSs differ.
        private const val LEAST_OUTSIDE = 1.0
        private const val METRES = 111_195.0
        private const val FID = "of_fid"

        /** The field points of a layer with [columns] are called by: [asked] when it has it, else what a template calls it. */
        fun nameOf(columns: List<String>, asked: String?): String? = asked?.takeIf { it in columns } ?: Templates.all.firstNotNullOfOrNull { it.column(Templates.NAME, columns) }
    }
}
