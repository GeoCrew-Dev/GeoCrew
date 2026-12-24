package org.geocrew.android.walk.map

import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.tan
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.android.MapSourceActions
import org.geocrew.android.R
import org.geocrew.android.walk.Look
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.maps.Gcj02
import org.geocrew.storage.Projects
import org.geocrew.storage.Workspace
import org.junit.After
import org.junit.Test

/**
 * A basemap in GCJ-02: the point lies beside its crossing, comes to lie on it once the map is said to be shifted, and one
 * placed there is kept where it truly is, in the project's file and in what is exported.
 */
class ShiftWalk : Walk() {
    // Where the point truly is, and where such a map has the place.
    private val truly = Sample.LONGITUDE + 0.015 to Sample.LATITUDE + 0.01
    private val there = Gcj02.shown(truly.first, truly.second)

    @After
    fun forget() {
        for (map in graph.ownMaps.list.toList()) act(MapSourceActions.REMOVE, """{"id": "${map.id}"}""")
    }

    // A map drawn as one in GCJ-02 is: green, with a purple crossing where it has the place.
    private fun basemap() {
        val file = File(projects, "maps/shifted.mbtiles").apply { parentFile!!.mkdirs() }
        val column = (there.first + 180) / 360 * (1 shl ZOOM)
        val row = (1 - ln(tan(PI / 4 + there.second * PI / 360)) / PI) / 2 * (1 shl ZOOM)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE metadata (name TEXT, value TEXT)")
            db.execSQL("CREATE TABLE tiles (zoom_level INTEGER, tile_column INTEGER, tile_row INTEGER, tile_data BLOB)")
            db.execSQL("INSERT INTO metadata VALUES ('format', 'png')")
            for (x in column.toInt() - 3..column.toInt() + 3) for (y in row.toInt() - 3..row.toInt() + 3) {
                val tile = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.parseColor(GREEN)) }
                val (px, py) = ((column - x) * 256).toFloat() to ((row - y) * 256).toFloat()
                Canvas(tile).drawRect(px - 20, py - 20, px + 20, py + 20, Paint().apply { color = Color.parseColor(PURPLE) })
                val png = ByteArrayOutputStream().also { tile.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
                db.execSQL("INSERT INTO tiles VALUES (?, ?, ?, ?)", arrayOf<Any>(ZOOM, x, (1 shl ZOOM) - 1 - y, png))
            }
        }
    }

    private fun toBasemaps() {
        tap(R.string.map_menu)
        tap(R.string.menu_map)
        tap(R.string.tool_basemap)
        see(R.string.map_file_add)
    }

    // Half way between the two places, both of them on the screen.
    private fun toBoth() {
        act("map.go_to", """{"longitude": ${(truly.first + there.first) / 2}, "latitude": ${(truly.second + there.second) / 2}, "zoom": 14}""")
        until("the map to be there") { onMap { _, map -> abs(map.cameraPosition.zoom - 14) < 0.05 } }
    }

    // Whether [bytes] have the shifted place anywhere: written out, or as GeoPackage's shapes have their numbers.
    private fun shiftedIn(bytes: ByteArray): Boolean {
        val text = String(bytes, Charsets.ISO_8859_1)
        if ("%.4f".format(java.util.Locale.ROOT, there.first).dropLast(1) in text || "%.4f".format(java.util.Locale.ROOT, there.second).dropLast(1) in text) return true
        val numbers = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return (0..bytes.size - 8).any { i -> numbers.getDouble(i).let { abs(it - there.first) < 1e-4 || abs(it - there.second) < 1e-4 } }
    }

    @Test
    fun aShiftedBasemap() {
        look.oneOf(Look.ZH_DARK, Look.EN_LIGHT)
        val layer = if (look.chinese) "露头点" else "Outcrop points"
        basemap()
        act(Workspace.CREATE, """{"name": "SHIFT", "language": "${if (look.chinese) "zh" else "en"}"}""")
        act(Workspace.LAYER_CREATE, """{"name": "$layer", "template": "field-point", "language": "${if (look.chinese) "zh" else "en"}"}""")
        act(Workspace.LAYER_STYLE, """{"layer": "$layer", "style": {"color": "$YELLOW", "size": 8}}""")
        act(Editing.START, """{"layer": "$layer"}""")
        act(Editing.ADD, """{"layer": "$layer", "geometry": {"type": "Point", "coordinates": [${truly.first}, ${truly.second}]}}""")
        act(Editing.SAVE_ALL)
        act(Workspace.CLOSE)
        open("SHIFT")
        toBasemaps()
        tap(R.string.map_file_add)
        tap("shifted")
        tap(R.string.save)
        toBoth()
        // As the map is: the point half a kilometre beside its crossing.
        seeOnMap(PURPLE, there.first, there.second)
        seeOnMap(YELLOW, truly.first, truly.second, reach = 4)
        shot("beside")

        toBasemaps()
        val switch = words(R.string.map_shifted, "shifted")
        scrollTo(switch)
        shot("switch")
        tap(switch)
        back()
        seeOnMap(YELLOW, there.first, there.second, reach = 4)
        shot("on-it")

        // One placed at the crosshair, which is over the crossing: its form and the file have where that truly is.
        act("map.go_to", """{"longitude": ${truly.first}, "latitude": ${truly.second}, "zoom": 17}""")
        until("the map to be closer") { onMap { _, map -> map.cameraPosition.zoom >= 16.9 } }
        tap(R.string.map_place)
        tap(layer)
        tap(R.string.place_here)
        see("%.7f".format(java.util.Locale.ROOT, truly.first).trimEnd('0'))
        shot("placed")
        tap(R.string.save)
        see(R.string.map_unsaved_short)
        act(Editing.SAVE_ALL)
        val features = act(Workspace.FEATURES, """{"layer": "$layer"}""").jsonObject.getValue("features").jsonArray
        val places = features.map { f -> (f.jsonObject.getValue("geometry") as JsonObject).getValue("coordinates").jsonArray.map { it.jsonPrimitive.double } }
        check(places.size == 2 && places.all { abs(it[0] - truly.first) < 1e-6 && abs(it[1] - truly.second) < 1e-6 }) { "$places, not $truly" }

        for (format in listOf("geojson", "gpkg", "kml")) act(Workspace.EXPORT, """{"format": "$format"}""")
        tap(R.string.map_leave)
        see(R.string.project_new)
        val files = File(projects, "${ProjectFormat.PROJECTS}/SHIFT").walkTopDown().filter { it.isFile }.toList() + File(projects, Projects.EXPORTS).walkTopDown().filter { it.isFile }
        check(files.size >= 4) { "$files" }
        for (f in files) check(!shiftedIn(f.readBytes())) { "${f.name} has the shifted place" }

        // Off again, it is drawn where it is.
        open("SHIFT")
        toBasemaps()
        scrollTo(switch)
        tap(switch)
        back()
        toBoth()
        seeOnMap(YELLOW, truly.first, truly.second, reach = 4)
    }

    private companion object {
        const val ZOOM = 15
        const val GREEN = "#2e7d32"
        const val PURPLE = "#8e24aa"
        const val YELLOW = "#fdd835"
    }
}
