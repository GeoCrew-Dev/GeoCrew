package org.geocrew.storage

import java.io.File
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import org.geocrew.core.project.Places
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.places.PlaceColumns
import org.geocrew.core.project.places.PlaceFiles
import org.geocrew.core.project.places.PlaceFiles.Unusable
import org.geocrew.core.project.places.PlaceFiles.Wrong
import org.geocrew.core.project.places.PlaceName
import org.geocrew.nativelib.VectorDataset

/** Reads place names from a GeoPackage, as [PlaceFiles] does from text. */
object PlaceTables {
    /** Gives each feature with a name in [file]'s layers to [found], where the middle of it is; how many there were. A layer with no field that by its name holds them is passed over. */
    fun read(file: File, found: (PlaceName) -> Unit): Int {
        val ds = try {
            VectorDataset.open(file.path)
        } catch (e: Exception) {
            throw IOException("${file.name} cannot be read", e)
        }
        return ds.use {
            val layers = rows(ds, "SELECT table_name, column_name FROM gpkg_geometry_columns").mapNotNull { r -> (r["table_name"] ?: return@mapNotNull null) to (r["column_name"] ?: return@mapNotNull null) }
            if (layers.isEmpty()) throw Unusable(Wrong.NO_PLACE)
            val counts = layers.mapNotNull { (layer, geometry) -> read(ds, layer, geometry, found) }
            if (counts.isEmpty()) throw Unusable(Wrong.NO_NAME)
            counts.sum().also { if (it == 0) throw Unusable(Wrong.NOTHING) }
        }
    }

    // Null when no field has the names.
    private fun read(ds: VectorDataset, layer: String, geometry: String, found: (PlaceName) -> Unit): Int? {
        val info = Json.parseToJsonElement(ds.layerInfo(layer)).jsonObject
        val fields = info["fields"]?.jsonArray.orEmpty().mapNotNull { (it.jsonObject["name"] as? JsonPrimitive)?.contentOrNull }
        val columns = PlaceColumns.of(fields) ?: return null
        val srs = (info["srs"] as? JsonPrimitive)?.contentOrNull ?: Crs.LONGITUDE_LATITUDE
        val taken = (listOfNotNull(columns.name, columns.kind) + columns.others).distinct().map { fields[it] }
        val asked = (taken + geometry).joinToString { ProjectFormat.identifier(it) }
        var last = Long.MIN_VALUE
        var count = 0
        while (true) {
            val page = Json.parseToJsonElement(ds.sql("SELECT rowid AS _row, $asked FROM ${ProjectFormat.identifier(layer)} WHERE rowid > $last ORDER BY rowid LIMIT $PAGE")).jsonArray.map { it.jsonObject }
            if (page.isEmpty()) return count
            // The middle first, so that a county's border is one place to move to the other CRS.
            val middles = page.map { Places.middle(it["geometry"] as? JsonObject) }
            val degrees = Crs.transform(srs, Crs.LONGITUDE_LATITUDE, DoubleArray(page.size * 2) { i -> middles[i / 2]?.let { if (i % 2 == 0) it.first else it.second } ?: Double.NaN })
            for ((i, row) in page.withIndex()) {
                val said = row.getValue("properties").jsonObject
                fun at(field: Int?) = field?.let { (said[fields[it]] as? JsonPrimitive)?.contentOrNull?.trim() }.orEmpty()
                val (x, y) = degrees[2 * i] to degrees[2 * i + 1]
                if (at(columns.name).isEmpty() || !x.isFinite() || !y.isFinite()) continue
                found(PlaceName(at(columns.name), x, y, at(columns.kind), columns.others.map(::at).filter { it.isNotEmpty() && it != at(columns.name) }.distinct()))
                count++
            }
            last = (page.last().getValue("properties").jsonObject["_row"] as? JsonPrimitive)?.longOrNull ?: return count
        }
    }

    private const val PAGE = 5_000
}
