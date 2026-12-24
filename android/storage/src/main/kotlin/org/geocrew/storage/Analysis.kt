package org.geocrew.storage

import java.io.File
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.FieldType
import org.geocrew.core.edit.packedFeatures
import org.geocrew.core.project.Limits
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Places
import org.geocrew.core.project.ProjectFormat
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.nativelib.VectorDataset

/** The widest buffer, in metres: beyond it a local projection bends too far to measure by. */
const val MAX_BUFFER_METRES = 100_000.0

/** A failure: the layer has no saved feature with a position, or none that will do, for the reason [code] gives ([AnalysisActions.FAILURES]). */
class NothingToMeasure(message: String, val code: String = AnalysisActions.NOTHING) : Exception(message)

/** A failure: [layer] reaches more than [Places.MAX_FROM_CENTRE] from its centre, too wide to measure in one local projection. */
class TooWide(val layer: String) : Exception("$layer reaches more than ${(Places.MAX_FROM_CENTRE / 1000).toInt()} km from its middle")

/**
 * What a tool made: the new [layer], and how many saved features of the
 * layer it worked on were left out of it ([leftOut]) and why ([why], one of
 * [ToolResult]'s codes); [more] are further layers it made besides [layer].
 */
data class Made(val layer: Project.Layer, val leftOut: Int = 0, val why: String? = null, val more: List<Project.Layer> = emptyList())

/**
 * A projection in metres centred on [longitude], [latitude], where distances
 * from the centre are true and others nearly so across a field area: the
 * azimuthal equidistant on the WGS84 ellipsoid.
 */
fun localMetres(longitude: Double, latitude: Double): String =
    String.format(Locale.ROOT, "+proj=aeqd +lat_0=%.8f +lon_0=%.8f +x_0=0 +y_0=0 +ellps=WGS84 +units=m +no_defs", latitude, longitude)

/** A distance in metres as GDAL takes it: to the millimetre. */
fun metresArg(metres: Double): String = String.format(Locale.ROOT, "%.3f", metres)

/** Runs GDAL with [args] for a tool, which cannot stop it: when the user has asked it to stop, it does as soon as GDAL is done. */
internal fun gdal(args: Array<String>): String {
    LongWork.check()
    return GeoCrewNative.run(args).also { LongWork.check() }
}

/** The layer [copyOut] writes the features to work on into: a name GDAL reads as one layer, whatever the layer's own name (a comma in it, say). */
const val WORK_LAYER = "work"

/**
 * Writes [features] (geometry and values) of [layer] of [project], with the
 * layer's fields, geometry type and CRS, into a new GeoPackage [file] as
 * layer [WORK_LAYER] (of [geometry] and in [srs] when given), for GDAL to work on. GDAL reads a comma in a layer's
 * name as two layers, and a tool should not see what it leaves out.
 */
internal fun copyOut(project: Project, layer: Project.Layer, features: List<Pair<JsonObject?, Map<String, JsonElement>>>, file: File, geometry: String? = null, srs: String? = null) {
    val store = project.target(layer.name).store
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    val kept = fields.map { it.name }.toSet()
    VectorDataset.create(file.path, "GPKG").use { ds ->
        ds.createLayer(WORK_LAYER, geometry ?: layer.geometry ?: "GEOMETRY", srs ?: layer.srs, described)
        ds.begin()
        for ((geometry, properties) in features) {
            LongWork.check()
            ds.add(WORK_LAYER, buildJsonObject {
                put("geometry", geometry ?: JsonNull)
                put("properties", JsonObject(properties.filterKeys { it in kept }))
            }.toString())
        }
        ds.commit()
    }
}

/**
 * GDAL's pipeline that reads layer [WORK_LAYER] of [source], takes it into
 * [metric], runs [step] there (a pipeline step and its arguments, in
 * metres), and writes it back in [srs] into layer [out] of [made].
 */
fun inMetresArgs(source: File, metric: String, step: Array<String>, srs: String, made: File, out: String): Array<String> =
    arrayOf(
        "vector", "pipeline",
        "read", "--input-layer", WORK_LAYER, source.path,
        "!", "reproject", "--dst-crs", metric,
        "!",
    ) + step + arrayOf(
        "!", "reproject", "--dst-crs", srs,
        "!", "write", "--output-format", "GPKG", "--output-layer", out, made.path,
    )

/** The steps that buffer by [metres]: the step keeps the layer's own geometry type (points, say), and what it makes is areas. */
fun bufferStep(metres: Double): Array<String> =
    arrayOf("buffer", "--distance", metresArg(metres), "!", "set-geom-type", "--layer-only", "--geometry-type", "POLYGON")

/**
 * Adds to [project] a new layer [name] of areas: the saved features of
 * [layer], each grown by [metres] all round (a point a circle, a line a band),
 * with its values. Measured in metres whatever the layer's CRS, in a
 * projection centred on the layer ([inMetres]). Like an imported layer it is
 * saved at once and not undone.
 */
fun bufferLayer(project: Project, layer: String, metres: Double, name: String): Made {
    require(metres >= AnalysisActions.MIN_METRES && metres <= MAX_BUFFER_METRES) { "the distance is at least a millimetre and at most ${MAX_BUFFER_METRES.toInt()} metres" }
    return inMetres(project, layer, name, bufferStep(metres))
}

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] with
 * [step] of GDAL's vector pipeline run on them in metres, with their values.
 * The projection is centred on the median of the features' places (so one
 * far off does not move it); a layer reaching more than
 * [Places.MAX_FROM_CENTRE] from there is refused ([TooWide]), as is one with
 * no feature with a position ([NothingToMeasure]). Features with no position
 * are left out and counted. Like an imported layer it is saved at once and
 * not undone.
 */
internal fun inMetres(project: Project, layer: String, name: String, step: Array<String>): Made {
    val frame = frameOf(project, layer)
    val work = File.createTempFile("geocrew-work", ".gpkg").also { it.delete() }
    val made = File.createTempFile("geocrew-${step.first()}", ".gpkg").also { it.delete() }
    try {
        copyOut(project, frame.own, frame.kept.map { f -> f.geometry to f.properties }, work)
        // GDAL cuts in two what it takes back across the 180th meridian: there it leaves that to this.
        val across = Across180.isOn
        gdal(inMetresArgs(work, frame.metric, step, if (across) frame.metric else frame.srs, made, "made"))
        val added = VectorDataset.open(made.path, update = false, wal = false).use { ds ->
            if (across) takeBack(project, ds, "made", layer, frame.metric, frame.srs, name) else takeMade(project, ds, "made", name)
        }
        return Made(added, frame.leftOut, if (frame.leftOut > 0) ToolResult.EMPTY else null)
    } finally {
        work.delete()
        made.delete()
    }
}

/**
 * Takes [made], the layer of [ds] a tool made, into [project] as new layer
 * [name] (numbered when taken), as an import does. Refused ([TooManyVertices])
 * when it holds more than one layer may ([Limits]). From here on the tool
 * cannot be stopped ([LongWork.last]): its layer comes to be whole, and any
 * others it makes with it.
 */
internal fun takeMade(project: Project, ds: VectorDataset, made: String, name: String): Project.Layer {
    val size = sizeOf(ds, made)
    if (size.features > Limits.FEATURES) throw TooManyVertices(size.features)
    if (size.vertices > Limits.VERTICES) throw TooManyVertices(size.vertices)
    LongWork.last()
    return project.importLayer(ds, made, project.freeLayerName(name), shape = { Across180.back(it) })
}

/** As [takeMade], for a layer made of [layer]'s features in CRS [from]: in [srs], its lines and areas in one piece across the 180th meridian. */
internal fun takeBack(project: Project, ds: VectorDataset, made: String, layer: String, from: String, srs: String, name: String): Project.Layer {
    val features = packedFeatures(ds.features(made))
    val back = Crs.transform(features.map { it.geometry }, from, srs)
    val fields = project.target(layer).store.fields.filter { it.type != FieldType.OTHER }
    val type = Json.parseToJsonElement(ds.layerInfo(made)).jsonObject["geometryType"]?.jsonPrimitive?.contentOrNull
    return importRows(project, type ?: "GEOMETRY", srs, fields, features.mapIndexed { i, f -> back[i] to f.properties }, name)
}

/**
 * The features of [layer] a tool works on: the saved ones that its filter
 * lets through, as the map and an export show it ([LayerFilters.saved]).
 * Every tool reads each layer it is given by this. Refused when the filter
 * cannot be used ([BadFilter]) and when it lets none of the layer's features
 * through ([AnalysisActions.FILTERED_OUT]); a layer with no feature at all
 * gives none. In a team's online project, for a layer of this phone's own,
 * without what may not be kept ([Kept]).
 */
internal fun savedFeatures(project: Project, layer: String): List<Feature> {
    LongWork.check()
    val saved = LayerFilters.saved(project, layer)
    LongWork.check()
    if (saved.isEmpty() && project.count(layer) > 0) throw NothingToMeasure("the filter of $layer lets no feature through", AnalysisActions.FILTERED_OUT)
    val kept = Kept.of(project, layer, saved.mapTo(HashSet()) { it.fid })
    val features = if (kept.size < saved.size) saved.filter { it.fid in kept } else saved
    val srs = project.layers.firstOrNull { it.name == layer }?.srs ?: return features
    val shapes = Across180.east(features.map { it.geometry }, srs)
    return features.mapIndexed { i, f -> if (shapes[i] === f.geometry) f else f.copy(geometry = shapes[i]) }
}

/**
 * This failure, that [layer], of [features], holds none of the shapes a tool
 * works on; but [NothingToMeasure] when it is a layer of them ([kind]: POINT,
 * LINE or POLYGON), or of any, whose features have no shape at all: what is
 * to be put right there is the features, not the choice of the layer.
 */
internal fun Exception.orNoShapes(layer: Project.Layer, features: List<Feature>, kind: String): Exception {
    val declared = layer.geometry?.uppercase() ?: "GEOMETRY"
    val hollow = (kind in declared || "GEOMETRY" in declared) && features.none { Places.positions(it.geometry).isNotEmpty() }
    return if (hollow) NothingToMeasure("${layer.name} has no feature with a position") else this
}

/**
 * The saved features of layer [own] (in CRS [srs]), those of them with a
 * position ([kept], the others are [leftOut]), and [metric]: a projection in
 * metres centred on the median of their places ([localMetres]).
 */
internal class Frame(val own: Project.Layer, val srs: String, val features: List<Feature>, val kept: List<Feature>, val metric: String) {
    val leftOut: Int get() = features.size - kept.size
}

/**
 * The [Frame] of [layer] of [project]: refused for a layer that does not say
 * its CRS ([NoCrs]), that has no feature with a position
 * ([NothingToMeasure]) or that reaches more than [Places.MAX_FROM_CENTRE]
 * from the median of its places ([TooWide]).
 */
internal fun frameOf(project: Project, layer: String): Frame {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val features = savedFeatures(project, layer)
    val places = Crs.transform(features.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE)
    // A feature PROJ cannot take to longitude and latitude counts as one with no position.
    val kept = features.zip(places).filter { (_, p) -> Places.positions(p).isNotEmpty() }
    if (kept.isEmpty()) throw NothingToMeasure("$layer has no feature with a position")
    val (longitude, latitude) = Places.centre(kept.map { it.second })!!
    if (Places.farthest(places, longitude to latitude) > Places.MAX_FROM_CENTRE) throw TooWide(layer)
    return Frame(own, srs, features, kept.map { it.first }, localMetres(longitude, latitude))
}
