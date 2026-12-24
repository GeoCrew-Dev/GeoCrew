package org.geocrew.storage

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.geocrew.core.edit.Attachment
import org.geocrew.core.edit.Capabilities
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.edit.LayerStore
import org.geocrew.core.edit.Saved
import org.geocrew.core.edit.packedFeatures
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.ProjectFormat.quote
import org.geocrew.core.project.Shapes
import org.geocrew.nativelib.VectorDataset

/**
 * Layer [layer] of an open [dataset] as the store of an edit buffer
 * (ADR 0005). The fields and capabilities are read once, when this is made;
 * the fields' ranges and options each time, as they can change while the layer is edited.
 * With [layerId], a project layer's id, its features keep attachments (ADR 0004),
 * and [changes] is told of what is written here.
 * VectorDataset does not report whether a layer takes new features, so that
 * follows random writes: both or neither for GeoPackage and Shapefile.
 */
class VectorLayerStore internal constructor(
    // Asked for each time: a project opens its file anew under a layer being edited when it makes a table (Project.relearn).
    private val from: () -> VectorDataset,
    private val layer: String,
    private val layerId: String?,
    private val changes: Changes?,
) : LayerStore {
    constructor(dataset: VectorDataset, layer: String, layerId: String? = null) : this({ dataset }, layer, layerId, null)

    private val dataset: VectorDataset get() = from()

    private val info = Json.parseToJsonElement(dataset.layerInfo(layer)).jsonObject

    private val plain: List<Field> = info.getValue("fields").jsonArray.map {
        val field = it.jsonObject
        Field(field.getValue("name").jsonPrimitive.content, FieldType.of(field.getValue("type").jsonPrimitive.content))
    }

    override val fields: List<Field>
        get() {
            val ranges = FieldConstraints.of(dataset, layer)
            // Options for text fields only: GeoCrew keeps no others.
            val options = FieldConstraints.options(dataset, layer)
            if (ranges.isEmpty() && options.isEmpty()) return plain
            return plain.map { f -> f.copy(range = ranges[f.name], options = options[f.name]?.takeIf { f.type == FieldType.STRING }) }
        }

    override val capabilities: Capabilities = info.getValue("capabilities").jsonObject.let { caps ->
        fun can(name: String) = caps[name]?.jsonPrimitive?.booleanOrNull == true
        Capabilities(add = can("randomWrite"), update = can("randomWrite"), delete = can("deleteFeature"), transactions = can("transactions"))
    }

    override fun feature(fid: Long): Feature? = dataset.feature(layer, fid)?.let { Json.decodeFromString(Feature.serializer(), it).straight() }

    override fun features(): List<Feature> = read { Json.decodeFromString(ListSerializer(Feature.serializer()), it) }

    override fun packed(): List<Feature> = read(::packedFeatures)

    /**
     * The features that meet [where], an SQLite expression, alone: the others are not read. Packed when [packed] says so. Null when
     * this layer cannot be read by a query, which the caller does without.
     */
    internal fun meeting(where: String, packed: Boolean): List<Feature>? {
        if (layerId == null) return null
        val parse: (String) -> List<Feature> = if (packed) ::packedFeatures else { it -> Json.decodeFromString(ListSerializer(Feature.serializer()), it) }
        return paged(dataset, layer, parse, where) { pages++ }?.map(Feature::straight)
    }

    private fun read(parse: (String) -> List<Feature>): List<Feature> =
        ((if (layerId != null) paged(dataset, layer, parse, null) { pages++ } else null) ?: parse(dataset.features(layer))).map(Feature::straight)

    /** How many pages this has read big layers in, for tests. */
    internal var pages = 0
        private set

    // A GeoPackage's fid is its table's rowid, whatever the column is called;
    // other formats are read through.
    override fun lastFid(): Long {
        val max = runCatching {
            val rows = Json.parseToJsonElement(dataset.sql("SELECT MAX(rowid) AS m FROM \"${layer.replace("\"", "\"\"")}\"")).jsonArray
            rows.single().jsonObject.getValue("properties").jsonObject["m"]
        }.getOrNull()
        if (max != null) return (max as? JsonPrimitive)?.longOrNull ?: -1
        return features().maxOfOrNull { it.fid } ?: -1
    }

    override fun add(geometry: JsonObject?, properties: JsonObject): Long {
        wrote()
        return dataset.add(layer, buildJsonObject { put("geometry", geometry ?: JsonNull); put("properties", properties) }.toString())
    }

    override fun update(fid: Long, properties: JsonObject, setGeometry: Boolean, geometry: JsonObject?) {
        val feature = buildJsonObject {
            if (setGeometry) put("geometry", geometry ?: JsonNull)
            put("properties", properties)
        }
        wrote()
        dataset.update(layer, fid, feature.toString())
    }

    override fun delete(fid: Long) {
        wrote()
        dataset.delete(layer, fid)
    }

    private fun wrote() {
        if (layerId != null) changes?.wrote(layerId)
    }

    override fun attachments(fid: Long): List<Attachment> = layerId?.let { AttachmentTables.of(dataset, it, fid) }.orEmpty()

    override fun setAttachments(fid: Long, attachments: List<Attachment>) {
        val id = layerId ?: return super.setAttachments(fid, attachments)
        AttachmentTables.set(dataset, layer, id, fid, attachments)
    }

    // What sync is to send, for a project linked to a workspace (Outbox); a layer outside a project has nothing to send.
    override fun saved(changes: List<Saved>) {
        val id = layerId ?: return
        Originals.record(dataset, layer, id, changes)
        Outbox.record(dataset, layer, id, changes, whole = { feature(it) }, attachmentsOf = { attachments(it) })
    }

    override fun begin() {
        changes?.begin()
        try {
            dataset.begin()
        } catch (e: Throwable) {
            changes?.end(false)
            throw e
        }
    }

    // The layer's count of features in GeoPackage's own table, put right with every save (see fixFeatureCounts).
    override fun commit() {
        dataset.commit()
        fixFeatureCounts(dataset, listOf(layer))
        changes?.end(true)
    }

    override fun rollback() {
        try {
            dataset.rollback()
        } finally {
            changes?.end(false)
        }
    }
}

/** This feature with its geometry in GeoJSON's own types ([Shapes.straight]), as another program may have made it of others. */
internal fun Feature.straight(): Feature = Shapes.straight(geometry).let { if (it === geometry) this else copy(geometry = it) }

// From how many features or vertices a layer is read in pages, and about how many a page has.
private const val PAGE_FEATURES = 5_000L
private const val PAGE_VERTICES = 100_000L

/**
 * Every feature of [layer] of [ds], a GeoPackage, by fid, made by [parse] of
 * the text GDAL writes them in: read a page at a time ([eachPage]), as the
 * text of a big layer whole takes several times the memory its features do.
 * With [where], an SQLite expression, only those that meet it. [read] hears of
 * each page. Null for a layer that cannot be read so, or that, whole, needs no pages.
 */
internal fun paged(ds: VectorDataset, layer: String, parse: (String) -> List<Feature>, where: String?, read: () -> Unit = {}): List<Feature>? {
    val size = sizeOf(ds, layer, where)
    if (where == null && size.features <= PAGE_FEATURES && size.vertices <= PAGE_VERTICES) return null
    val all = ArrayList<Feature>(size.features.toInt())
    val whole = eachPage(ds, layer, parse, where, size) {
        all += it
        read()
    }
    // An expression that asks for chance may let others through than were counted.
    return all.takeIf { whole && (where != null || it.size.toLong() == size.features) && (size.vertices == 0L || it.any { f -> f.geometry != null }) }
}

/**
 * Gives [take] the features of [layer] of [ds] that meet [where] (all of them
 * when it is null), of [size], by fid, a page of about [PAGE_VERTICES] vertices
 * at a time, with the columns [columns] of the table. False, once it has given
 * some or none, when the layer cannot be read so.
 */
internal fun eachPage(ds: VectorDataset, layer: String, parse: (String) -> List<Feature>, where: String?, size: Size = sizeOf(ds, layer, where), columns: String = "*", take: (List<Feature>) -> Unit): Boolean {
    val key = rows(ds, "SELECT name FROM pragma_table_info(${quote(layer)}) WHERE pk = 1").singleOrNull()?.get("name")
    if (key != "fid") return false // GDAL takes the fid from a column of that name alone
    val each = (PAGE_VERTICES * size.features / maxOf(size.vertices, 1)).coerceIn(1, PAGE_FEATURES)
    val also = if (where == null) "" else " AND ($where)"
    var last = Long.MIN_VALUE
    while (true) {
        LongWork.check()
        val page = parse(ds.sql("SELECT $columns FROM ${ProjectFormat.identifier(layer)} WHERE fid > $last$also ORDER BY fid LIMIT $each"))
        // Not the features' own fids, one after the other: whatever this is, it is not the layer.
        for (f in page) if (f.fid > last) last = f.fid else return false
        take(page)
        if (page.size < each) return true
    }
}
