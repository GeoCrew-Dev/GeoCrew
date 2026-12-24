package org.geocrew.storage

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.action.ToolResult
import org.geocrew.core.project.Attitudes
import org.geocrew.core.project.BadFunction
import org.geocrew.core.project.Contours
import org.geocrew.core.project.FieldStats
import org.geocrew.core.project.Grid
import org.geocrew.core.project.Limits
import org.geocrew.core.project.Lines
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Numbers
import org.geocrew.core.project.Offsets
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.Voronoi

/**
 * What a tool calls the layer it makes when it is given no name: by the
 * layer (or raster) it comes [of] and the tool, in the phone's language
 * ("采样点_缓冲区", "samples_buffer"), at most as long as a name may be.
 * Named here alone: the app gives a name only when the user typed one.
 */
private fun named(of: String, tool: String, english: String): String =
    "${of}_${if (chinese()) AnalysisActions.CHINESE.getValue(tool) else english}".take(ProjectFormat.MAX_NAME)

/**
 * The analysis tools (ADR 0017): each makes a new layer of the open project
 * from the saved features its layers' filters let through ([savedFeatures])
 * or a raster, saved at once and not undone, as an
 * imported layer is. Each is only an algorithm and its [ActionSpec]; its form
 * is drawn from the spec's parameters (with the x- keys [ToolForm] reads)
 * and its menu group is in [GROUPS]. Each gives the project as
 * project.current describes it, with the new layer's name, how many features
 * were left out of it and why ([ToolResult]). In a team's online project it is
 * made of what this member may keep a copy of alone ([Kept]). Each can be stopped part way
 * ([LongWork]), which leaves the project as it was.
 */
class AnalysisActions(private val workspace: Workspace) {
    val actions: List<Action> = SPECS.map { spec ->
        // One that makes no layer is past stopping once it has its figures.
        Tool(spec) { p -> run(spec.id, p).also { if (it is ActionResult.Done) LongWork.last() } }
    }

    private fun run(id: String, p: JsonObject): ActionResult {
        val project = workspace.current ?: return ActionResult.Failed(NO_PROJECT, "no project is open")
        var savedOnly = false
        for (key in LAYER_KEYS) {
            val layer = (p[key] as? JsonPrimitive)?.contentOrNull ?: continue
            if (project.layers.none { it.name == layer }) return ActionResult.Failed(NO_LAYER, "there is no layer $layer")
            // Taking features out as they are saved needs no saving first; it says that it did ([ToolResult.SAVED_ONLY]).
            if (workspace.editing.isModified(layer)) if (id == EXTRACT) savedOnly = true else return ActionResult.Failed(UNSAVED, "save or discard the edits of $layer first")
        }
        (p["raster"] as? JsonPrimitive)?.contentOrNull?.let { raster ->
            if (project.rasters.none { it.name == raster }) return ActionResult.Failed(NO_LAYER, "there is no raster $raster")
        }
        val layers = LAYER_KEYS.mapNotNull { (p[it] as? JsonPrimitive)?.contentOrNull }
        val (result, teammates) = Kept.within(project, workspace.isOnline(project.name) && makesLayer(id, p)) {
            Across180.within(project, layers) { made(project, id, p, savedOnly) }
        }
        return if (teammates > 0 && result is ActionResult.Done) result.copy(output = withoutTeammates(result.output, teammates)) else result
    }

    // Whether tool [id] run with [p] makes a layer; the others give only figures to look at.
    private fun makesLayer(id: String, p: JsonObject) = id != FIELD_STATS && !(id == SUMMARIZE && p.text("how") == BY_FIELD)

    // [output] of a tool that was not given [count] features of teammates' ([Kept]): beside what else it left out, if anything.
    private fun withoutTeammates(output: JsonElement?, count: Int): JsonObject {
        val o = output as? JsonObject ?: JsonObject(emptyMap())
        val others = (o[ToolResult.LEFT_OUT] as? JsonPrimitive)?.intOrNull ?: 0
        return JsonObject(
            o + if (others > 0) mapOf(ToolResult.TEAMMATES to JsonPrimitive(count))
            else mapOf(ToolResult.LEFT_OUT to JsonPrimitive(count), ToolResult.WHY to JsonPrimitive(ToolResult.TEAMMATE)),
        )
    }

    private fun made(project: Project, id: String, p: JsonObject, savedOnly: Boolean): ActionResult {
        var estimate = false
        var torn = false
        val made = try {
            when (id) {
                BUFFER -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val metres = p.getValue("metres").jsonPrimitive.double
                    if (!(metres >= MIN_METRES && metres <= MAX_BUFFER_METRES)) {
                        return ActionResult.Failed(OUT_OF_RANGE, "metres is at least $MIN_METRES and at most ${MAX_BUFFER_METRES.toInt()}")
                    }
                    bufferLayer(project, layer, metres, p.text("name") ?: named(layer, id, "buffer"))
                }
                CLIP, ERASE, INTERSECT, UNION -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val area = p.getValue("area").jsonPrimitive.content
                    val tool: (Project, String, String, String) -> Made = when (id) {
                        CLIP -> ::clipLayer
                        ERASE -> ::eraseLayer
                        INTERSECT -> ::intersectLayer
                        else -> ::unionLayer
                    }
                    tool(project, layer, area, p.text("name") ?: named(layer, id, "${id.substringAfter('.')}"))
                }
                MERGE -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val other = p.getValue("other").jsonPrimitive.content
                    if (layer == other) return ActionResult.Failed(SAME_LAYER, "a layer cannot be merged with itself")
                    mergeLayers(project, layer, other, p.text("name") ?: named(layer, id, "merge"))
                }
                LOCATION_JOIN -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val area = p.getValue("area").jsonPrimitive.content
                    val matchedOnly = (p["matched_only"] as? JsonPrimitive)?.booleanOrNull ?: false
                    locationJoinLayer(project, layer, area, p.text("name") ?: named(layer, id, "join"), matchedOnly)
                }
                FIELD_JOIN -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val other = p.getValue("other").jsonPrimitive.content
                    val matchedOnly = (p["matched_only"] as? JsonPrimitive)?.booleanOrNull ?: false
                    fieldJoinLayer(
                        project, layer, p.getValue("field").jsonPrimitive.content, other, p.getValue("other_field").jsonPrimitive.content,
                        p.text("name") ?: named(layer, id, "join"), matchedOnly,
                    )
                }
                SIMPLIFY, DENSIFY -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val metres = p.getValue("metres").jsonPrimitive.double
                    if (!(metres >= MIN_METRES && metres <= MAX_BUFFER_METRES)) {
                        return ActionResult.Failed(OUT_OF_RANGE, "metres is at least $MIN_METRES and at most ${MAX_BUFFER_METRES.toInt()}")
                    }
                    val tool = if (id == SIMPLIFY) ::simplifyLayer else ::densifyLayer
                    tool(project, layer, metres, p.text("name") ?: named(layer, id, "${id.substringAfter('.')}"))
                }
                SMOOTH -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val times = (p["times"] as? JsonPrimitive)?.intOrNull ?: 2
                    if (times !in 1..Lines.MAX_SMOOTH_TIMES) return ActionResult.Failed(OUT_OF_RANGE, "times is 1 to ${Lines.MAX_SMOOTH_TIMES}")
                    smoothLayer(project, layer, times, p.text("name") ?: named(layer, id, "smooth"))
                }
                CENTRES -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val onFeature = (p["on_feature"] as? JsonPrimitive)?.booleanOrNull ?: false
                    centresLayer(project, layer, onFeature, p.text("name") ?: named(layer, id, "centres"))
                }
                AREA_TO_LINE -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    edgesLayer(project, layer, p.text("name") ?: named(layer, id, "lines"))
                }
                LINE_TO_AREA -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    ringsLayer(project, layer, p.text("name") ?: named(layer, id, "areas"))
                }
                POINTS_TO_LINE -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    pointsToLineLayer(project, layer, p.text("order_by"), p.text("group_by"), p.text("name") ?: named(layer, id, "line"))
                }
                VERTICES -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val endsOnly = (p["ends_only"] as? JsonPrimitive)?.booleanOrNull ?: false
                    verticesLayer(project, layer, endsOnly, p.text("name") ?: named(layer, id, "vertices"))
                }
                SPLIT_LINES -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val how = p.text("how") ?: SPLIT_LENGTH
                    if (how !in listOf(SPLIT_LENGTH, SPLIT_POINTS, SPLIT_SEGMENTS)) return ActionResult.Failed(OUT_OF_RANGE, "how is length, points or segments")
                    val metres = (p["metres"] as? JsonPrimitive)?.doubleOrNull ?: 100.0
                    val within = (p["within"] as? JsonPrimitive)?.doubleOrNull ?: 5.0
                    if (how == SPLIT_LENGTH && !(metres >= MIN_METRES && metres <= MAX_BUFFER_METRES)) {
                        return ActionResult.Failed(OUT_OF_RANGE, "metres is at least $MIN_METRES and at most ${MAX_BUFFER_METRES.toInt()}")
                    }
                    if (how == SPLIT_POINTS && !(within >= 0 && within <= MAX_BUFFER_METRES)) {
                        return ActionResult.Failed(OUT_OF_RANGE, "within is 0 to ${MAX_BUFFER_METRES.toInt()}")
                    }
                    val points = p.text("points")
                    if (how == SPLIT_POINTS && points == null) return ActionResult.Failed(NOT_PICKED, "points names the layer of points to cut at")
                    splitLinesLayer(project, layer, how, metres, points, within, p.text("name") ?: named(layer, id, "split"))
                }
                BOUNDS -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val how = p.text("how") ?: BOUNDS_BOX
                    if (how !in listOf(BOUNDS_BOX, BOUNDS_ROTATED, BOUNDS_HULL, BOUNDS_CIRCLE)) {
                        return ActionResult.Failed(OUT_OF_RANGE, "how is box, rotated, hull or circle")
                    }
                    val whole = (p["whole"] as? JsonPrimitive)?.booleanOrNull ?: false
                    boundsLayer(project, layer, how, whole, p.text("name") ?: named(layer, id, "$how"))
                }
                MOVE -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    fun number(key: String, default: Double) = (p[key] as? JsonPrimitive)?.doubleOrNull ?: default
                    val east = number("east", 0.0)
                    val north = number("north", 0.0)
                    val degrees = number("degrees", 0.0)
                    val scale = number("scale", 1.0)
                    if (!(kotlin.math.abs(east) <= MAX_BUFFER_METRES && kotlin.math.abs(north) <= MAX_BUFFER_METRES)) {
                        return ActionResult.Failed(OUT_OF_RANGE, "east and north are at most ${MAX_BUFFER_METRES.toInt()} either way")
                    }
                    if (!(degrees >= -360 && degrees <= 360)) return ActionResult.Failed(OUT_OF_RANGE, "degrees is -360 to 360")
                    if (!(scale > 0 && scale <= MAX_SCALE)) return ActionResult.Failed(OUT_OF_RANGE, "scale is more than 0 and at most $MAX_SCALE")
                    val aboutLayer = (p["about_layer"] as? JsonPrimitive)?.booleanOrNull ?: false
                    moveLayer(project, layer, east, north, degrees, scale, aboutLayer, p.text("name") ?: named(layer, id, "moved"))
                }
                THIESSEN -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    thiessenLayer(project, layer, p.text("name") ?: named(layer, id, "thiessen"))
                }
                GRID -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val metres = p.getValue("metres").jsonPrimitive.double
                    if (!(metres >= MIN_METRES && metres <= MAX_BUFFER_METRES)) {
                        return ActionResult.Failed(OUT_OF_RANGE, "metres is at least $MIN_METRES and at most ${MAX_BUFFER_METRES.toInt()}")
                    }
                    gridLayer(project, layer, metres, p.text("name") ?: named(layer, id, "grid"))
                }
                SINGLE_PARTS -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    singlePartsLayer(project, layer, p.text("name") ?: named(layer, id, "single"))
                }
                PARALLEL -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val metres = p.getValue("metres").jsonPrimitive.double
                    if (!(metres >= MIN_METRES && metres <= MAX_BUFFER_METRES)) {
                        return ActionResult.Failed(OUT_OF_RANGE, "metres is at least $MIN_METRES and at most ${MAX_BUFFER_METRES.toInt()}")
                    }
                    val side = p.text("side") ?: SIDE_BOTH
                    if (side !in listOf(SIDE_LEFT, SIDE_RIGHT, SIDE_BOTH)) return ActionResult.Failed(OUT_OF_RANGE, "side is left, right or both")
                    parallelLayer(project, layer, metres, side, p.text("name") ?: named(layer, id, "parallel"))
                }
                CHECK_GEOMETRY -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    checkGeometryLayer(project, layer, p.text("name") ?: named(layer, id, "problems"))
                }
                REPAIR_GEOMETRY -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    repairGeometryLayer(project, layer, p.text("name") ?: named(layer, id, "valid"))
                }
                FILL_HOLES, DROP_SMALL -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val below = (p["below"] as? JsonPrimitive)?.doubleOrNull
                    if (below != null && !(below > 0 && below <= MAX_AREA_SQUARE_METRES) || below == null && id == DROP_SMALL) {
                        return ActionResult.Failed(OUT_OF_RANGE, "below is more than 0 and at most ${MAX_AREA_SQUARE_METRES.toInt()} m²")
                    }
                    if (id == FILL_HOLES) fillHolesLayer(project, layer, below, p.text("name") ?: named(layer, id, "filled"))
                    else dropSmallAreasLayer(project, layer, below!!, p.text("name") ?: named(layer, id, "large"))
                }
                FIELD_STATS -> {
                    val stats = fieldStatsOf(project, p.getValue("layer").jsonPrimitive.content, p.getValue("field").jsonPrimitive.content)
                    return ActionResult.Done(JsonObject(workspace.about() + figures(stats)))
                }
                SUMMARIZE -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val how = p.text("how") ?: BY_AREA
                    if (how !in listOf(BY_AREA, BY_FIELD)) return ActionResult.Failed(OUT_OF_RANGE, "how is area or field")
                    if (how == BY_FIELD) {
                        val field = p.text("group_by") ?: return ActionResult.Failed(NOT_PICKED, "group_by names the field to count by")
                        return ActionResult.Done(JsonObject(workspace.about() + classes(fieldStatsOf(project, layer, field, MAX_COUNTED_CLASSES))))
                    }
                    val area = p.text("area") ?: return ActionResult.Failed(NOT_PICKED, "area names the layer of areas to count in")
                    countInAreasLayer(project, layer, area, p.text("sum"), p.text("name") ?: named(area, id, "counts"))
                }
                NEAREST -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val other = p.getValue("other").jsonPrimitive.content
                    if (layer == other) return ActionResult.Failed(SAME_LAYER, "a layer's nearest is looked for in another layer")
                    nearestLayer(project, layer, other, p.text("name") ?: named(layer, id, "nearest"))
                }
                CLUSTER -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val metres = p.getValue("metres").jsonPrimitive.double
                    val least = (p["least"] as? JsonPrimitive)?.intOrNull ?: 3
                    if (!(metres > 0 && metres <= MAX_CLUSTER_METRES)) return ActionResult.Failed(OUT_OF_RANGE, "metres is more than 0 and at most ${MAX_CLUSTER_METRES.toInt()}")
                    if (least !in 1..MAX_CLUSTER_POINTS) return ActionResult.Failed(OUT_OF_RANGE, "least is 1 to $MAX_CLUSTER_POINTS")
                    val (made, clusters) = clusterLayer(project, layer, metres, least, p.text("name") ?: named(layer, id, "clusters"))
                    return ActionResult.Done(
                        JsonObject(workspace.about() + result(made) + (ToolResult.FIGURES to JsonObject(mapOf("clusters" to JsonPrimitive(clusters.toString()))))),
                    )
                }
                POINTS_ALONG -> {
                    val metres = p.getValue("metres").jsonPrimitive.double
                    if (!(metres > 0)) return ActionResult.Failed(OUT_OF_RANGE, "metres is more than 0")
                    val layer = p.getValue("layer").jsonPrimitive.content
                    pointsAlongLayer(project, layer, metres, p.text("name") ?: named(layer, id, "points"))
                }
                CHAINAGE -> {
                    val metres = p.getValue("metres").jsonPrimitive.double
                    if (!(metres >= 0 && metres.isFinite())) return ActionResult.Failed(OUT_OF_RANGE, "metres is 0 or more")
                    val layer = p.getValue("layer").jsonPrimitive.content
                    pointAtChainageLayer(project, layer, metres, p.text("name") ?: named(layer, id, "chainage"))
                }
                SNAP -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val other = p.getValue("other").jsonPrimitive.content
                    if (layer == other) return ActionResult.Failed(SAME_LAYER, "points are put on another layer's lines")
                    snapToLineLayer(project, layer, other, p.text("name") ?: named(layer, id, "on_line"))
                }
                CROSSINGS -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    lineCrossingsLayer(project, layer, p.text("other")?.takeIf { it != layer }, p.text("name") ?: named(layer, id, "crossings"))
                }
                PUSH -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    // What is given that does not count (bearing_by, distance_by) is as if it were not.
                    val bearing = (p["bearing"] as? JsonPrimitive)?.doubleOrNull.takeIf { p.text("bearing_by") != BY_FIELD }
                    val bearingField = p.text("bearing_field").takeIf { p.text("bearing_by") != BY_VALUE }
                    val distance = (p["distance"] as? JsonPrimitive)?.doubleOrNull.takeIf { p.text("distance_by") != BY_FIELD }
                    val distanceField = p.text("distance_field").takeIf { p.text("distance_by") != BY_VALUE }
                    if (bearing == null && bearingField == null) return ActionResult.Failed(NOT_GIVEN, "bearing or bearing_field says which way")
                    if (distance == null && distanceField == null) return ActionResult.Failed(NOT_GIVEN, "distance or distance_field says how far")
                    if (distance != null && !(distance >= 0 && distance <= MAX_PUSH_METRES)) {
                        return ActionResult.Failed(OUT_OF_RANGE, "distance is 0 to ${MAX_PUSH_METRES.toInt()}")
                    }
                    val asLine = (p["as_line"] as? JsonPrimitive)?.booleanOrNull ?: false
                    pushPointsLayer(project, layer, bearing, bearingField, distance, distanceField, asLine, p.text("name") ?: named(layer, id, "pushed"))
                }
                LINE_LENGTH -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val area = p.getValue("area").jsonPrimitive.content
                    if (layer == area) return ActionResult.Failed(SAME_LAYER, "lines are measured in another layer's areas")
                    lineLengthInAreasLayer(project, layer, area, p.text("name") ?: named(area, id, "line_length"))
                }
                ELLIPSE -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    ellipseLayers(project, layer, p.text("group_by"), p.text("name") ?: named(layer, id, "ellipse"))
                }
                MEASURE -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    measureLayer(project, layer, p.text("name") ?: named(layer, id, "measured"))
                }
                DEDUPE -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val sameValues = (p["same_values"] as? JsonPrimitive)?.booleanOrNull ?: true
                    dedupeLayer(project, layer, sameValues, p.text("name") ?: named(layer, id, "unique"))
                }
                REPROJECT -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val srs = p.getValue("srs").jsonPrimitive.content.trim()
                    val code = Regex("^[A-Za-z]+:(\\w+)$").find(srs)?.groupValues?.get(1) ?: "crs"
                    reprojectLayer(project, layer, srs, p.text("name") ?: named(layer, id, "$code"), p.text("really")).also { estimate = it.estimate; torn = it.torn }.made
                }
                EXTRACT -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val fids = (p["fids"] as? JsonArray)?.mapTo(HashSet()) { it.jsonPrimitive.content.toDouble().toLong() }
                    val condition = p.text("filter")
                    if (condition == null && fids == null) return ActionResult.Failed(NO_CONDITION, "filter or fids says which features")
                    extractLayer(project, layer, condition, fids, p.text("name") ?: named(layer, id, "extract"))
                }
                SPLIT_BY_FIELD -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    splitByFieldLayers(project, layer, p.getValue("field").jsonPrimitive.content, p.text("name") ?: layer)
                }
                CONTOUR -> {
                    val raster = p.getValue("raster").jsonPrimitive.content
                    val interval = p.getValue("interval").jsonPrimitive.double
                    if (!(interval > 0 && interval.isFinite())) return ActionResult.Failed(OUT_OF_RANGE, "interval is more than 0")
                    contourLayer(project, raster, interval, p.text("field") ?: if (chinese()) "高程" else "elevation", p.text("name") ?: named(raster, id, "contours"))
                }
                SAMPLE -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val raster = p.getValue("raster").jsonPrimitive.content
                    sampleLayer(project, layer, raster, p.text("field") ?: raster, p.text("name") ?: named(layer, id, "${raster}"))
                }
                SLOPE -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    slopeLayer(project, layer, p.getValue("raster").jsonPrimitive.content, p.text("name") ?: named(layer, id, "slope"))
                }
                PROFILE -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val raster = p.getValue("raster").jsonPrimitive.content
                    val metres = (p["metres"] as? JsonPrimitive)?.doubleOrNull ?: 10.0
                    if (!(metres > 0 && metres <= MAX_BUFFER_METRES)) {
                        return ActionResult.Failed(OUT_OF_RANGE, "metres is more than 0 and at most ${MAX_BUFFER_METRES.toInt()}")
                    }
                    profileLayer(project, layer, raster, metres, p.text("field") ?: raster, p.text("name") ?: named(layer, id, "profile"))
                }
                ZONAL -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    zonalLayer(project, layer, p.getValue("raster").jsonPrimitive.content, p.text("name") ?: named(layer, id, "heights"))
                }
                IDW -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val power = (p["power"] as? JsonPrimitive)?.doubleOrNull ?: 2.0
                    if (!(power >= MIN_IDW_POWER && power <= MAX_IDW_POWER)) {
                        return ActionResult.Failed(OUT_OF_RANGE, "power is from $MIN_IDW_POWER to $MAX_IDW_POWER")
                    }
                    val field = p.getValue("field").jsonPrimitive.content
                    idwLayer(project, layer, p.getValue("samples").jsonPrimitive.content, field, power, p.text("name") ?: named(layer, id, "idw"))
                }
                ROUTE -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    routeLayer(project, layer, p.getValue("raster").jsonPrimitive.content, p.text("name") ?: named(layer, id, "route"))
                }
                APPARENT_DIP -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val azimuth = (p["azimuth"] as? JsonPrimitive)?.doubleOrNull
                    if (azimuth == null || !(azimuth >= 0 && azimuth <= 360)) return ActionResult.Failed(OUT_OF_RANGE, "azimuth is from 0 to 360")
                    apparentDipLayer(
                        project, layer, p.getValue("dip_direction").jsonPrimitive.content, p.getValue("dip").jsonPrimitive.content,
                        azimuth, p.text("name") ?: named(layer, id, "apparent"),
                    )
                }
                ATTITUDE_MEAN -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    attitudeMeanLayer(
                        project, layer, p.getValue("dip_direction").jsonPrimitive.content, p.getValue("dip").jsonPrimitive.content,
                        p.text("by"), p.text("name") ?: named(layer, id, "mean"),
                    )
                }
                FOLD_AXIS -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    foldAxisLayer(
                        project, layer, p.getValue("dip_direction").jsonPrimitive.content, p.getValue("dip").jsonPrimitive.content,
                        p.text("by"), p.text("name") ?: named(layer, id, "hinge"),
                    )
                }
                OUTCROP -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val metres = (p["metres"] as? JsonPrimitive)?.doubleOrNull ?: OUTCROP_METRES
                    if (!(metres >= 10 && metres <= MAX_OUTCROP_METRES)) return ActionResult.Failed(OUT_OF_RANGE, "metres is from 10 to ${MAX_OUTCROP_METRES.toInt()}")
                    outcropLayer(
                        project, layer, p.getValue("dip_direction").jsonPrimitive.content, p.getValue("dip").jsonPrimitive.content,
                        p.getValue("raster").jsonPrimitive.content, metres, p.text("name") ?: named(layer, id, "outcrop"),
                    )
                }
                PLANE_THROUGH -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val byField = p.text("heights_by") == BY_FIELD
                    val raster = p.text("raster").takeIf { !byField }
                    val height = p.text("height_field").takeIf { byField }
                    if (raster == null && height == null) return ActionResult.Failed(NOT_PICKED, if (byField) "height_field names the field of the points' heights" else "raster names the DEM the points' heights are read from")
                    planeThroughLayer(project, layer, raster, height, p.text("by"), p.text("name") ?: named(layer, id, "attitude"))
                }
                RELIEF -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val metres = (p["metres"] as? JsonPrimitive)?.doubleOrNull ?: 100.0
                    if (!(metres > 0 && metres <= MAX_BUFFER_METRES)) {
                        return ActionResult.Failed(OUT_OF_RANGE, "metres is more than 0 and at most ${MAX_BUFFER_METRES.toInt()}")
                    }
                    reliefLayer(project, layer, p.getValue("raster").jsonPrimitive.content, metres, p.text("name") ?: named(layer, id, "relief"))
                }
                CLIMB -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val metres = (p["metres"] as? JsonPrimitive)?.doubleOrNull ?: 10.0
                    if (!(metres > 0 && metres <= MAX_BUFFER_METRES)) {
                        return ActionResult.Failed(OUT_OF_RANGE, "metres is more than 0 and at most ${MAX_BUFFER_METRES.toInt()}")
                    }
                    climbLayer(project, layer, p.getValue("raster").jsonPrimitive.content, metres, p.text("name") ?: named(layer, id, "climb"))
                }
                else -> return ActionResult.Failed(NO_TOOL, "there is no tool $id")
            }
        } catch (e: BadFilter) {
            return ActionResult.Failed(BAD_FILTER, e.message ?: "bad filter")
        } catch (e: BadCondition) {
            return ActionResult.Failed(e.code, e.message ?: "bad condition")
        } catch (e: TooWide) {
            return ActionResult.Failed(TOO_WIDE, e.message ?: "too wide")
        } catch (e: NothingToMeasure) {
            return ActionResult.Failed(e.code, e.message ?: "nothing to work on")
        } catch (e: NotAreas) {
            return ActionResult.Failed(NOT_AREAS, e.message ?: "no areas")
        } catch (e: NothingOutside) {
            return ActionResult.Failed(NOTHING_OUTSIDE, e.message ?: "nothing outside")
        } catch (e: NothingInside) {
            return ActionResult.Failed(NOTHING_INSIDE, e.message ?: "nothing inside")
        } catch (e: NotHeights) {
            return ActionResult.Failed(NOT_HEIGHTS, e.message ?: "not heights")
        } catch (e: NoContours) {
            return ActionResult.Failed(NO_CONTOURS, e.message ?: "no contours")
        } catch (e: TooManyVertices) {
            return ActionResult.Failed(TOO_MANY, e.message ?: "too many")
        } catch (e: TooManyPoints) {
            return ActionResult.Failed(TOO_MANY, e.message ?: "too many")
        } catch (e: TooManyPixels) {
            return ActionResult.Failed(TOO_MANY, e.message ?: "too many")
        } catch (e: NoHoles) {
            return ActionResult.Failed(NO_HOLES, e.message ?: "no hole")
        } catch (e: InvalidShapes) {
            return ActionResult.Failed(INVALID_SHAPES, e.message ?: "shapes that are not valid")
        } catch (e: NoSmallAreas) {
            return ActionResult.Failed(NO_SMALL, e.message ?: "no small area")
        } catch (e: NoPlanes) {
            return ActionResult.Failed(if (e.inLine) IN_LINE else TOO_FEW_FOR_A_PLANE, e.message ?: "no plane")
        } catch (e: OneLimb) {
            return ActionResult.Failed(ONE_LIMB, e.message ?: "one limb")
        } catch (e: NoDuplicates) {
            return ActionResult.Failed(NO_DUPLICATES, e.message ?: "no duplicates")
        } catch (e: AllValid) {
            return ActionResult.Failed(ALL_VALID, e.message ?: "nothing wrong")
        } catch (e: SameCrs) {
            return ActionResult.Failed(SAME_CRS, e.message ?: "the same CRS")
        } catch (e: UnknownCrs) {
            return ActionResult.Failed(UNKNOWN_CRS, e.message ?: "no such CRS")
        } catch (e: TooManyLayers) {
            return ActionResult.Failed(TOO_MANY_LAYERS, e.message ?: "too many layers")
        } catch (e: NotSameKind) {
            return ActionResult.Failed(NOT_SAME_KIND, e.message ?: "not the same kind")
        } catch (e: NotPoints) {
            return ActionResult.Failed(NOT_POINTS, e.message ?: "no points")
        } catch (e: NoMatch) {
            return ActionResult.Failed(NO_MATCH, e.message ?: "no match")
        } catch (e: MissingField) {
            return ActionResult.Failed(NO_FIELD, e.message ?: "no such field")
        } catch (e: Flat) {
            return ActionResult.Failed(e.code, e.message ?: "flat")
        } catch (e: NoLines) {
            return ActionResult.Failed(NO_LINES, e.message ?: "no lines")
        } catch (e: NotLines) {
            return ActionResult.Failed(NOT_LINES, e.message ?: "no lines or areas")
        } catch (e: NoCrs) {
            return ActionResult.Failed(NO_CRS, e.message ?: "no CRS")
        }
        val said = listOfNotNull(ToolResult.ESTIMATE.takeIf { estimate }, ToolResult.TORN.takeIf { torn }, ToolResult.SAVED_ONLY.takeIf { savedOnly }).associateWith { JsonPrimitive(true) }
        return ActionResult.Done(JsonObject(workspace.about() + result(made) + said))
    }

    private class Tool(override val spec: ActionSpec, private val body: (JsonObject) -> ActionResult) : Action {
        override suspend fun run(caller: Caller, params: JsonObject): ActionResult = body(params)
    }

    companion object {
        const val BUFFER = "analysis.buffer"
        const val CLIP = "analysis.clip"
        const val CONTOUR = "analysis.contour"
        const val SAMPLE = "analysis.sample"
        const val SLOPE = "analysis.slope"
        const val PROFILE = "analysis.profile"
        const val ZONAL = "analysis.zonal"
        const val CLIMB = "analysis.climb"
        const val RELIEF = "analysis.relief"
        const val IDW = "analysis.idw"
        const val ROUTE = "analysis.route"
        const val APPARENT_DIP = "analysis.apparent_dip"
        const val OUTCROP = "analysis.outcrop"
        const val PLANE_THROUGH = "analysis.plane_through_points"

        /** How far round a point its plane is followed, in metres: unless told, and at most, where the Earth's curve is still a few metres. */
        const val OUTCROP_METRES = 500.0
        const val MAX_OUTCROP_METRES = 10_000.0
        const val ATTITUDE_MEAN = "analysis.attitude_mean"
        const val FOLD_AXIS = "analysis.fold_axis"

        /** The least and greatest power of the distance an interpolation weighs by. */
        const val MIN_IDW_POWER = 0.5
        const val MAX_IDW_POWER = 5.0
        const val ERASE = "analysis.erase"
        const val INTERSECT = "analysis.intersect"
        const val UNION = "analysis.union"
        const val MERGE = "analysis.merge"
        const val LOCATION_JOIN = "analysis.join_location"
        const val FIELD_JOIN = "analysis.join_field"
        const val SIMPLIFY = "analysis.simplify"
        const val SMOOTH = "analysis.smooth"
        const val DENSIFY = "analysis.densify"
        const val CENTRES = "analysis.centres"
        const val AREA_TO_LINE = "analysis.area_to_line"
        const val LINE_TO_AREA = "analysis.line_to_area"
        const val POINTS_TO_LINE = "analysis.points_to_line"
        const val VERTICES = "analysis.vertices"
        const val SPLIT_LINES = "analysis.split_lines"
        const val BOUNDS = "analysis.bounds"
        const val MOVE = "analysis.move"
        const val THIESSEN = "analysis.thiessen"
        const val GRID = "analysis.grid"
        const val SINGLE_PARTS = "analysis.single_parts"
        const val SPLIT_BY_FIELD = "analysis.split_by_field"
        const val EXTRACT = "analysis.extract"
        const val REPROJECT = "analysis.reproject"
        const val PARALLEL = "analysis.parallel"
        const val CHECK_GEOMETRY = "analysis.check_geometry"
        const val REPAIR_GEOMETRY = "analysis.repair_geometry"
        const val FILL_HOLES = "analysis.fill_holes"
        const val DROP_SMALL = "analysis.drop_small"
        const val DEDUPE = "analysis.dedupe"
        const val FIELD_STATS = "analysis.field_stats"
        const val MEASURE = "analysis.measure"
        const val SUMMARIZE = "analysis.summarize"
        const val NEAREST = "analysis.nearest"
        const val CLUSTER = "analysis.cluster"
        const val ELLIPSE = "analysis.ellipse"
        const val LINE_LENGTH = "analysis.line_length"
        const val POINTS_ALONG = "analysis.points_along"
        const val CHAINAGE = "analysis.chainage"
        const val SNAP = "analysis.snap_to_line"
        const val CROSSINGS = "analysis.line_crossings"
        const val PUSH = "analysis.bearing_distance"

        /** What each tool that makes a layer is called in Chinese, as in the app's menu: its layer goes by it. */
        val CHINESE: Map<String, String> = mapOf(
            BUFFER to "缓冲区",
            CLIP to "裁剪",
            ERASE to "擦除",
            INTERSECT to "相交",
            UNION to "联合",
            MERGE to "合并图层",
            LOCATION_JOIN to "按位置连接",
            FIELD_JOIN to "按字段连接",
            SIMPLIFY to "简化",
            SMOOTH to "平滑",
            DENSIFY to "加密折点",
            CENTRES to "转中心点",
            AREA_TO_LINE to "面转线",
            LINE_TO_AREA to "线转面",
            POINTS_TO_LINE to "点连成线",
            VERTICES to "提取折点",
            SPLIT_LINES to "切分线",
            BOUNDS to "外框",
            MOVE to "平移旋转缩放",
            THIESSEN to "泰森多边形",
            GRID to "生成网格",
            SINGLE_PARTS to "拆成单部分",
            EXTRACT to "提取要素",
            REPROJECT to "转换坐标系",
            PARALLEL to "平行线",
            CHECK_GEOMETRY to "检查几何",
            REPAIR_GEOMETRY to "修复几何",
            FILL_HOLES to "填孔",
            DROP_SMALL to "去掉小面",
            DEDUPE to "去重",
            SUMMARIZE to "分组汇总",
            MEASURE to "量长度面积到字段",
            NEAREST to "最近的要素",
            CLUSTER to "点聚类",
            ELLIPSE to "标准差椭圆",
            LINE_LENGTH to "按面算线长",
            POINTS_ALONG to "沿线等距点",
            CHAINAGE to "按里程放点",
            SNAP to "点投到线",
            CROSSINGS to "线交点",
            PUSH to "按方位距离推点",
            CONTOUR to "等高线",
            SAMPLE to "栅格取值到点",
            SLOPE to "坡度坡向",
            PROFILE to "高程剖面",
            ZONAL to "按面统计高程",
            CLIMB to "爬升、坡度和步行时间",
            RELIEF to "点周围的起伏度",
            IDW to "反距离插值到点",
            ROUTE to "最省时的步行路线",
            APPARENT_DIP to "视倾角",
            ATTITUDE_MEAN to "平均产状",
            FOLD_AXIS to "褶皱枢纽",
            OUTCROP to "按产状推露线",
            PLANE_THROUGH to "三个点求产状",
        )

        /** How summarize groups: by the areas of another layer, or by the values of a field. */
        const val BY_AREA = "area"
        const val BY_FIELD = "field"

        /** Where a point's bearing or distance comes from: one number for all, or each its own from a field ([BY_FIELD]). */
        const val BY_VALUE = "value"

        /** The most times larger a move may make a shape. */
        const val MAX_SCALE = 1000.0

        /** The shortest distance a tool takes, in metres: GDAL is given distances to the millimetre. */
        const val MIN_METRES = 0.001

        /** The menu's groups of tools: lay layers over each other, change shapes, check them, count and sum, heights, geology. */
        const val OVERLAY = "overlay"
        const val GEOMETRY = "geometry"
        const val CHECK = "check"
        const val STATISTICS = "statistics"
        const val ELEVATION = "elevation"
        const val GEOLOGY = "geology"
        val GROUP_ORDER = listOf(OVERLAY, GEOMETRY, CHECK, STATISTICS, ELEVATION, GEOLOGY)

        /**
         * Failure codes: no project, no such layer or tool, unsaved edits, a
         * number out of range, nothing to work on, too wide to measure, no
         * CRS, a layer to clip by with no areas, nothing within the areas or
         * nothing outside them, a
         * raster that is not heights, no contour level, too many vertices,
         * a layer merged with itself, layers of different kinds of shape, a
         * layer of no points, no feature with a match, no such field, a
         * layer of no lines or areas.
         */
        const val NO_PROJECT = "no_project"
        const val NO_LAYER = "no_layer"
        const val NO_TOOL = "no_tool"
        const val UNSAVED = "unsaved"
        const val OUT_OF_RANGE = "out_of_range"
        const val NOTHING = "nothing"
        const val TOO_WIDE = "too_wide"
        const val NO_CRS = "no_crs"
        const val NOT_AREAS = "not_areas"
        const val NOTHING_INSIDE = "nothing_inside"
        const val NOTHING_OUTSIDE = "nothing_outside"
        const val NOT_HEIGHTS = "not_heights"
        const val NO_CONTOURS = "no_contours"
        const val TOO_MANY = "too_many"

        /** The layer is in the CRS asked for already. */
        const val SAME_CRS = "same_crs"

        /** GDAL does not know the CRS asked for. */
        const val UNKNOWN_CRS = "unknown_crs"

        /** Splitting by a field would make more than [MAX_SPLIT_LAYERS] layers. */
        const val TOO_MANY_LAYERS = "too_many_layers"
        const val SAME_LAYER = "same_layer"
        const val NOT_SAME_KIND = "not_same_kind"
        const val NOT_POINTS = "not_points"
        const val NO_MATCH = "no_match"
        const val NO_FIELD = "no_field"
        const val NOT_LINES = "not_lines"
        const val NO_LINES = "no_lines"
        const val FLAT = "flat"

        /** No area goes round any feature by itself: the layer's points taken one by one, say. */
        const val FLAT_EACH = "flat_each"

        /** No line ends where it starts. */
        const val NOT_CLOSED = "not_closed"

        /** Every line is shorter than the distance asked for. */
        const val TOO_SHORT = "too_short"

        /** No feature has a value that will do in the fields picked. */
        const val NO_VALUES = "no_values"

        /** The lines are all of one spot, the areas of no width: nothing can be made of them. */
        const val NO_SIZE = "no_size"

        /** An area crosses itself, or is drawn wrong in another way, so it cannot be cut or cut by. */
        const val INVALID_SHAPES = "invalid_shapes"

        /** Fewer points than a line takes. */
        const val TOO_FEW = "too_few"

        /** The lines meet nowhere. */
        const val NOT_MEETING = "not_meeting"

        /** No position can be converted to the CRS asked for. */
        const val NOT_CONVERTED = "not_converted"

        /** Neither a number nor a field says which way or how far. */
        const val NOT_GIVEN = "not_given"

        /** The layer or field that this way of doing it takes is not named. */
        const val NOT_PICKED = "not_picked"

        /** Every checked line and area is valid. */
        const val ALL_VALID = "all_valid"

        /** No hole is to be filled. */
        const val NO_HOLES = "no_holes"

        /** No area is under the size given. */
        const val NO_SMALL = "no_small"

        /** No feature repeats another. */
        const val NO_DUPLICATES = "no_duplicates"

        /** The planes all dip about alike: one limb, no hinge. */
        const val ONE_LIMB = "one_limb"

        /** No group has the three points a plane takes. */
        const val TOO_FEW_FOR_A_PLANE = "too_few_for_a_plane"

        /** The points lie nearly in one line, which holds no one plane. */
        const val IN_LINE = "points_in_line"

        /** A layer's filter cannot be used (a field it names has gone, say), so there is no telling which features to work on. */
        const val BAD_FILTER = Workspace.BAD_FILTER

        /** A layer's filter lets none of its saved features through. */
        const val FILTERED_OUT = "filtered_out"

        /** Nothing says which features to take. */
        const val NO_CONDITION = "no_condition"

        /** The condition for the features to take cannot be used. */
        const val BAD_CONDITION = "bad_condition"

        /** No feature meets the condition. */
        const val NONE_MEET = "none_meet"

        /** The layer, or what was picked of it, was never saved. */
        const val NONE_SAVED = "none_saved"

        /** The team lets no phone keep anything of the layer. */
        const val NOT_KEPT = "not_kept"

        /** The team lets this member keep only their own features, and these are all teammates'. */
        const val TEAMMATES = "teammates"

        /** A field that an expression names is not there. */
        const val EXPRESSION_FIELD = "expression_field"

        /** What can be wrong with an expression, a code each: anything else SQLite refuses is [BAD_CONDITION]. */
        val EXPRESSION_FAILURES: List<String> = listOf(
            BAD_CONDITION, EXPRESSION_FIELD, BadFunction.ARGUMENTS, BadFunction.OPEN, BadFunction.SELECT, BadFunction.PATTERN, BadFunction.UNIT,
            BadFunction.LAYER, BadFunction.AREAS, BadFunction.CRS, BadFunction.METRES, BadFunction.DEGREES, BadFunction.ORDER, BadFunction.WIDE,
        )

        /** Every failure code a tool may give besides no_project, no_layer and no_tool, which every action of the app may: the app says each in words. */
        val FAILURES: List<String> = listOf(
            UNSAVED, OUT_OF_RANGE, NOTHING, TOO_WIDE, NO_CRS, NOT_AREAS, NOTHING_INSIDE, NOTHING_OUTSIDE, NOT_HEIGHTS,
            NO_CONTOURS, TOO_MANY, TOO_MANY_LAYERS, SAME_CRS, UNKNOWN_CRS, SAME_LAYER, NOT_SAME_KIND, NOT_POINTS, NO_MATCH, NO_FIELD, NOT_LINES,
            NO_LINES, FLAT, FLAT_EACH, NOT_CLOSED, TOO_SHORT, NO_VALUES, TOO_FEW, NOT_MEETING, NOT_CONVERTED, NOT_GIVEN, NOT_PICKED,
            ALL_VALID, INVALID_SHAPES, NO_SIZE, NO_HOLES, NO_SMALL, NO_DUPLICATES, ONE_LIMB, TOO_FEW_FOR_A_PLANE, IN_LINE, BAD_FILTER, FILTERED_OUT,
            NO_CONDITION, NONE_MEET, NONE_SAVED, NOT_KEPT, TEAMMATES,
        ) + EXPRESSION_FAILURES

        // The parameters that name a layer, checked before any tool runs.
        private val LAYER_KEYS = listOf("layer", "area", "other", "points", "samples")

        // The usual names of the attitude's fields, for x-field-names.
        private val DIP_DIRECTION = JsonArray(Attitudes.DIP_DIRECTION_NAMES.map(::JsonPrimitive))
        private val DIP = JsonArray(Attitudes.DIP_NAMES.map(::JsonPrimitive))

        private fun schema(s: String) = Json.parseToJsonElement(s).jsonObject

        // A tool that takes a layer says what of it, as each does (savedFeatures).
        private fun spec(id: String, name: String, description: String, params: String, example: String, risk: Risk = Risk.EDIT) =
            ActionSpec(
                id, name, if ("\"layer\": {" in params) "$description. Takes only what each layer's filter lets through" else description,
                schema(params), risk, Stability.PREVIEW, examples = listOf(schema(example)),
            )

        // A layer and the areas to lay over it.
        private const val OVERLAY_PARAMS = """{"type": "object", "additionalProperties": false, "required": ["layer", "area"], "properties": {
            "layer": {"type": "string", "x-layer": "vector"},
            "area": {"type": "string", "x-layer": "area"},
            "name": {"type": "string"}}}"""

        /** Every tool's spec, in the menu's order, with no project needed to read them (for the form's names, say). */
        val SPECS: List<ActionSpec> = listOf(
            spec(
                BUFFER, "Buffer",
                "Adds a layer of areas: the saved features of [layer], each grown by [metres] all round (a point a circle, a line a band, " +
                    "an area wider), keeping their values, named [name] (numbered when taken; the layer's name and _buffer unless given). " +
                    "Measured in metres around the middle of the layer's features; refused (too_wide) when the layer reaches more than " +
                    "500 km from there. Features with no shape are left out. The layer may have no unsaved edits",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "metres"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "metres": {"type": "number", "x-unit": "m", "minimum": $MIN_METRES, "maximum": ${MAX_BUFFER_METRES.toInt()}, "default": 100},
                    "name": {"type": "string"}}}""",
                """{"layer": "野外点", "metres": 100, "name": "野外点_缓冲100米"}""",
            ),
            spec(
                CLIP, "Clip",
                "Adds a layer: the saved features of [layer] that lie within the saved areas of [area], cut at their edges, keeping " +
                    "their values, named [name] (numbered when taken; the layer's name and _clip unless given). Only the areas of [area] " +
                    "clip; refused (not_areas) when it has none, and (nothing_inside) when nothing lies within. Features with no shape " +
                    "are left out. Neither layer may have unsaved edits",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "area"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "area": {"type": "string", "x-layer": "area"},
                    "name": {"type": "string"}}}""",
                """{"layer": "断层", "area": "工作区", "name": "工作区内的断层"}""",
            ),
            spec(
                ERASE, "Erase",
                "Adds a layer: the saved features of [layer] with what lies within the saved areas of [area] taken away (points " +
                    "within them go, lines and areas are cut at their edges), keeping their values, named [name] (numbered when taken; " +
                    "the layer's name and _erase unless given): the opposite of a clip. Refused (not_areas) when [area] has no areas, " +
                    "and (nothing_outside) when nothing is left. Features with no shape are left out. Neither layer may have unsaved edits",
                OVERLAY_PARAMS,
                """{"layer": "采样点", "area": "禁采区", "name": "禁采区外的采样点"}""",
            ),
            spec(
                INTERSECT, "Intersect",
                "Adds a layer: each saved feature of [layer] cut by each saved area of [area] it meets, keeping its values and the " +
                    "area's (named after [area] and _, as 地块_名称, numbered as 地块2_名称 so as never to write over a field of [layer]), " +
                    "named [name] (the layer's name and _intersect unless given). A feature across two areas becomes two. Refused " +
                    "(nothing_inside) when nothing lies within the areas. Features with no shape are left out",
                OVERLAY_PARAMS,
                """{"layer": "断层", "area": "地质图", "name": "断层_分段"}""",
            ),
            spec(
                UNION, "Union",
                "Adds a layer of areas: the saved areas of [layer] and of [area] laid over each other and cut where they meet, so " +
                    "each piece lies in one, the other or both, keeping the values of each it lies in ([area]'s named as intersect " +
                    "names them), named [name] (the layer's name and _union unless given). Both must hold areas; points and lines of " +
                    "a layer of mixed shapes, and features with no shape, are left out",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "area"], "properties": {
                    "layer": {"type": "string", "x-layer": "area"},
                    "area": {"type": "string", "x-layer": "area"},
                    "name": {"type": "string"}}}""",
                """{"layer": "地块", "area": "保护区", "name": "地块和保护区"}""",
            ),
            spec(
                MERGE, "Merge layers",
                "Adds a layer: the saved features of [layer] and then those of [other], which hold the same kind of shape " +
                    "(refused, not_same_kind, for points and lines, say), with the fields of both (a field of [other] of the same name " +
                    "and type as one of [layer] is the same field; of the same name and another type, a field of its own, numbered " +
                    "as 名称2), in [layer]'s CRS, named [name] (the layer's name and _merge unless given). When either is of " +
                    "multi-part shapes, every shape becomes multi-part. Features of [other] that cannot be taken into the CRS are left out",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "other"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "other": {"type": "string", "x-layer": "vector"},
                    "name": {"type": "string"}}}""",
                """{"layer": "采样点_一组", "other": "采样点_二组", "name": "采样点"}""",
            ),
            spec(
                LOCATION_JOIN, "Join by location",
                "Adds a layer: each saved point of [layer] with its values and those of the first saved area of [area] it lies in, " +
                    "such as the map unit each sample was taken in ([area]'s fields named as intersect names them, empty for a point " +
                    "in no area), named [name] (the layer's name and _join unless given). With [matched_only] the points in no area, " +
                    "and those with no position, are left out instead (refused, no_match, when none is left). Refused (not_points) " +
                    "for a layer of no points and (not_areas) for an [area] of no areas",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "area"], "properties": {
                    "layer": {"type": "string", "x-layer": "point"},
                    "area": {"type": "string", "x-layer": "area"},
                    "matched_only": {"type": "boolean", "default": false},
                    "name": {"type": "string"}}}""",
                """{"layer": "采样点", "area": "地质图", "matched_only": false, "name": "采样点_地层"}""",
            ),
            spec(
                FIELD_JOIN, "Join by field",
                "Adds a layer: each saved feature of [layer] with its values and those of the first saved feature of [other] whose " +
                    "[other_field] matches its [field], such as assay results joined to sample points by sample number (texts match " +
                    "once trimmed, a number matches the same number written as text; [other]'s other fields named as intersect names " +
                    "them, empty for a feature with no match), named [name] (the layer's name and _join unless given). [other]'s shapes " +
                    "are not used. With [matched_only] features with no match are left out instead (refused, no_match, " +
                    "when none is left). Refused (no_field) when a field is not there",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "field", "other", "other_field"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "field": {"type": "string", "x-field-of": "layer"},
                    "other": {"type": "string", "x-layer": "vector"},
                    "other_field": {"type": "string", "x-field-of": "other"},
                    "matched_only": {"type": "boolean", "default": false},
                    "name": {"type": "string"}}}""",
                """{"layer": "采样点", "field": "样号", "other": "化验结果", "other_field": "样号", "name": "采样点_化验"}""",
            ),
            spec(
                SIMPLIFY, "Simplify",
                "Adds a layer: the saved lines and areas of [layer] with the points taken out where they bend less than [metres] " +
                    "from a straight line, each area kept an area, keeping their values, named [name] (the layer's name and " +
                    "_simplify unless given). Measured in metres around the middle of the layer; refused (too_wide) when it reaches " +
                    "more than 500 km from there, and (not_lines) for a layer of points",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "metres"], "properties": {
                    "layer": {"type": "string", "x-layer": "line_or_area"},
                    "metres": {"type": "number", "x-unit": "m", "minimum": $MIN_METRES, "maximum": ${MAX_BUFFER_METRES.toInt()}, "default": 5},
                    "name": {"type": "string"}}}""",
                """{"layer": "轨迹", "metres": 5, "name": "轨迹_简化"}""",
            ),
            spec(
                SMOOTH, "Smooth",
                "Adds a layer: the saved lines and areas of [layer] with their corners cut [times] times (1 to " +
                    "${Lines.MAX_SMOOTH_TIMES}, 2 unless given; each time doubles the points), holes kept as holes, keeping their " +
                    "values, named [name] (the layer's name and _smooth unless given). Refused (not_lines) for a layer of points",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string", "x-layer": "line_or_area"},
                    "times": {"type": "integer", "minimum": 1, "maximum": ${Lines.MAX_SMOOTH_TIMES}, "default": 2},
                    "name": {"type": "string"}}}""",
                """{"layer": "地质界线", "times": 2, "name": "地质界线_平滑"}""",
            ),
            spec(
                DENSIFY, "Densify",
                "Adds a layer: the saved lines and areas of [layer] with points put in evenly along each segment so that no piece " +
                    "is longer than [metres], on the segment as it is in the layer's own coordinates, heights carried along, keeping " +
                    "their values, named [name] (the layer's name and _densify unless given). Refused (too_many) when that would put " +
                    "in more than ${Limits.VERTICES} points, (too_wide) for a layer reaching more than 500 km from its middle " +
                    "and (not_lines) for a layer of points",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "metres"], "properties": {
                    "layer": {"type": "string", "x-layer": "line_or_area"},
                    "metres": {"type": "number", "x-unit": "m", "minimum": $MIN_METRES, "maximum": ${MAX_BUFFER_METRES.toInt()}, "default": 10},
                    "name": {"type": "string"}}}""",
                """{"layer": "剖面线", "metres": 10, "name": "剖面线_加密"}""",
            ),
            spec(
                CENTRES, "Centres",
                "Adds a layer of points: the middle of each saved feature of [layer] (of an area the centre of its area, holes " +
                    "taken out; of a line the centre of its length; of points their mean), worked out in metres around the middle of " +
                    "the layer, or with [on_feature] a point near it that lies on the feature (the middle of a hook can fall outside " +
                    "it), keeping their values, named [name] (the layer's name and _centres unless given). Refused (too_wide) for a " +
                    "layer reaching more than 500 km from its middle",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "on_feature": {"type": "boolean", "default": false},
                    "name": {"type": "string"}}}""",
                """{"layer": "地层", "on_feature": true, "name": "地层_中心点"}""",
            ),
            spec(
                AREA_TO_LINE, "Areas to lines",
                "Adds a layer of lines: the edges of each saved area of [layer], its outer ring and each hole a line, one feature " +
                    "per area keeping its values, named [name] (the layer's name and _lines unless given). Points and lines of a layer " +
                    "of mixed shapes are left out; refused (not_areas) for a layer with no areas",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string", "x-layer": "area"},
                    "name": {"type": "string"}}}""",
                """{"layer": "地层", "name": "地层_界线"}""",
            ),
            spec(
                LINE_TO_AREA, "Lines to areas",
                "Adds a layer of areas: the closed lines (ending where they start) of each saved feature of [layer] as areas, a " +
                    "ring inside another a hole in it, so the edges of areas turned into lines come back as those areas, keeping their " +
                    "values, named [name] (the layer's name and _areas unless given). A feature with no closed line is left out; " +
                    "refused (no_lines) for a layer with no lines",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string", "x-layer": "line"},
                    "name": {"type": "string"}}}""",
                """{"layer": "圈闭界线", "name": "圈闭"}""",
            ),
            spec(
                POINTS_TO_LINE, "Points to line",
                "Adds a layer of lines: the saved points of [layer] joined up in order of field [order_by] (numbers, also written " +
                    "as text, before texts; ties and no [order_by] in the order they were added), one line for each value of field " +
                    "[group_by] carrying that field, or one line of all, named [name] (the layer's name and _line unless given). " +
                    "Points with no value in [order_by] or [group_by] and a group of one point are left out. Refused (not_points) " +
                    "for a layer with no points and (no_field) for a field it does not have",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string", "x-layer": "point"},
                    "order_by": {"type": "string", "x-field-of": "layer"},
                    "group_by": {"type": "string", "x-field-of": "layer"},
                    "name": {"type": "string"}}}""",
                """{"layer": "观测点", "order_by": "点号", "group_by": "路线", "name": "路线"}""",
            ),
            spec(
                VERTICES, "Vertices",
                "Adds a layer of points: the vertices of each saved feature of [layer], heights kept (with [ends_only] only the " +
                    "two ends of each line and the start of each ring), each keeping its feature's values and its place along it " +
                    "from 1 in field vertex or 折点号 by the phone's language (numbered when taken), named [name] (the layer's name and _vertices unless given). " +
                    "Refused (too_many) for more than ${Limits.FEATURES} points",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "ends_only": {"type": "boolean", "default": false},
                    "name": {"type": "string"}}}""",
                """{"layer": "剖面线", "ends_only": true, "name": "剖面线_端点"}""",
            ),
            spec(
                SPLIT_LINES, "Split lines",
                "Adds a layer of lines: each saved line of [layer] cut up as [how] says: length (unless given) into pieces of " +
                    "[metres] from its start, the last one what is left; points where the points of layer [points] that lie within " +
                    "[within] metres of it (5 unless given) come nearest it; segments into one piece for each segment. Measured in " +
                    "metres around the middle of the layer, the cuts on the line as drawn, heights carried along; each piece keeps " +
                    "its line's values and its place from 1 in field piece or 段号 by the phone's language (numbered when taken), named [name] (the layer's name and " +
                    "_split unless given). Refused (no_lines) for a layer with no lines, (not_points) when [points] has none and " +
                    "(too_many) for more than ${Limits.FEATURES} pieces",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "how"], "properties": {
                    "layer": {"type": "string", "x-layer": "line"},
                    "how": {"type": "string", "enum": ["length", "points", "segments"], "default": "length"},
                    "metres": {"type": "number", "x-unit": "m", "minimum": $MIN_METRES, "maximum": ${MAX_BUFFER_METRES.toInt()}, "default": 100, "x-when": {"how": ["length"]}},
                    "points": {"type": "string", "x-layer": "point", "x-when": {"how": ["points"]}},
                    "within": {"type": "number", "x-unit": "m", "minimum": 0, "maximum": ${MAX_BUFFER_METRES.toInt()}, "default": 5, "x-when": {"how": ["points"]}},
                    "name": {"type": "string"}}}""",
                """{"layer": "剖面线", "how": "points", "points": "分层点", "within": 2, "name": "剖面线_分段"}""",
            ),
            spec(
                BOUNDS, "Bounds",
                "Adds a layer of areas drawn round each saved feature of [layer] as [how] says: box (unless given) along north " +
                    "and east, rotated the smallest rectangle at any angle, hull the convex hull, circle the smallest circle as " +
                    "$CIRCLE_SIDES sides; each keeping its values, or with [whole] one round them all, worked out in metres around " +
                    "the middle of the layer, named [name] (the layer's name, _ and [how] unless given). A feature on one line or " +
                    "one spot is left out; refused (flat, or flat_each without [whole]) when nothing is left",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "how"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "how": {"type": "string", "enum": ["box", "rotated", "hull", "circle"], "default": "box"},
                    "whole": {"type": "boolean", "default": false},
                    "name": {"type": "string"}}}""",
                """{"layer": "采样点", "how": "hull", "whole": true, "name": "采样范围"}""",
            ),
            spec(
                MOVE, "Move, turn and scale",
                "Adds a layer: the saved features of [layer] turned [degrees] clockwise and made [scale] times as large about the " +
                    "middle of each (with [about_layer] about the middle of the box round them all), then moved [east] and [north] " +
                    "metres, worked out in metres around the middle of the layer, heights as they were, keeping their values, named " +
                    "[name] (the layer's name and _moved unless given)",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "east": {"type": "number", "x-unit": "m", "minimum": -${MAX_BUFFER_METRES.toInt()}, "maximum": ${MAX_BUFFER_METRES.toInt()}, "default": 0},
                    "north": {"type": "number", "x-unit": "m", "minimum": -${MAX_BUFFER_METRES.toInt()}, "maximum": ${MAX_BUFFER_METRES.toInt()}, "default": 0},
                    "degrees": {"type": "number", "x-unit": "deg", "minimum": -360, "maximum": 360, "default": 0},
                    "scale": {"type": "number", "exclusiveMinimum": 0, "maximum": ${MAX_SCALE.toInt()}, "default": 1},
                    "about_layer": {"type": "boolean", "default": false},
                    "name": {"type": "string"}}}""",
                """{"layer": "老图界线", "east": 12.5, "north": -3, "degrees": 0.4, "scale": 1, "name": "老图界线_校正"}""",
            ),
            spec(
                THIESSEN, "Thiessen polygons",
                "Adds a layer of areas: for each saved point of [layer] the area nearer to it than to any other point, cut to a " +
                    "box a tenth larger than the points', worked out in metres around the middle of the layer, keeping its point's " +
                    "values, named [name] (the layer's name and _thiessen unless given). A point at the same spot as one before it " +
                    "is left out. Refused (not_points) for a layer with no points and (too_many) for more than " +
                    "${Voronoi.MAX_POINTS} points",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string", "x-layer": "point"},
                    "name": {"type": "string"}}}""",
                """{"layer": "雨量站", "name": "雨量站_泰森"}""",
            ),
            spec(
                GRID, "Grid",
                "Adds a layer of square cells of [metres] covering the box round the saved features of [layer] from its lower " +
                    "left corner, in metres around the middle of the layer, each with its row (from 1 at the top) and column (from " +
                    "1 at the left) in fields row and column or 行 and 列 by the phone's language, named [name] (the layer's name and _grid unless given). Refused " +
                    "(too_many) for more than ${Limits.FEATURES} cells",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "metres"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "metres": {"type": "number", "x-unit": "m", "minimum": $MIN_METRES, "maximum": ${MAX_BUFFER_METRES.toInt()}, "default": 100},
                    "name": {"type": "string"}}}""",
                """{"layer": "工区范围", "metres": 500, "name": "工区网格"}""",
            ),
            spec(
                SINGLE_PARTS, "Single parts",
                "Adds a layer with each part of each saved feature of [layer] as a feature of its own, with its feature's values: " +
                    "an area of several pieces becomes that many areas, each keeping its holes, named [name] (the layer's name and " +
                    "_single unless given). Features with no position are left out",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "name": {"type": "string"}}}""",
                """{"layer": "地块", "name": "地块_单块"}""",
            ),
            spec(
                PARALLEL, "Parallel lines",
                "Adds a layer of lines beside each saved line of [layer], [metres] away on [side] looking along it (left, right " +
                    "or both, both unless given; with both each line gives two features, field side (left, right) or 哪一侧 (左, 右) by the phone's language saying which), corners meeting " +
                    "at their mitre and cut across where sharper than ${Offsets.MITRE_LIMIT.toInt()} times the distance, worked out " +
                    "in metres around the middle of the layer, keeping the line's values, named [name] (the layer's name and " +
                    "_parallel unless given). Where a bend is tighter than the distance the new line may cross itself. Refused " +
                    "(no_lines) for a layer with no lines",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "metres"], "properties": {
                    "layer": {"type": "string", "x-layer": "line"},
                    "metres": {"type": "number", "x-unit": "m", "minimum": $MIN_METRES, "maximum": ${MAX_BUFFER_METRES.toInt()}, "default": 10},
                    "side": {"enum": ["both", "left", "right"], "default": "both"},
                    "name": {"type": "string"}}}""",
                """{"layer": "道路", "metres": 5, "side": "both", "name": "道路边线"}""",
            ),
            spec(
                REPROJECT, "Reproject",
                "Adds a layer: the saved features of [layer] with their positions in CRS [srs] (EPSG:4547, WKT or a PROJ " +
                    "string), heights and values as they were, named [name] (the layer's name and the CRS's code unless given). " +
                    "[really]: the CRS the positions are really in, when the layer says a wrong one, or as WKT with TOWGS84 for an " +
                    "old datum whose local seven parameters are known; the layer's own unless given. " +
                    "Features with no position go along; those PROJ cannot take to srs are left out (not_transformed). The result " +
                    "says estimate: true when the layer's CRS or srs is on Beijing 1954, New Beijing or Xian 1980 and the other is " +
                    "not on the same one: PROJ mostly only estimates there, so tell the user; and torn: true when a layer on Beijing 1954 lies across the edge of a place PROJ knows it in (Ordos, the Tarim, the Pearl River mouth, the Beibu Gulf, the Yellow Sea), with a step of 45 to 75 m there. Refused (unknown_crs) for a CRS GDAL " +
                    "does not read and (same_crs) for the layer's own",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "srs"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "really": {"type": "string", "x-crs": true},
                    "srs": {"type": "string", "x-crs": true, "default": "EPSG:4490"},
                    "name": {"type": "string"}}}""",
                """{"layer": "采样点", "srs": "EPSG:4547", "name": "采样点_高斯114"}""",
            ),
            spec(
                SPLIT_BY_FIELD, "Split by field",
                "Adds one layer for each value of field [field] among the saved features of [layer], named [name] (the layer's " +
                    "name unless given), an underscore and the value, holding the features of that value with all the layer's " +
                    "fields; the result names them all in new_layers. Features with no value are left out (blank). Refused (no_field) " +
                    "for a field the layer lacks and (too_many_layers) for more than $MAX_SPLIT_LAYERS values",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "field"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "field": {"type": "string", "x-field-of": "layer"},
                    "name": {"type": "string"}}}""",
                """{"layer": "采样点", "field": "岩性"}""",
            ),
            spec(
                EXTRACT, "Extract features",
                "Adds a layer made like [layer] (its fields, geometry type, CRS and style) with the saved features of [layer] that " +
                    "meet [filter], an SQLite expression on its fields as a layer's filter is (\"岩性\" = '灰岩'), and are among [fids], " +
                    "each where given and one of them at least, with their values and photos, named [name] (numbered when taken; the " +
                    "layer's name and _extract unless given). [layer] stays as it is and may have unsaved edits: its features go as " +
                    "they were saved (saved_only says so). Refused (bad_condition) when the layer cannot use [filter] and (none_meet) " +
                    "when no feature meets it. In a team's online project only the features the member may keep go: teammates' are " +
                    "left out, unless keep_rows is all",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "filter": {"type": "string", "x-filter-of": "layer"},
                    "fids": {"type": "array", "items": {"type": "integer"}, "x-hidden": true},
                    "name": {"type": "string"}}}""",
                """{"layer": "采样点", "filter": "\"岩性\" = '灰岩'", "name": "灰岩采样点"}""",
            ),
            spec(
                CHECK_GEOMETRY, "Check geometry",
                "Adds a layer of points: one where each saved line or area of [layer] is not valid (crossing itself, a ring " +
                    "not closed, a hole outside its area ...), with the feature's values and the reason in the phone's language " +
                    "in field 问题 or problem, named [name] (the layer's name and _problems unless given). Features with no " +
                    "geometry are not checked and are left out. Refused (not_lines) for a layer of points and (all_valid) when " +
                    "nothing is wrong",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string", "x-layer": "line_or_area"},
                    "name": {"type": "string"}}}""",
                """{"layer": "地块", "name": "地块_问题"}""",
            ),
            spec(
                REPAIR_GEOMETRY, "Repair geometry",
                "Adds a layer: the saved lines and areas of [layer] made valid (an area crossing itself becomes the areas it " +
                    "bounds, a repeated vertex goes), valid ones as they are, with their values, named [name] (the layer's name " +
                    "and _valid unless given). Features with no geometry are left out. Refused (not_lines) for a layer of points",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string", "x-layer": "line_or_area"},
                    "name": {"type": "string"}}}""",
                """{"layer": "地块", "name": "地块_修复"}""",
            ),
            spec(
                FILL_HOLES, "Fill holes",
                "Adds a layer: the saved features of [layer] with the holes of their areas filled, only those under [below] " +
                    "square metres (on the ellipsoid) when given, the rest of each shape and the values as they were, named " +
                    "[name] (the layer's name and _filled unless given). Other features go along as they are. Refused " +
                    "(not_areas) for a layer of no areas and (no_holes) when no hole is to be filled",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string", "x-layer": "area"},
                    "below": {"type": "number", "x-unit": "m2", "exclusiveMinimum": 0, "maximum": ${MAX_AREA_SQUARE_METRES.toInt()}},
                    "name": {"type": "string"}}}""",
                """{"layer": "地块", "below": 500, "name": "地块_填孔"}""",
            ),
            spec(
                DROP_SMALL, "Remove small areas",
                "Adds a layer: the saved features of [layer] less each area (a polygon or a part of a multipolygon) under " +
                    "[below] square metres, holes taken off, on the ellipsoid, such as the specks an overlay leaves, named [name] " +
                    "(the layer's name and _large unless given). A feature with no area left is not copied and is counted (small); " +
                    "other features go along. Refused (not_areas) for a layer of no areas and (no_small) when none is under below",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "below"], "properties": {
                    "layer": {"type": "string", "x-layer": "area"},
                    "below": {"type": "number", "x-unit": "m2", "exclusiveMinimum": 0, "maximum": ${MAX_AREA_SQUARE_METRES.toInt()}, "default": 100},
                    "name": {"type": "string"}}}""",
                """{"layer": "图斑", "below": 50, "name": "图斑_去碎"}""",
            ),
            spec(
                DEDUPE, "Remove duplicates",
                "Adds a layer: the saved features of [layer] less each that repeats one before it, the same shape (an area from " +
                    "another corner or the other way round is the same; a line the other way round is not; 1 and 1.0 are one " +
                    "number) and, unless same_values is false, the same values too; the first stays. Features with no shape all " +
                    "stay. Named [name] (the layer's name and _unique unless given); those not copied are counted (duplicate). " +
                    "Refused (no_duplicates) when none repeats",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "same_values": {"type": "boolean", "default": true},
                    "name": {"type": "string"}}}""",
                """{"layer": "采样点", "same_values": false, "name": "采样点_去重"}""",
            ),
            spec(
                FIELD_STATS, "Field statistics",
                "Changes nothing: says what field [field] of the saved features of [layer] comes to, in figures: features, " +
                    "empty (no value), numbers (values that are plain numbers; \"<0.05\" and \"12D\" are not), not_numbers, " +
                    "and of the numbers min, max, sum, mean, median and sd (sample standard deviation), each as text kept to " +
                    "${FIGURE_DIGITS} significant digits (3.2e-7, not 0), and distinct (how many different values); and in common the " +
                    "${FieldStats.COMMON} most common values with their counts. Refused (no_field) for a field the layer lacks",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "field"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "field": {"type": "string", "x-field-of": "layer"}}}""",
                """{"layer": "采样点", "field": "品位"}""",
                Risk.VIEW,
            ),
            spec(
                SUMMARIZE, "Summarize",
                "With how area (the default): adds a layer of the features of [area] with their values and new fields " +
                    "(in the phone's language, numbered past the layer's own: count, sum_<sum>, per_km2 or 个数, 合计_<sum>, " +
                    "每平方公里个数): how many saved points of [layer] lie in each area (in both of two that overlap), the sum " +
                    "of field [sum]'s numbers over them when given, and how many per square kilometre on the ellipsoid, not " +
                    "rounded; named [name] (the area layer's name and _counts unless given). Lines, areas and features with no " +
                    "shape of [layer] are left out and counted. Refused (not_points) for a layer with no points and (not_areas) " +
                    "for an area layer with none. With how field: changes nothing and says, as common, every value of field " +
                    "[group_by] (up to $MAX_COUNTED_CLASSES) with how many saved features have it, most first, and in figures features, " +
                    "empty and distinct",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "how": {"type": "string", "enum": ["$BY_AREA", "$BY_FIELD"], "default": "$BY_AREA"},
                    "area": {"type": "string", "x-layer": "area", "x-when": {"how": ["$BY_AREA"]}},
                    "sum": {"type": "string", "x-field-of": "layer", "x-when": {"how": ["$BY_AREA"]}, "x-optional": true},
                    "group_by": {"type": "string", "x-field-of": "layer", "x-when": {"how": ["$BY_FIELD"]}},
                    "name": {"type": "string", "x-when": {"how": ["$BY_AREA"]}, "x-optional": true}}}""",
                """{"layer": "采样点", "how": "area", "area": "图斑", "sum": "品位", "name": "图斑_样品数"}""",
            ),
            spec(
                NEAREST, "Nearest feature",
                "Adds a layer: the saved features of [layer] with their values and, for each point, the values of the " +
                    "nearest saved feature of [other] (its fields named with other's name and _ before them) and how far it is " +
                    "in metres in a field distance_m or 距离_米 by the phone's language: to a point, to the closest place on a " +
                    "line, 0 within an area. Named [name] (the layer's name and _nearest unless given). Measured in metres " +
                    "around the middle of the layer's points, refused (too_wide) past 500 km; lines, areas and features with no " +
                    "shape are copied with the new fields empty and counted. Refused (same_layer) for the layer itself",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "other"], "properties": {
                    "layer": {"type": "string", "x-layer": "point"},
                    "other": {"type": "string", "x-layer": "vector"},
                    "name": {"type": "string"}}}""",
                """{"layer": "采样点", "other": "断层", "name": "采样点_最近断层"}""",
            ),
            spec(
                CLUSTER, "Cluster points",
                "Adds a layer: the saved features of [layer] with their values and, for each point, its cluster number in a " +
                    "field cluster or 聚类号 by the phone's language (empty for one in none): a point with at least [least] " +
                    "points (itself among them) within [metres] starts a cluster, which takes in the points near it and grows " +
                    "through those that have as many near them (DBSCAN). Named [name] (the layer's name and _clusters unless " +
                    "given); figures says how many clusters there are. Measured in metres around the middle of the layer's points, " +
                    "refused (too_wide) past 500 km; lines, areas and features with no shape are copied in no cluster and counted",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "metres"], "properties": {
                    "layer": {"type": "string", "x-layer": "point"},
                    "metres": {"type": "number", "x-unit": "m", "exclusiveMinimum": 0, "maximum": ${MAX_CLUSTER_METRES.toInt()}, "default": 100},
                    "least": {"type": "integer", "minimum": 1, "maximum": $MAX_CLUSTER_POINTS, "default": 3},
                    "name": {"type": "string"}}}""",
                """{"layer": "采样点", "metres": 200, "least": 3, "name": "采样点_聚类"}""",
            ),
            spec(
                POINTS_ALONG, "Points along lines",
                "Adds a layer of points: along each saved line of [layer] (each part of a multiline from its own start), " +
                    "one at its start, one every [metres] metres and one at its end, with the line's values and how far along " +
                    "it lies in metres in a field chainage_m or 里程_米 by the phone's language. Named [name] (the layer's name " +
                    "and _points unless given). Measured flat in metres around the middle of the layer, refused (too_wide) past " +
                    "500 km, the points put on the line as the layer draws it; points, areas and features with no shape are " +
                    "counted; refused (too_many) past ${Limits.FEATURES} points",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "metres"], "properties": {
                    "layer": {"type": "string", "x-layer": "line"},
                    "metres": {"type": "number", "x-unit": "m", "exclusiveMinimum": 0, "default": 100},
                    "name": {"type": "string"}}}""",
                """{"layer": "剖面线", "metres": 50, "name": "剖面线_每50米"}""",
            ),
            spec(
                CHAINAGE, "Point at a chainage",
                "Adds a layer of points: on each saved line of [layer] (each part of a multiline from its own start), the " +
                    "place [metres] metres along it from its start, a horizontal distance measured flat on the map, not up and " +
                    "down the slope, with the line's values and the chainage in a field chainage_m or 里程_米. Named [name] (the " +
                    "layer's name and _chainage unless given). A line shorter than that is counted (short), as are points, areas " +
                    "and features with no shape; refused (too_short) when every line is shorter",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "metres"], "properties": {
                    "layer": {"type": "string", "x-layer": "line"},
                    "metres": {"type": "number", "x-unit": "m", "minimum": 0},
                    "name": {"type": "string"}}}""",
                """{"layer": "剖面线", "metres": 250, "name": "剖面线_水平250米"}""",
            ),
            spec(
                SNAP, "Points onto lines",
                "Adds a layer of points: each saved point of [layer] moved to the nearest place on the nearest saved line of " +
                    "[other], with its own values, that line's (its fields named with other's name and _ before them), how far " +
                    "along the line from its start and how far the point was off it, in metres, in fields chainage_m and off_m " +
                    "or 里程_米 and 离线_米 by the phone's language. Named [name] (the layer's name and _on_line unless given). " +
                    "Measured flat in metres around the middle of the layer's points, refused (too_wide) past 500 km; lines, " +
                    "areas and features with no shape in [layer] are counted. Refused (same_layer) for the layer itself",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "other"], "properties": {
                    "layer": {"type": "string", "x-layer": "point"},
                    "other": {"type": "string", "x-layer": "line"},
                    "name": {"type": "string"}}}""",
                """{"layer": "采样点", "other": "剖面线", "name": "采样点_投到剖面"}""",
            ),
            spec(
                CROSSINGS, "Line crossings",
                "Adds a layer of points: where the saved lines of [layer] cross or touch those of [other] (with no other, each " +
                    "other; a line does not meet itself), each place once for a pair, a stretch two lines share giving its two " +
                    "ends, with the values of both lines, the second's fields named with its layer's name and _ before them. " +
                    "Named [name] (the layer's name and _crossings unless given). Worked out on the map in [layer]'s CRS; " +
                    "points, areas and features with no shape are counted; refused (not_meeting) when no lines meet",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string", "x-layer": "line"},
                    "other": {"type": "string", "x-layer": "line"},
                    "name": {"type": "string"}}}""",
                """{"layer": "断层", "other": "剖面线", "name": "断层_剖面交点"}""",
            ),
            spec(
                PUSH, "Point by bearing and distance",
                "Adds a layer: from each saved point of [layer], the place [distance] metres away (or the number in field " +
                    "[distance_field]) at [bearing] degrees clockwise from true north (or field [bearing_field]'s), the shortest " +
                    "way on the ellipsoid; as that point or, with [as_line], as a line from the point to it. Each keeps the " +
                    "point's values and the bearing and distance used, in fields bearing_deg and distance_m or 方位_度 and 距离_米 " +
                    "by the phone's language. Named [name] (the layer's name and _pushed unless given). A point whose field has " +
                    "no number or a distance past ${MAX_PUSH_METRES.toInt()} m is counted, as are lines, areas and features with " +
                    "no shape. [bearing_by] and [distance_by] say which of the two counts, value or field; without them a given " +
                    "bearing or distance is used before its field",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string", "x-layer": "point"},
                    "bearing_by": {"type": "string", "enum": ["$BY_VALUE", "$BY_FIELD"], "default": "$BY_VALUE"},
                    "bearing": {"type": "number", "x-unit": "deg", "minimum": 0, "maximum": 360, "x-when": {"bearing_by": ["$BY_VALUE"]}},
                    "bearing_field": {"type": "string", "x-field-of": "layer", "x-field-type": "number", "x-field-names": ["方位", "方位角", "方位_度", "bearing", "bearing_deg", "azimuth"], "x-when": {"bearing_by": ["$BY_FIELD"]}},
                    "distance_by": {"type": "string", "enum": ["$BY_VALUE", "$BY_FIELD"], "default": "$BY_VALUE"},
                    "distance": {"type": "number", "x-unit": "m", "minimum": 0, "maximum": ${MAX_PUSH_METRES.toInt()}, "x-when": {"distance_by": ["$BY_VALUE"]}},
                    "distance_field": {"type": "string", "x-field-of": "layer", "x-field-type": "number", "x-field-names": ["距离", "距离_米", "distance", "distance_m"], "x-when": {"distance_by": ["$BY_FIELD"]}},
                    "as_line": {"type": "boolean", "default": false},
                    "name": {"type": "string"}}}""",
                """{"layer": "测站", "bearing": 45, "distance": 120, "as_line": true, "name": "测站_视线"}""",
            ),
            spec(
                LINE_LENGTH, "Line length in areas",
                "Adds a layer: the features of [area] with their values and a field line_m or 线长_米 by the phone's " +
                    "language: the length in metres, on the ellipsoid, of the saved lines of [layer] within each area, the " +
                    "lines cut by the area in the areas' CRS; a line along the edge two areas share counts in both, and the " +
                    "length is kept whole, not rounded. Named [name] (the areas' name and _line_length unless given). Points, " +
                    "areas and features with no shape in [layer] are counted; a feature of [area] that is no area gets the field empty",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "area"], "properties": {
                    "layer": {"type": "string", "x-layer": "line"},
                    "area": {"type": "string", "x-layer": "area"},
                    "name": {"type": "string"}}}""",
                """{"layer": "断层", "area": "图斑", "name": "图斑_断层长度"}""",
            ),
            spec(
                ELLIPSE, "Standard deviational ellipse",
                "Adds two layers: [name] (the layer's name and _ellipse unless given), for the saved points of [layer] (all " +
                    "of them, or each group with one value of field [group_by]) an area: their standard deviational ellipse, " +
                    "its half-axes one standard deviation along and across the direction they spread most, with the group's " +
                    "value, how many points and the half-axes in metres and the long axis's bearing in degrees from north (0 " +
                    "to 180) in fields named by the phone's language; and that name with _centre (_中心 in Chinese), each group's mean centre as " +
                    "a point. Measured in metres around the middle of the layer's points, refused (too_wide) past 500 km; a group " +
                    "of fewer than three points or all on one line gives none and its points are counted (flat), refused (flat) " +
                    "when no group gives one; lines, areas and features with no shape are counted",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string", "x-layer": "point"},
                    "group_by": {"type": "string", "x-field-of": "layer"},
                    "name": {"type": "string"}}}""",
                """{"layer": "采样点", "group_by": "岩性", "name": "采样点_椭圆"}""",
            ),
            spec(
                MEASURE, "Measure into fields",
                "Adds a layer: the saved features of [layer] with their values and new fields of what each measures, named " +
                    "in the phone's language (x, y, length_m, area_m2, perimeter_m or X, Y, 长度_米, 面积_平方米, 周长_米, numbered " +
                    "past the layer's own): a point's x and y in the layer's coordinates, a line's length, an area's area (less " +
                    "holes) and perimeter, in metres and square metres on the ellipsoid whatever the CRS. Named [name] (the " +
                    "layer's name and _measured unless given). Features with no shape are copied unmeasured and counted (empty)",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "name": {"type": "string"}}}""",
                """{"layer": "地块", "name": "地块_面积"}""",
            ),
            spec(
                CONTOUR, "Contours",
                "Adds a layer of lines: the contours of raster [raster] (a DEM) at every multiple of [interval] of its heights (the " +
                    "band's scale and offset applied), each with its height in field [field] (elevation or 高程 by the phone's language unless given), named [name] " +
                    "(numbered when taken; the raster's name and _contours unless given). Refused (not_heights) for a raster of colours, " +
                    "(no_contours) when no level lies between its lowest and highest heights, and (too_many) when they would come to more " +
                    "than ${Limits.VERTICES} vertices: clip the DEM or take a larger interval",
                """{"type": "object", "additionalProperties": false, "required": ["raster", "interval"], "properties": {
                    "raster": {"type": "string", "x-layer": "dem"},
                    "interval": {"type": "number", "x-unit": "m", "exclusiveMinimum": 0, "default": 10},
                    "field": {"type": "string"},
                    "name": {"type": "string"}}}""",
                """{"raster": "高程", "interval": 20, "field": "高程", "name": "等高线20米"}""",
            ),
            spec(
                SAMPLE, "Raster value to points",
                "Adds a layer of points: each point of [layer] with its fields and the value of raster [raster] (a single band, such " +
                    "as a DEM, its scale and offset applied) at its place in field [field] (the raster's name unless given; numbered " +
                    "when the layer has it), weighed from the four pixels round the place (bilinear); next to a pixel with no data, " +
                    "the value of the pixel it is in. Named [name] (the layer's and raster's names unless given). Points off the raster " +
                    "(off_raster) or on a pixel with no data (no_data) keep an empty value and are counted; lines and areas are left " +
                    "out (not_point). Refused (not_points) for a layer with no points and (not_heights) for a raster of colours",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "raster"], "properties": {
                    "layer": {"type": "string", "x-layer": "point"},
                    "raster": {"type": "string", "x-layer": "dem"},
                    "field": {"type": "string"},
                    "name": {"type": "string"}}}""",
                """{"layer": "采样点", "raster": "高程", "field": "高程", "name": "采样点_高程"}""",
            ),
            spec(
                SLOPE, "Slope and aspect",
                "Adds a layer of points: each point of [layer] with its fields and the slope and aspect of raster [raster] (a DEM in " +
                    "metres) at the pixel it lies in, by Horn's method from the eight pixels round it, their sizes on the ground " +
                    "measured on the ellipsoid: the slope in degrees in field slope_deg (坡度_度 in Chinese) and the way the slope " +
                    "faces, in degrees clockwise from north, in aspect_deg (坡向_度; empty on the flat). Named [name] (the layer's " +
                    "name and _slope unless given). Points off the raster (off_raster), on its edge or next to a pixel with no data " +
                    "(no_data) keep both empty and are counted; lines and areas are left out (not_point). Refused (not_points) for a " +
                    "layer with no points, (not_heights) for a raster of colours and (too_many) past $MAX_SLOPE_POINTS points",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "raster"], "properties": {
                    "layer": {"type": "string", "x-layer": "point"},
                    "raster": {"type": "string", "x-layer": "dem"},
                    "name": {"type": "string"}}}""",
                """{"layer": "采样点", "raster": "高程", "name": "采样点_坡度"}""",
            ),
            spec(
                PROFILE, "Elevation profile",
                "Adds a layer of points: along each line of [layer] (each part from its own start) a point at its start, one every " +
                    "[metres] metres measured flat on the map and one at its end, with its line's fields, how far along it lies in " +
                    "field chainage_m (里程_米 in Chinese) and the value of raster [raster] (a DEM, its scale and offset applied) " +
                    "there in field [field] (the raster's name unless given), weighed from the four pixels round it (bilinear). Named " +
                    "[name] (the layer's name and _profile unless given). Points off the raster (off_raster) or on a pixel with no " +
                    "data (no_data) keep an empty value and are counted. Refused (no_lines) for a layer with no lines, (not_heights) " +
                    "for a raster of colours and (too_many) past $MAX_PROFILE_POINTS points: take a longer step",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "raster"], "properties": {
                    "layer": {"type": "string", "x-layer": "line"},
                    "raster": {"type": "string", "x-layer": "dem"},
                    "metres": {"type": "number", "x-unit": "m", "exclusiveMinimum": 0, "maximum": ${MAX_BUFFER_METRES.toInt()}, "default": 10},
                    "field": {"type": "string"},
                    "name": {"type": "string"}}}""",
                """{"layer": "剖面线", "raster": "高程", "metres": 20, "field": "高程", "name": "剖面线_剖面"}""",
            ),
            spec(
                ZONAL, "Elevation in areas",
                "Adds a copy of area layer [layer] with figures of raster [raster] (a DEM, its scale and offset applied) over the " +
                    "pixels whose middles lie within each area, not in its holes: how many have a value, the lowest, the highest, " +
                    "the difference between them and the mean, in fields pixels, min, max, range and mean (像元数, 最小值, 最大值, " +
                    "高差, 平均值 in Chinese). Named [name] (the layer's name and _heights unless given). An area holding no pixel " +
                    "middle with a value keeps a count of 0 and is counted (off_raster). Refused (not_areas) for a layer with no " +
                    "areas, (not_heights) for a raster of colours and (too_many) past $MAX_ZONE_PIXELS pixels: use a coarser DEM",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "raster"], "properties": {
                    "layer": {"type": "string", "x-layer": "area"},
                    "raster": {"type": "string", "x-layer": "dem"},
                    "name": {"type": "string"}}}""",
                """{"layer": "图斑", "raster": "高程", "name": "图斑_高程"}""",
            ),
            spec(
                IDW, "Inverse distance interpolation",
                "Adds a layer of points: each point of [layer] with its fields and the value there of field [field] of the " +
                    "points of [samples], weighed by inverse distance to the [power] (2 unless given, from $MIN_IDW_POWER to " +
                    "$MAX_IDW_POWER; a point within a millimetre of samples takes their mean), measured in metres, in a new field " +
                    "idw_ and the field (插值_ and the field in Chinese). Named [name] (the layer's name and _idw unless given). " +
                    "Samples whose field holds no number, such as \"<0.05\" below a detection limit, are passed over and counted " +
                    "(no_value); points with no place are left out (empty). Refused (not_points) when either layer holds no points, " +
                    "(no_field) for a field [samples] lacks, (no_values) when no sample has a number and (too_many) past " +
                    "$MAX_IDW_PAIRS samples times points",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "samples", "field"], "properties": {
                    "layer": {"type": "string", "x-layer": "point"},
                    "samples": {"type": "string", "x-layer": "point"},
                    "field": {"type": "string", "x-field-of": "samples"},
                    "power": {"type": "number", "minimum": $MIN_IDW_POWER, "maximum": $MAX_IDW_POWER, "default": 2},
                    "name": {"type": "string"}}}""",
                """{"layer": "格点", "samples": "化验点", "field": "品位", "power": 2, "name": "格点_品位"}""",
            ),
            spec(
                ROUTE, "Quickest way on foot",
                "Adds a layer of lines: the quickest way on foot over raster [raster] (a DEM in metres) from each point of " +
                    "[layer] to the next in the layer's order, stepping from pixel to any of the eight round it at the speed " +
                    "Tobler's hiking function gives for the slope and never over no data; each leg with its number, its minutes " +
                    "and its length in metres in fields leg, minutes and length_m (段, 分钟 and 长度_米 in Chinese). It looks only " +
                    "round the points (widened by half their spread and at least 10 pixels). Named [name] (the layer's name and " +
                    "_route unless given). A leg with an end off the raster (off_raster) or cut off by no data (no_data) is left " +
                    "out and counted. Refused (not_points) for a layer with no points, (too_few) for fewer than two, " +
                    "(not_heights) for a raster of colours and (too_many) past $MAX_ZONE_PIXELS pixels to look at",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "raster"], "properties": {
                    "layer": {"type": "string", "x-layer": "point"},
                    "raster": {"type": "string", "x-layer": "dem"},
                    "name": {"type": "string"}}}""",
                """{"layer": "计划点", "raster": "高程", "name": "计划点_路线"}""",
            ),
            spec(
                APPARENT_DIP, "Apparent dip",
                "Adds a copy of [layer] with, for each feature, the apparent dip in degrees of the plane of its fields " +
                    "[dip_direction] and [dip] in a section running towards [azimuth] (degrees clockwise from north, 0 to 360), " +
                    "tan apparent = tan dip × |cos(dip direction − azimuth)|, and the way it dips along the section, in fields " +
                    "apparent_dip and apparent_dip_direction (视倾角 and 视倾向 in Chinese). A level bed, with or without a dip " +
                    "direction, has 0 and no way. Named [name] (the layer's name and _apparent unless given). Features whose fields " +
                    "make no plane (a dip outside 0 to 90, or no dip direction for a dip that is not 0) keep both empty and are " +
                    "counted (no_value). Refused (no_field) for a field the layer lacks",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "dip_direction", "dip", "azimuth"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "dip_direction": {"type": "string", "x-field-of": "layer", "x-field-type": "number", "x-field-names": $DIP_DIRECTION},
                    "dip": {"type": "string", "x-field-of": "layer", "x-field-type": "number", "x-field-names": $DIP},
                    "azimuth": {"type": "number", "x-unit": "°", "minimum": 0, "maximum": 360},
                    "name": {"type": "string"}}}""",
                """{"layer": "产状", "dip_direction": "倾向", "dip": "倾角", "azimuth": 45, "name": "产状_视倾角"}""",
            ),
            spec(
                ATTITUDE_MEAN, "Mean attitude",
                "Adds a layer of points: the mean plane of the planes of fields [dip_direction] and [dip] of the points of " +
                    "[layer], of all of them or of each value of field [by], at the middle of them: the poles turned to the side " +
                    "of the axis they lie most along and summed, so steep beds dipping either way of the vertical meet; with the " +
                    "value of [by], the count, the mean dip direction (empty for a level mean) and dip, Fisher's k and alpha95 in " +
                    "fields count, dip_direction, dip, k and alpha95 (个数, 平均倾向, 平均倾角, 集中系数 and 置信角_度 in Chinese). A level " +
                    "bed with no dip direction counts. Named [name] (the layer's name and _mean unless given). Points whose fields " +
                    "make no plane (no_value), lines and areas (not_point) and features with no place (empty) are left out and " +
                    "counted. Refused (no_field) for a field the layer lacks, (not_points) for a layer with no points and " +
                    "(no_values) when no point has a plane",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "dip_direction", "dip"], "properties": {
                    "layer": {"type": "string", "x-layer": "point"},
                    "dip_direction": {"type": "string", "x-field-of": "layer", "x-field-type": "number", "x-field-names": $DIP_DIRECTION},
                    "dip": {"type": "string", "x-field-of": "layer", "x-field-type": "number", "x-field-names": $DIP},
                    "by": {"type": "string", "x-field-of": "layer"},
                    "name": {"type": "string"}}}""",
                """{"layer": "产状", "dip_direction": "倾向", "dip": "倾角", "by": "地层", "name": "产状_平均"}""",
            ),
            spec(
                FOLD_AXIS, "Fold hinge",
                "Adds a layer of points: the hinge of the fold the planes of fields [dip_direction] and [dip] of the points of " +
                    "[layer] are limbs of (the line they all most nearly hold, the eigenvector of the least eigenvalue of the " +
                    "orientation matrix of their poles), of all of them or of each value of field [by], at the middle of them, with " +
                    "the value of [by], the count and the hinge's trend and plunge in fields count, trend and plunge (个数, 枢纽倾伏向 " +
                    "and 枢纽倾伏角 in Chinese). Only where the poles spread along a girdle: the middle eigenvalue at least six times " +
                    "the least and at least 0.005 a plane; a group of one limb or of one plane gets no point and its planes are " +
                    "counted (one_limb). Named [name] (the layer's name and _hinge unless given). Points whose fields make no plane " +
                    "(no_value), lines and areas (not_point) and features with no place (empty) are left out and counted. Refused " +
                    "(one_limb) when no group gets a hinge, (no_field) for a field the layer lacks, (not_points) for a layer with no " +
                    "points and (no_values) when no point has a plane",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "dip_direction", "dip"], "properties": {
                    "layer": {"type": "string", "x-layer": "point"},
                    "dip_direction": {"type": "string", "x-field-of": "layer", "x-field-type": "number", "x-field-names": $DIP_DIRECTION},
                    "dip": {"type": "string", "x-field-of": "layer", "x-field-type": "number", "x-field-names": $DIP},
                    "by": {"type": "string", "x-field-of": "layer"},
                    "name": {"type": "string"}}}""",
                """{"layer": "产状", "dip_direction": "倾向", "dip": "倾角", "by": "褶皱", "name": "产状_枢纽"}""",
            ),
            spec(
                OUTCROP, "Outcrop from an attitude",
                "Adds a layer of lines: for each point of [layer], where the plane of its fields [dip_direction] and [dip] should come out " +
                    "at the surface within [metres] metres of it: where that plane, through the point at the height raster [raster] (a DEM " +
                    "in metres) has there and going on straight, is as high as the ground. A first guess of where to look for a bed, a seam " +
                    "or a fault farther on: no fold, fault or change of dip is known to it. Each keeps the point's values. Named [name] (the " +
                    "layer's name and _outcrop unless given). Points whose fields make no plane (no_value), off the raster or on no data " +
                    "(no_data), lines and areas (not_point) and features with no place (empty) are left out and counted. Refused " +
                    "(not_points) for a layer with no points, (not_heights) for a raster of colours, (no_values) when no point has a plane " +
                    "and (too_many) past $MAX_OUTCROPS points",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "dip_direction", "dip", "raster"], "properties": {
                    "layer": {"type": "string", "x-layer": "point"},
                    "dip_direction": {"type": "string", "x-field-of": "layer", "x-field-type": "number", "x-field-names": $DIP_DIRECTION},
                    "dip": {"type": "string", "x-field-of": "layer", "x-field-type": "number", "x-field-names": $DIP},
                    "raster": {"type": "string", "x-layer": "dem"},
                    "metres": {"type": "number", "x-unit": "m", "minimum": 10, "maximum": ${MAX_OUTCROP_METRES.toInt()}, "default": ${OUTCROP_METRES.toInt()}},
                    "name": {"type": "string"}}}""",
                """{"layer": "产状", "dip_direction": "倾向", "dip": "倾角", "raster": "高程", "metres": 500, "name": "产状_露线"}""",
            ),
            spec(
                PLANE_THROUGH, "Attitude from three points",
                "Adds a layer of points: the attitude of the plane through three points on one bed, seam, water table or fault, of all " +
                    "points of [layer] or of those of each value of field [by], at the middle of them. Their heights in metres come from " +
                    "raster [raster] (a DEM, for points on the ground) or, with [heights_by] field, from field [height_field] (for a depth " +
                    "in a borehole taken from its mouth, say). Of more than three points the plane nearest to all of them. With the value " +
                    "of [by], the count, the dip direction (empty for a level plane) and dip, and how far the farthest point lies from the " +
                    "plane, in fields count, dip_direction, dip and off_m (个数, 倾向, 倾角 and 离面最远_米 in Chinese). Named [name] (the " +
                    "layer's name and _attitude unless given). Points with no height (no_value), of a group of fewer than three (too_few) or " +
                    "of one nearly in a line (in_line), lines and areas (not_point) and features with no place (empty) are left out and " +
                    "counted. Refused (too_few_for_a_plane, points_in_line) when no group makes a plane",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string", "x-layer": "point"},
                    "by": {"type": "string", "x-field-of": "layer"},
                    "heights_by": {"type": "string", "enum": ["raster", "$BY_FIELD"], "default": "raster"},
                    "raster": {"type": "string", "x-layer": "dem", "x-when": {"heights_by": ["raster"]}},
                    "height_field": {"type": "string", "x-field-of": "layer", "x-field-type": "number", "x-field-names": ["高程", "标高", "海拔", "elevation", "height", "altitude"], "x-when": {"heights_by": ["$BY_FIELD"]}},
                    "name": {"type": "string"}}}""",
                """{"layer": "煤层底板点", "by": "煤层", "heights_by": "field", "height_field": "高程", "name": "煤层底板_产状"}""",
            ),
            spec(
                RELIEF, "Relief round points",
                "Adds a layer of points: each point of [layer] with its fields and, from raster [raster] (a DEM in metres), the " +
                    "lowest and highest height of the pixels whose middles lie within [metres] metres of it on the ground (the " +
                    "pixel it lies in always among them) and the difference, the local relief, in fields min_height, max_height " +
                    "and relief (最低高程, 最高高程 and 起伏度 in Chinese). Pixels with no data are passed over. Named [name] (the " +
                    "layer's name and _relief unless given). Points off the raster (off_raster) or with no data round them " +
                    "(no_data) keep them empty and are counted; lines and areas are left out (not_point). Refused (not_points) for " +
                    "a layer with no points, (not_heights) for a raster of colours and (too_many) past $MAX_ZONE_PIXELS pixels to " +
                    "look at: take a shorter distance",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "raster"], "properties": {
                    "layer": {"type": "string", "x-layer": "point"},
                    "raster": {"type": "string", "x-layer": "dem"},
                    "metres": {"type": "number", "x-unit": "m", "exclusiveMinimum": 0, "maximum": ${MAX_BUFFER_METRES.toInt()}, "default": 100},
                    "name": {"type": "string"}}}""",
                """{"layer": "采样点", "raster": "高程", "metres": 100, "name": "采样点_起伏度"}""",
            ),
            spec(
                CLIMB, "Climb, grade and walking time",
                "Adds a copy of line layer [layer] with, from raster [raster] (a DEM in metres, its scale and offset applied) read " +
                    "at each line's start, every [metres] metres along it and its end (each height weighed from the four pixels round " +
                    "the place, so a line along a contour does not climb): the height at the start and end, the lowest and highest, " +
                    "the climb and fall in all, the length in metres, the mean grade in percent (start to end over the length) and the " +
                    "minutes to walk it there and back by Tobler's hiking function. Named [name] (the layer's name and _climb unless " +
                    "given). A line with no height keeps them empty and is counted (off_raster). Refused (no_lines) for a layer with " +
                    "no lines, (not_heights) for a raster of colours and (too_many) past $MAX_PROFILE_POINTS places: take a longer step",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "raster"], "properties": {
                    "layer": {"type": "string", "x-layer": "line"},
                    "raster": {"type": "string", "x-layer": "dem"},
                    "metres": {"type": "number", "x-unit": "m", "exclusiveMinimum": 0, "maximum": ${MAX_BUFFER_METRES.toInt()}, "default": 10},
                    "name": {"type": "string"}}}""",
                """{"layer": "路线", "raster": "高程", "metres": 10, "name": "路线_爬升"}""",
            ),
        )

        /** Each tool's menu group. */
        val GROUPS: Map<String, String> = mapOf(
            BUFFER to GEOMETRY, CLIP to OVERLAY, ERASE to OVERLAY, INTERSECT to OVERLAY, UNION to OVERLAY,
            MERGE to OVERLAY, LOCATION_JOIN to OVERLAY, FIELD_JOIN to OVERLAY,
            SIMPLIFY to GEOMETRY, SMOOTH to GEOMETRY, DENSIFY to GEOMETRY,
            CENTRES to GEOMETRY, AREA_TO_LINE to GEOMETRY, LINE_TO_AREA to GEOMETRY, POINTS_TO_LINE to GEOMETRY,
            VERTICES to GEOMETRY, SPLIT_LINES to GEOMETRY, BOUNDS to GEOMETRY, MOVE to GEOMETRY,
            THIESSEN to GEOMETRY, GRID to GEOMETRY, SINGLE_PARTS to GEOMETRY, SPLIT_BY_FIELD to GEOMETRY, EXTRACT to GEOMETRY,
            REPROJECT to GEOMETRY, PARALLEL to GEOMETRY, POINTS_ALONG to GEOMETRY, CHAINAGE to GEOMETRY, SNAP to GEOMETRY, CROSSINGS to GEOMETRY, PUSH to GEOMETRY,
            CHECK_GEOMETRY to CHECK, REPAIR_GEOMETRY to CHECK, FILL_HOLES to CHECK, DROP_SMALL to CHECK, DEDUPE to CHECK,
            FIELD_STATS to STATISTICS, SUMMARIZE to STATISTICS, MEASURE to STATISTICS, NEAREST to STATISTICS, CLUSTER to STATISTICS, ELLIPSE to STATISTICS, LINE_LENGTH to STATISTICS,
            CONTOUR to ELEVATION, SAMPLE to ELEVATION, SLOPE to ELEVATION, PROFILE to ELEVATION, ZONAL to ELEVATION, CLIMB to ELEVATION, RELIEF to ELEVATION, IDW to ELEVATION, ROUTE to ELEVATION,
            APPARENT_DIP to GEOLOGY, ATTITUDE_MEAN to GEOLOGY, FOLD_AXIS to GEOLOGY, OUTCROP to GEOLOGY, PLANE_THROUGH to GEOLOGY,
        )

        /** The figures field statistics (and clustering, its count of clusters) gives, in this order (each left out when there is none, a mean of no numbers say). */
        val FIGURES = listOf("features", "empty", "numbers", "not_numbers", "min", "max", "sum", "mean", "median", "sd", "distinct", "clusters")

        /** How many significant digits a figure of field statistics keeps. */
        const val FIGURE_DIGITS = 6

        private fun figures(s: FieldStats): Map<String, JsonElement> {
            fun n(v: Double?) = v?.let { JsonPrimitive(Numbers.significant(it, FIGURE_DIGITS)) }
            val figures = listOf(
                "features" to JsonPrimitive(s.features.toString()), "empty" to JsonPrimitive(s.empty.toString()),
                "numbers" to JsonPrimitive(s.numbers.toString()), "not_numbers" to JsonPrimitive(s.notNumbers.toString()),
                "min" to n(s.min), "max" to n(s.max), "sum" to n(s.sum), "mean" to n(s.mean), "median" to n(s.median), "sd" to n(s.sd),
                "distinct" to JsonPrimitive(s.distinct.toString()),
            ).mapNotNull { (k, v) -> v?.let { k to it } }.toMap()
            check(figures.keys.all { it in FIGURES })
            return mapOf(
                ToolResult.FIGURES to JsonObject(figures),
                ToolResult.COMMON to JsonArray(s.common.map { (value, count) -> JsonObject(mapOf("value" to JsonPrimitive(value), "count" to JsonPrimitive(count))) }),
            )
        }

        private fun classes(s: FieldStats): Map<String, JsonElement> {
            val all = figures(s)
            val kept = (all.getValue(ToolResult.FIGURES) as JsonObject).filterKeys { it in listOf("features", "empty", "distinct") }
            return all + (ToolResult.FIGURES to JsonObject(kept))
        }

        private fun result(made: Made): Map<String, JsonElement> = buildMap {
            put(ToolResult.LAYER, JsonPrimitive(made.layer.name))
            if (made.more.isNotEmpty()) put(ToolResult.LAYERS, JsonArray((listOf(made.layer) + made.more).map { JsonPrimitive(it.name) }))
            put(ToolResult.LEFT_OUT, JsonPrimitive(made.leftOut))
            made.why?.let { put(ToolResult.WHY, JsonPrimitive(it)) }
        }

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }
}
