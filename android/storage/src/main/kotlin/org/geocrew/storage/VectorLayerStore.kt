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
    private val dataset: VectorDataset,
    private val layer: String,
    private val layerId: String?,
    private val changes: Changes?,
) : LayerStore {
    constructor(dataset: VectorDataset, layer: String, layerId: String? = null) : this(dataset, layer, layerId, null)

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

    override fun feature(fid: Long): Feature? = dataset.feature(layer, fid)?.let { Json.decodeFromString(Feature.serializer(), it) }

    override fun features(): List<Feature> = Json.decodeFromString(ListSerializer(Feature.serializer()), dataset.features(layer))

    override fun packed(): List<Feature> = packedFeatures(dataset.features(layer))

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
