package org.geocrew.android.walk.map

import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import org.geocrew.android.MapListActions
import org.geocrew.android.MapNet
import org.geocrew.android.MapSourceActions
import org.geocrew.android.OnlineMaps
import org.geocrew.android.R
import org.geocrew.android.walk.Look
import org.geocrew.android.walk.Phone
import org.geocrew.android.walk.Walk
import org.geocrew.core.project.maps.MapTiler
import org.geocrew.storage.Projects
import org.geocrew.storage.Workspace
import org.junit.After
import org.junit.Test
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource

/** Basemaps other than Tianditu's: files in the GeoCrew folder, a map service's layers, MapTiler's; each from the map's menu. */
class BasemapsWalk : Walk() {
    private val project get() = if (look.chinese) "底图" else "Basemaps"

    @After
    fun forget() {
        for (map in graph.ownMaps.list.toList()) act(MapSourceActions.REMOVE, """{"id": "${map.id}"}""")
        graph.mapNet = OnlineMaps()
    }

    private fun picture(colour: String): ByteArray {
        val bitmap = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.parseColor(colour)) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun database(path: String, fill: (SQLiteDatabase) -> Unit) {
        val file = File(projects, path).apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use(fill)
    }

    // The world in [tile], from the farthest zoom to the fourth.
    private fun mbtiles(path: String, format: String, tile: ByteArray, json: String = "") = database(path) { db ->
        db.execSQL("CREATE TABLE metadata (name TEXT, value TEXT)")
        db.execSQL("CREATE TABLE tiles (zoom_level INTEGER, tile_column INTEGER, tile_row INTEGER, tile_data BLOB)")
        for ((k, v) in listOf("format" to format, "json" to json)) db.execSQL("INSERT INTO metadata VALUES (?, ?)", arrayOf(k, v))
        for (z in 0..3) for (x in 0 until (1 shl z)) for (y in 0 until (1 shl z)) db.execSQL("INSERT INTO tiles VALUES (?, ?, ?, ?)", arrayOf<Any>(z, x, y, tile))
    }

    // A vector tile whose layer "water" is one area over all of it, and "place" a name in its middle, written by hand: field
    // numbers and lengths as its format has them.
    private fun shapes(): ByteArray {
        fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
        // Move to (0, 0), three lines of 4096 (written 8192, as pairs of positive and negative are), close.
        val geometry = bytes(9, 0, 0, 26, 0x80, 0x40, 0, 0, 0x80, 0x40, 0xff, 0x3f, 0, 15)
        val feature = bytes(0x18, 3, 0x22, geometry.size) + geometry
        val layer = bytes(0x78, 2, 0x0a, 5) + "water".toByteArray() + bytes(0x12, feature.size) + feature + bytes(0x28, 0x80, 0x20)
        // A point at (1365, 691), written twice that: 105 E, 35 N in the tile 3/6/3. Its name, the first of the layer's keys and values.
        val point = bytes(0x12, 2, 0, 0, 0x18, 1, 0x22, 5, 9, 0xaa, 0x15, 0xe6, 0x0a)
        val name = "昆仑山 Kunlun".toByteArray()
        val places = bytes(0x78, 2, 0x0a, 5) + "place".toByteArray() + bytes(0x12, point.size) + point + bytes(0x1a, 4) + "name".toByteArray() +
            bytes(0x22, name.size + 2, 0x0a, name.size) + name + bytes(0x28, 0x80, 0x20)
        return bytes(0x1a, layer.size) + layer + bytes(0x1a, places.size) + places
    }

    // Tiles in longitude and latitude (CGCS2000), four of them each 10 degrees a side from 95 E, 45 N: only the north-west one is orange.
    private fun degrees(path: String) = database(path) { db ->
        db.execSQL("CREATE TABLE gpkg_spatial_ref_sys (srs_name TEXT, srs_id INTEGER PRIMARY KEY, organization TEXT, organization_coordsys_id INTEGER, definition TEXT, description TEXT)")
        db.execSQL("INSERT INTO gpkg_spatial_ref_sys VALUES ('CGCS2000', 4490, 'EPSG', 4490, '', '')")
        db.execSQL("CREATE TABLE gpkg_contents (table_name TEXT PRIMARY KEY, data_type TEXT, identifier TEXT, description TEXT, last_change TEXT, min_x REAL, min_y REAL, max_x REAL, max_y REAL, srs_id INTEGER)")
        db.execSQL("INSERT INTO gpkg_contents VALUES ('t', 'tiles', 't', '', '', 95, 25, 115, 45, 4490)")
        db.execSQL("CREATE TABLE gpkg_tile_matrix_set (table_name TEXT PRIMARY KEY, srs_id INTEGER, min_x REAL, min_y REAL, max_x REAL, max_y REAL)")
        db.execSQL("INSERT INTO gpkg_tile_matrix_set VALUES ('t', 4490, 95, 25, 115, 45)")
        db.execSQL("CREATE TABLE gpkg_tile_matrix (table_name TEXT, zoom_level INTEGER, matrix_width INTEGER, matrix_height INTEGER, tile_width INTEGER, tile_height INTEGER, pixel_x_size REAL, pixel_y_size REAL)")
        db.execSQL("INSERT INTO gpkg_tile_matrix VALUES ('t', 0, 2, 2, 256, 256, 0.0390625, 0.0390625)")
        db.execSQL("CREATE TABLE t (id INTEGER PRIMARY KEY, zoom_level INTEGER, tile_column INTEGER, tile_row INTEGER, tile_data BLOB)")
        for (x in 0..1) for (y in 0..1) db.execSQL("INSERT INTO t (zoom_level, tile_column, tile_row, tile_data) VALUES (0, ?, ?, ?)", arrayOf<Any>(x, y, picture(if (x == 0 && y == 0) ORANGE else PURPLE)))
    }

    private fun toBasemaps() {
        tap(R.string.map_menu)
        tap(R.string.menu_map)
        tap(R.string.tool_basemap)
        see(R.string.map_file_add)
    }

    private fun start() {
        act(Workspace.CREATE, """{"name": "$project", "language": "${if (look.chinese) "zh" else "en"}"}""")
        act(Workspace.CLOSE)
        open(project)
    }

    @Test
    fun filesInTheFolder() {
        look.oneOf(Look.ZH_DARK, Look.EN_WIDE)
        start()
        toBasemaps()
        shot("sheet")
        tap(R.string.map_file_add)
        see(words(R.string.map_file_none, projects.path))
        shot("no-files")
        tap(R.string.cancel)

        mbtiles("maps/green.mbtiles", "png", picture(GREEN))
        mbtiles("maps/shapes.mbtiles", "pbf", shapes(), """{"vector_layers":[{"id":"water"},{"id":"place"}]}""")
        degrees("maps/degrees.gpkg")
        File(projects, "maps/broken.pmtiles").writeText("PMTiles, or so it says")
        tap(R.string.map_file_add)
        see("green")
        shot("files")
        tap("broken")
        tap(R.string.save)
        see(R.string.map_file_damaged)
        shot("damaged")
        tap("green")
        // Its name in place of the other file's, as nothing was typed.
        type(R.string.own_map_name, if (look.chinese) "离线影像" else "Offline imagery")
        shot("named")
        hideKeyboard()
        tap(R.string.save)
        see(R.string.map_menu)
        seeOnMap(GREEN, 105.0, 35.0)
        shot("pictures")

        toBasemaps()
        tap(R.string.map_file_add)
        tap("shapes")
        tap(R.string.save)
        seeOnMap("#a9cde8", 109.0, 35.0)
        shot("shapes")
        val name = nameAt(105.0, 35.0)

        toBasemaps()
        tap(R.string.map_file_add)
        tap("degrees")
        tap(R.string.save)
        // Where its tiles meet, at 105 E, 35 N: each side of it as it is in the file.
        seeOnMap(ORANGE, 104.5, 35.4, reach = 2)
        seeOnMap(PURPLE, 105.5, 35.4, reach = 2)
        seeOnMap(PURPLE, 104.5, 34.6, reach = 2)
        shot("degrees")

        // Gone from the folder: said, and it stays until read.
        File(projects, "maps/degrees.gpkg").delete()
        toBasemaps()
        tap("shapes")
        seeOnMap("#a9cde8", 109.0, 35.0)
        toBasemaps()
        tap("degrees")
        see(words(R.string.map_file_gone_shown, "degrees"))
        shot("gone")
        tap(R.string.ok)

        toBasemaps()
        tap(R.string.delete, beside = "shapes")
        see(R.string.map_file_remove_body)
        shot("remove")
        tap(R.string.delete)
        gone("shapes")
        check(File(projects, "maps/shapes.mbtiles").isFile) { "the file itself stays" }
        name?.let { throw AssertionError(it) }
    }

    @Test
    fun severalAtOnce() {
        look.oneOf(Look.ZH_BIG, Look.EN_LIGHT)
        start()
        mbtiles("maps/green.mbtiles", "png", picture(GREEN))
        mbtiles("maps/purple.mbtiles", "png", picture(PURPLE))
        for (name in listOf("green", "purple")) {
            toBasemaps()
            tap(R.string.map_file_add)
            tap(name)
            tap(R.string.save)
            // Not "Save": the map has one of its own.
            gone(R.string.own_map_name)
        }
        seeOnMap(PURPLE, 105.0, 35.0)
        toBasemaps()
        shot("sheet")
        tap(R.string.basemap_over, beside = "green")
        gone(R.string.map_file_add)
        seeOnMap(GREEN, 105.0, 35.0)

        tap(R.string.map_menu)
        tap(R.string.map_layers)
        tap(R.string.files_more, beside = "purple")
        shot("menu")
        tap(R.string.move_up)
        back()
        seeOnMap(PURPLE, 105.0, 35.0)
        tap(R.string.map_menu)
        tap(R.string.map_layers)
        tap(R.string.files_more, beside = "purple")
        tap(R.string.raster_remove)
        gone("purple")
        shot("one")
        // It is so when the project is opened again.
        back()
        seeOnMap(GREEN, 105.0, 35.0)
        act(Workspace.CLOSE)
        open()
        open(project)
        seeOnMap(GREEN, 105.0, 35.0)
    }

    // Null when the name at a place is written there in dark letters; else what there is instead, to tell why. An emulator
    // that draws no picture on the map at all, a red one put there for a test neither, cannot tell: then it is enough that
    // the map has the name in its place, with its picture made.
    private fun nameAt(longitude: Double, latitude: Double): String? {
        var said = ""
        fun near(seen: (Int) -> Boolean): Boolean {
            repeat(20) {
                val (x, y) = onMap { view, map ->
                    val corner = IntArray(2).also(view::getLocationOnScreen)
                    map.projection.toScreenLocation(LatLng(latitude, longitude)).let { it.x.toInt() + corner[0] to it.y.toInt() + corner[1] }
                }
                val screen = checkNotNull(Phone.automation.takeScreenshot()).let { s -> s.copy(Bitmap.Config.ARGB_8888, false).also { s.recycle() } }
                val colours = (-40..40).flatMap { dy -> (-80..80).map { dx -> screen.getPixel((x + dx).coerceIn(0, screen.width - 1), (y + dy).coerceIn(0, screen.height - 1)) } }
                screen.recycle()
                if (colours.any(seen)) return true
                said = colours.groupingBy { "#%06x".format(it and 0xffffff) }.eachCount().entries.sortedByDescending { it.value }.take(12).joinToString { "${it.key} ${it.value}" }
                Thread.sleep(300)
            }
            return false
        }
        if (near { maxOf(Color.red(it), Color.green(it), Color.blue(it)) < 0x70 }) return null
        val name = "place:#3d3a36=昆仑山 Kunlun"
        val (there, made) = onMap { _, map ->
            val style = map.style!!
            val at = map.projection.toScreenLocation(LatLng(latitude, longitude))
            val there = style.layers.filter { it is SymbolLayer }.any { map.queryRenderedFeatures(at, it.id).isNotEmpty() }
            val made = style.getImage(name) != null
            style.addImage("walk-red", Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) })
            style.addSource(GeoJsonSource("walk-red", """{"type": "Point", "coordinates": [$longitude, $latitude]}"""))
            style.addLayer(SymbolLayer("walk-red", "walk-red").withProperties(PropertyFactory.iconImage("walk-red"), PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true)))
            there to made
        }
        val red = near { Color.red(it) > 0xd0 && Color.green(it) < 0x40 && Color.blue(it) < 0x40 }
        onMap { _, map -> map.style!!.apply { removeLayer("walk-red"); removeSource("walk-red") } }
        // The same picture for the tile's own place: tells the tile from the name.
        if (there) onMap { _, map ->
            val style = map.style!!
            val names = style.layers.filterIsInstance<SymbolLayer>().first { it.sourceLayer.isNotEmpty() && map.queryRenderedFeatures(map.projection.toScreenLocation(LatLng(latitude, longitude)), it.id).isNotEmpty() }
            style.addLayer(
                SymbolLayer("walk-red", names.sourceId).apply { sourceLayer = names.sourceLayer }
                    .withProperties(PropertyFactory.iconImage("walk-red"), PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true)),
            )
        }
        val own = there && near { Color.red(it) > 0xd0 && Color.green(it) < 0x40 && Color.blue(it) < 0x40 }
        onMap { _, map -> map.style!!.removeLayer("walk-red") }
        Log.w("walk", "name on the vector tile: in its place $there, its picture made $made; a red picture there shows $red, of the tile's own $own")
        return "no name on the map at $longitude, $latitude: in its place $there, its picture made $made; a red picture there shows $red, of the tile's own $own; the colours there $said"
    }

    /** What a map service or a provider answers, by a word in the address asked. */
    private fun answers(vararg said: Pair<String, Pair<Int, String>>) {
        graph.mapNet = object : MapNet {
            override fun <T> get(url: String, read: (code: Int, body: InputStream) -> T): T {
                val (code, text) = said.firstOrNull { it.first in url }?.second ?: throw IOException("no net")
                return read(code, text.byteInputStream())
            }
        }
    }

    @Test
    fun aMapServicesLayers() {
        look.oneOf(Look.ZH_BIG, Look.EN_WIDE)
        start()
        answers()
        toBasemaps()
        tap(R.string.map_service_add)
        // Another address for each look: the app has the last service it read at hand, and would not ask.
        val address = "https://geo.example.org/${look.folder}/wms?tk=a1b2c3d4"
        type(R.string.map_service_address, address)
        shot("address")
        hideKeyboard()
        tap(R.string.map_service_read)
        see(R.string.map_service_no_connection)
        shot("no-connection")
        // It turns dark half way: what was typed stays.
        val dark = look.dark
        dark(!dark)
        see(address)
        dark(dark)
        answers("geo.example.org" to (200 to "<html>welcome</html>"))
        tap(R.string.map_service_read)
        see(R.string.map_service_not_one)
        val layers = (1..60).joinToString("") { "<Layer><Name>l$it</Name><Title>${if (look.chinese) "1:20万 第 $it 幅" else "Sheet $it, 1:200 000"}</Title></Layer>" }
        answers(
            "geo.example.org" to (
                200 to """<WMS_Capabilities version="1.3.0"><Service><Title>${if (look.chinese) "某省地质图" else "Geology"}</Title></Service><Capability><Request><GetMap><Format>image/png</Format></GetMap></Request>
                    <Layer><Title>${if (look.chinese) "某省" else "Province"}</Title><CRS>EPSG:4490</CRS>$layers</Layer>
                    <Layer><Name>old</Name><Title>Xi'an 80</Title><CRS>EPSG:2383</CRS></Layer></Capability></WMS_Capabilities>"""
                ),
        )
        tap(R.string.map_service_read)
        val sheet = if (look.chinese) "1:20万 第 1 幅" else "Sheet 1, 1:200 000"
        see(sheet)
        shot("layers")
        type(R.string.map_service_find, "80")
        // With the letters large there is room for no more than the service's name over the keyboard.
        hideKeyboard()
        see(words(R.string.map_service_grid, "EPSG:2383"))
        shot("cannot-show")
        type(R.string.map_service_find, "l1")
        hideKeyboard()
        tap(sheet)
        see(R.string.map_service_add_layer)
        shot("add")
        tap(R.string.save)
        gone(R.string.map_service_add_layer)
        see(R.string.map_menu)
        toBasemaps()
        see(sheet)
        shot("added")
    }

    @Test
    fun mapTilersMaps() {
        look.oneOf(Look.ZH_BIG, Look.EN_LIGHT)
        start()
        answers("maptiler" to (403 to "Invalid key"))
        toBasemaps()
        tap(R.string.maptiler_add)
        tap(R.string.maptiler_satellite)
        type(R.string.maptiler_key, "not a key")
        see(R.string.maptiler_key_wrong)
        type(R.string.maptiler_key, "abcdef123456")
        shot("typing")
        hideKeyboard()
        tap(R.string.save)
        see(R.string.maptiler_key_refused)
        shot("refused")
        answers("maptiler" to (200 to """{"tiles": ["x"], "maxzoom": 20}"""))
        tap(R.string.save)
        gone(R.string.maptiler_key)
        see("© MapTiler")
        see("© OpenStreetMap contributors")
        shot("credit")
        check(graph.ownMaps.hasKey(MapTiler.ID))
        // The next needs no key typed.
        toBasemaps()
        tap(R.string.maptiler_add)
        see(R.string.map_key_kept)
        tap(R.string.maptiler_topo)
        tap(R.string.save)
        gone(R.string.maptiler_key)
        toBasemaps()
        tap(R.string.map_key_change, nth = 0)
        shot("change-key")
        tap(R.string.cancel)

        // Handed to teammates: a file, with no key in it.
        tap(R.string.map_list_send)
        see(R.string.map_list_no_keys)
        shot("send")
        tap(R.string.map_list_write)
        see(R.string.share)
        shot("sent")
        val file = File(projects, Projects.EXPORTS).listFiles().orEmpty().single { it.extension == "json" }
        check("abcdef123456" !in file.readText()) { "the key is in the file" }
        tap(R.string.ok)
        // The system's own page picks the file on the other phone: added here as that does, then its key asked for.
        for (map in graph.ownMaps.list.toList()) act(MapSourceActions.REMOVE, """{"id": "${map.id}"}""")
        act(MapListActions.IMPORT, """{"path": "${Projects.EXPORTS}/${file.name}"}""")
        val name = "MapTiler " + words(R.string.maptiler_topo)
        see(name)
        see(R.string.map_needs_key)
        shot("needs-key")
        tap(name)
        see(R.string.map_key_fill)
        shot("fill-key")
        tap(R.string.cancel)
    }

    private companion object {
        const val GREEN = "#2e7d32"
        const val ORANGE = "#ef6c00"
        const val PURPLE = "#6a1b9a"
    }
}
