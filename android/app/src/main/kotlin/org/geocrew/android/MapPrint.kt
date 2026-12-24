package org.geocrew.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.BlockCell
import org.geocrew.core.project.ChineseCrs
import org.geocrew.core.project.Filters
import org.geocrew.core.project.Locator
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.MapDrawing
import org.geocrew.core.project.MapSheet
import org.geocrew.core.project.Paper
import org.geocrew.core.project.PrintFeature
import org.geocrew.core.project.PrintLayout
import org.geocrew.core.project.PrintLook
import org.geocrew.core.project.PrintWords
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Shapes.Box
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.report.PdfFile
import org.geocrew.core.report.PdfPaper
import org.geocrew.core.report.Picture
import org.geocrew.core.report.PngFile
import org.geocrew.core.style.StyleRule
import org.geocrew.core.style.boundText
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.storage.Crs
import org.geocrew.storage.Workspace

/** The ground a map on paper is asked of: between [corners] (longitude and latitude), as the screen has it at [zoom]; null when it is of no screen. */
internal class PrintPlace(val project: String, val corners: List<Pair<Double, Double>>, val zoom: Double?)

/** Why there is no map on paper, by one of [MapPrintActions]' codes; [count] is how many sheets, or features, it would take. */
internal class Unprinted(val code: String, val count: Long = 0) : Exception("$code $count")

/**
 * Maps on paper (ADR 0006): the layers and rasters the phone shows, drawn
 * again at a scale over as many sheets as [PrintLayout] says, into a PDF or
 * pictures. What is on a sheet is read for that sheet, a few hundred features
 * at a time, and let go with it: neither a big layer nor many sheets have to
 * fit in the memory. [act] runs an action of the open project, and
 * [context], for the words on it, is needed only to [write]; everything here blocks, off the main thread, and stops where [LongWork] says.
 */
internal class MapPrint(
    private val context: Context?,
    private val act: suspend (String, JsonObject) -> Outcome,
    private val move: (from: String, to: String, xy: DoubleArray) -> DoubleArray = Crs::transform,
    private val zh: Boolean = context == null || AppLanguage.speaking(context) != "en",
) {
    /** What is to be drawn: [leaves] in [srs], of the layers [shown] (the top one first) of the project as [about] has it. One sheet of 1:[fits] would hold all that was asked for. */
    class Plan(val about: JsonObject, val srs: String, val srsName: String, val leaves: List<PrintLayout.Leaf>, val shown: List<JsonObject>, val zoom: Double?, val fits: Int? = null)

    /** The [file] and what is not in it: [empty] sheets with nothing on them, the layers and rasters it is [without], and whether the team lets some not leave. */
    class Made(val file: File, val sheets: Int, val empty: Int, val without: List<String>, val withheld: Boolean)

    private fun output(o: Outcome): JsonObject? = (o as? Outcome.Done)?.output as? JsonObject
    private val phone: Context get() = checkNotNull(context)
    private fun JsonObject.word(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun text(id: Int, vararg with: Any) = phone.getString(id, *with)

    /** What [place] comes to laid out as [layout] says, of the layers [only] when given. Throws [Unprinted]. */
    suspend fun plan(place: PrintPlace, layout: PrintLayout, only: Set<String>? = null): Plan {
        val about = output(act(Workspace.CURRENT, JsonObject(emptyMap()))) ?: throw Unprinted(MapPrintActions.EMPTY)
        val shown = (about["layers"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .filter { it.word("visible") != "false" && it.word("geometry") != org.geocrew.storage.NO_SHAPES && (only == null || it.word("name") in only) }
        // The features that get a sheet each, where they are.
        val each = if (layout.split == PrintLayout.Split.FEATURES) try {
            eachOf(layout.layer ?: throw Unprinted(MapPrintActions.NO_FEATURES))
        } catch (_: Unread) {
            // Gone since, or its filter cannot be used.
            throw Unprinted(MapPrintActions.NO_FEATURES)
        } else emptyList()
        val all = if (each.isEmpty()) place.corners.map { Xy(it.first, it.second) } else each.flatMap { ring(it.second) }
        val round = Shapes.box(all) ?: throw Unprinted(MapPrintActions.EMPTY)
        val middle = Xy((round.minX + round.maxX) / 2, (round.minY + round.maxY) / 2)
        if (layout.split != PrintLayout.Split.FEATURES && (round.maxX - round.minX > MOST_DEGREES || round.maxY - round.minY > MOST_DEGREES)) throw Unprinted(MapPrintActions.TOO_WIDE)
        val srs = layout.srs ?: paperCrs(middle.x, middle.y) ?: throw Unprinted(MapPrintActions.OUTSIDE)
        if (!trueTo(srs, middle)) throw Unprinted(if (layout.srs == null) MapPrintActions.OUTSIDE else MapPrintActions.BAD_CRS)
        fun boxOf(points: List<Xy>): Box = moved(Crs.LONGITUDE_LATITUDE, srs, points)?.let(Shapes::box) ?: throw Unprinted(MapPrintActions.OUTSIDE)
        val view = boxOf(all)
        val fits = if (layout.split == PrintLayout.Split.ONE) MapSheet.of(view, layout.size, layout.block, layout.landscape)?.scale else null
        val leaves = try {
            layout.sheets(view, each.map { (name, box) -> name to boxOf(edge(box)) })
        } catch (e: PrintLayout.Unfit) {
            throw Unprinted(
                when (e.why) {
                    PrintLayout.Why.TOO_WIDE -> MapPrintActions.TOO_WIDE
                    PrintLayout.Why.TOO_MANY -> MapPrintActions.TOO_MANY
                    PrintLayout.Why.SCALE -> MapPrintActions.NO_SCALE
                    PrintLayout.Why.NO_FEATURES -> MapPrintActions.NO_FEATURES
                },
                e.count,
            )
        }
        val name = output(act(Workspace.CRS_DESCRIBE, buildJsonObject { put("srs", srs) }))?.word("name") ?: srs
        return Plan(about, srs, if (zh) ChineseCrs.of(name) ?: name else name, leaves, shown, place.zoom.takeIf { layout.split == PrintLayout.Split.ONE }, fits)
    }

    // Each feature of [layer] its filter lets through, by its name, and the box round it in longitude and latitude.
    private suspend fun eachOf(layer: String): List<Pair<String?, Box>> {
        val fids = fidsIn(layer, WORLD)
        if (fids.isEmpty()) throw Unprinted(MapPrintActions.NO_FEATURES)
        if (fids.size > PrintLayout.MOST) throw Unprinted(MapPrintActions.TOO_MANY, fids.size.toLong())
        val read = read(layer, fids, Crs.LONGITUDE_LATITUDE) ?: throw Unprinted(MapPrintActions.NO_FEATURES)
        val field = nameField(read)
        return (read["features"] as? JsonArray).orEmpty().mapNotNull { f ->
            val o = f as? JsonObject ?: return@mapNotNull null
            val box = (o["geometry"] as? JsonObject)?.let(Shapes::box) ?: return@mapNotNull null
            (field?.let { (o["properties"] as? JsonObject)?.word(it) }?.takeIf { it.isNotBlank() } ?: "#${o.word("id")}") to box
        }
    }

    private suspend fun fidsIn(layer: String, view: Box): LongArray {
        val o = act(Workspace.IN_VIEW, buildJsonObject { put("layer", layer); putJsonArray("view") { for (v in listOf(view.minX, view.minY, view.maxX, view.maxY)) add(JsonPrimitive(v)) } })
        val fids = output(o)?.get("fids") as? JsonArray ?: throw Unread()
        return LongArray(fids.size) { (fids[it] as JsonPrimitive).longOrNull ?: -1 }
    }

    private class Unread : Exception()

    // Features [fids] of [layer] in [srs], those that may leave the team; null when none may.
    private suspend fun read(layer: String, fids: LongArray, srs: String): JsonObject? {
        val o = act(Workspace.FEATURES, buildJsonObject { put("layer", layer); put("srs", srs); put("leaving", true); putJsonArray("fids") { fids.forEach { add(JsonPrimitive(it)) } } })
        if ((o as? Outcome.Failed)?.code == Workspace.ONLINE_PROJECT) return null
        return output(o) ?: throw Unread()
    }

    private fun moved(from: String, to: String, points: List<Xy>): List<Xy>? {
        val xy = DoubleArray(points.size * 2) { i -> points[i / 2].let { if (i % 2 == 0) it.x else it.y } }
        val out = runCatching { move(from, to, xy) }.getOrNull() ?: return null
        return if (out.all { it.isFinite() }) List(points.size) { Xy(out[2 * it], out[2 * it + 1]) } else null
    }

    private fun ring(b: Box) = listOf(Xy(b.minX, b.minY), Xy(b.maxX, b.minY), Xy(b.maxX, b.maxY), Xy(b.minX, b.maxY))

    // Points along the edges of [b], which are bent in another CRS.
    private fun edge(b: Box): List<Xy> = (0..EDGE).flatMap { i ->
        val (x, y) = b.minX + (b.maxX - b.minX) * i / EDGE to b.minY + (b.maxY - b.minY) * i / EDGE
        listOf(Xy(x, b.minY), Xy(x, b.maxY), Xy(b.minX, y), Xy(b.maxX, y))
    }

    // Whether a unit of [srs] is a metre of the ground at [at], both ways: not so for degrees, for feet, for Web Mercator away from the equator, or far from where the CRS is for. The scale would be wrong.
    private fun trueTo(srs: String, at: Xy): Boolean {
        val d = 0.01
        val p = moved(Crs.LONGITUDE_LATITUDE, srs, listOf(at, Xy(at.x, at.y + d), Xy(at.x + d, at.y))) ?: return false
        val r = Math.toRadians(at.y)
        val (north, east) = 111_132.95 - 559.82 * cos(2 * r) + 1.175 * cos(4 * r) to 111_412.84 * cos(r) - 93.5 * cos(3 * r)
        return abs(hypot(p[1].x - p[0].x, p[1].y - p[0].y) / (north * d) - 1) < OFF && abs(hypot(p[2].x - p[0].x, p[2].y - p[0].y) / (east * d) - 1) < OFF
    }

    /** Draws [plan] into a file in [dir], called [title] or the project's name; for an [online] project a sheet is looked at first for whether anything on it may leave the team. [said] hears which sheet of how many it is at. Throws [Unprinted]. */
    fun write(plan: Plan, layout: PrintLayout, title: String, project: String, dir: File, online: Boolean, said: (at: Int, of: Int) -> Unit = { at, of -> LongWork.at(at - 1, of) }): Made = Writing(plan, layout, title.trim(), online, said).use { w ->
        val name = title.trim().ifEmpty { project }
        val pages = runBlocking { w.pages() }
        if (pages.isEmpty()) throw Unprinted(if (w.withheld) MapPrintActions.WITHHELD else MapPrintActions.EMPTY)
        val file = writeExport(dir, name, if (!layout.picture) "pdf" else if (pages.size == 1) "png" else "zip") { out ->
            if (layout.picture) w.pictures(pages, out) else w.pdf(pages, name, out)
            // Known once all is read: what the team keeps to itself was all there was.
            if (w.drawn == 0L && !w.sheeted) throw Unprinted(if (w.withheld) MapPrintActions.WITHHELD else MapPrintActions.EMPTY)
        } ?: throw Unprinted(MapPrintActions.NOT_WRITTEN)
        Made(file, pages.size, plan.leaves.size - pages.size, w.without.toList(), w.withheld)
    }

    private inner class Writing(val plan: Plan, val layout: PrintLayout, val title: String, val online: Boolean, val said: (Int, Int) -> Unit) : AutoCloseable {
        /** A sheet with something on it: the features of each layer that show there, and the rasters. */
        inner class Page(val leaf: PrintLayout.Leaf, val fids: Map<String, LongArray>, val rasters: List<SheetRaster>)

        val without = LinkedHashSet<String>()
        var withheld = false
        var drawn = 0L
        var sheeted = false
        private val dir = File(phone.cacheDir, "print-${System.nanoTime()}").apply { mkdirs() }
        private val names = plan.shown.mapNotNull { it.word("name") }
        private val byName = plan.shown.associateBy { it.word("name") }
        private val overview: Locator? by lazy { if (layout.locator == null) null else runBlocking { overview() } }

        // The layers from the bottom up, and the rasters by how many layers are under them.
        private val order = ArrayList<String>()
        private val between = ArrayList<Pair<Int, RasterInfo>>()

        init {
            val rasters = if (layout.rasters) listedRasters(plan.about).associateBy { rasterKey(it.name) } else emptyMap()
            for (slot in MapStack.of(listedTree(plan.about)).slots.reversed()) {
                for (key in slot.layers.reversed()) layerOf(key)?.takeIf { it in byName }?.let(order::add)
                rasters[slot.sheet]?.takeIf { it.visible }?.let { r -> if (r.missing) without += r.name else between += order.size to r }
            }
            for (n in names.reversed()) if (n !in order) order += n
        }

        override fun close() {
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
        }

        private fun lonLat(b: Box): Box? = moved(plan.srs, Crs.LONGITUDE_LATITUDE, edge(b))?.let(Shapes::box)

        /** The sheets that have something on them. */
        suspend fun pages(): List<Page> {
            val files = between.mapNotNull { (at, r) -> runCatching { RasterTiles.fileFor(phone, r) }.getOrNull()?.let { Triple(at, r, it) } ?: null.also { without += r.name } }
            val pages = plan.leaves.mapNotNull { leaf ->
                LongWork.check()
                val ground = around(leaf.sheet)
                val view = lonLat(ground) ?: throw Unprinted(MapPrintActions.OUTSIDE)
                val layers = atZoom(plan.shown, zoomOf(leaf.sheet).toInt()).filter { it.word("visible") != "false" }.mapNotNull { it.word("name") }
                val fids = layers.associateWith { name ->
                    if (name in without) LongArray(0) else try { fidsIn(name, view) } catch (_: Unread) { without += name; LongArray(0) }
                }.filterValues { it.isNotEmpty() }.let { all -> if (!online) all else all.filter { (name, some) -> leaves(name, some) } }
                val rasters = files.mapNotNull { (at, r, file) ->
                    val there = r.extent?.let { (w, s, e, n) -> moved(Crs.LONGITUDE_LATITUDE, plan.srs, edge(Box(w, s.coerceAtLeast(-85.0), e, n.coerceAtMost(85.0))))?.let(Shapes::box) } ?: leaf.sheet.ground
                    if (there.meets(leaf.sheet.ground)) SheetRaster(at, r, file, leaf, there) else null
                }
                if (fids.isEmpty() && rasters.isEmpty()) null else Page(leaf, fids, rasters)
            }
            sheeted = pages.any { it.rasters.isNotEmpty() }
            return pages
        }

        // Whether any of [fids] of [layer] may leave the team; those that may not count for nothing, not even that they are there.
        private suspend fun leaves(layer: String, fids: LongArray): Boolean {
            for (from in fids.indices step PIECE) {
                LongWork.check()
                val read = try { read(layer, fids.copyOfRange(from, minOf(from + PIECE, fids.size)), plan.srs) } catch (_: Unread) { return true }
                if (read == null || "stays" in read) withheld = true
                if ((read?.get("features") as? JsonArray).orEmpty().isNotEmpty()) return true
            }
            return false
        }

        private fun zoomOf(sheet: MapSheet): Double = plan.zoom ?: zoomFor(sheet.scale, moved(plan.srs, Crs.LONGITUDE_LATITUDE, listOf(sheet.centre))?.first()?.y ?: 0.0)

        // A point just off the sheet still shows a little.
        private fun around(sheet: MapSheet): Box = (sheet.scale / 100.0).let { near -> sheet.ground.let { Box(it.minX - near, it.minY - near, it.maxX + near, it.maxY + near) } }

        /** Draws a page on [paper] as often as it is asked to. */
        inner class Drawn(val page: Page, val at: Int, val of: Int) {
            private val sheet = page.leaf.sheet
            private val zoom = zoomOf(sheet)
            private val ground = around(sheet)
            private val printers = order.filter { it in page.fids }.associateWith { LayerPrinter(byName.getValue(it), zoom, ::rangeText, ::ruleWords) }

            // What is few enough is read once for the page; more, each time it is gone through.
            private val few = page.fids.values.sumOf { it.size } <= HELD
            private val held = HashMap<String, List<PrintFeature>>()

            private fun pieces(name: String): Sequence<PrintFeature> = page.fids.getValue(name).let { fids ->
                (fids.indices step PIECE).asSequence().flatMap { from ->
                    LongWork.check()
                    val read = if (name in without) null else try {
                        runBlocking { read(name, fids.copyOfRange(from, minOf(from + PIECE, fids.size)), plan.srs) }.also { if (it == null || "stays" in it) withheld = true }
                    } catch (_: Unread) {
                        without += name
                        null
                    }
                    (read?.let { printers.getValue(name).take(it, ground) }.orEmpty()).also { drawn += it.size }
                }
            }

            private fun features(name: String): Sequence<PrintFeature> = if (few) held.getOrPut(name) { pieces(name).toList() }.asSequence() else pieces(name)

            private val north: Double = moved(plan.srs, Crs.LONGITUDE_LATITUDE, listOf(sheet.centre))?.first()?.let { c ->
                moved(Crs.LONGITUDE_LATITUDE, plan.srs, listOf(c, Xy(c.x, c.y + 0.01)))?.let { (here, above) -> Math.toDegrees(atan2(above.x - here.x, above.y - here.y)) }
            } ?: 0.0

            private val called = listOfNotNull(title.ifEmpty { null }, page.leaf.name).joinToString(" · ").let { if (of > 1) text(R.string.print_sheet_of, it, at, of).trim() else it }

            fun on(paper: Paper) {
                val layers = printers.keys.toList()
                // The layers that have nothing here are not counted: a raster goes under those that lie over it.
                val under = page.rasters.groupBy { r -> order.take(r.at).count { it in page.fids } }.mapValues { (_, all) -> { p: Paper -> all.forEach { it.draw(p) } } }
                val legend = object : AbstractList<Pair<String, PrintLook>>() {
                    private val all by lazy { layers.reversed().flatMap { printers.getValue(it).legend() } }
                    override val size get() = all.size
                    override fun get(index: Int) = all[index]
                }
                val today = LocalDate.now().toString()
                val number = if (of > 1 && layout.number.isNotEmpty()) "${layout.number}-$at" else layout.number
                fun cell(what: Int, value: String, wide: Int = 1) = BlockCell(text(what), value, wide)
                val block = listOf(
                    cell(R.string.print_block_title, title.ifEmpty { page.leaf.name.orEmpty() }, 2), cell(R.string.print_block_crs, plan.srsName, 2),
                    cell(R.string.print_block_number, number), cell(R.string.pdf_scale, ratioText(sheet.scale)), cell(R.string.print_block_unit, layout.unit, 2),
                    cell(R.string.print_block_author, layout.author), cell(R.string.print_block_checker, layout.checker), cell(R.string.print_block_date, today, 2),
                )
                val words = PrintWords(called, if (layout.block) emptyList() else listOf(plan.srsName, today), legend, block) { n -> text(R.string.pdf_more, n) }
                val small = overview?.let { Locator(it.whole, it.lines, it.points, it.sheets, sheet.ground, layout.locator!!.right, layout.locator!!.low) }
                MapDrawing(paper, sheet, words, north, small).draw(layers.map { features(it) }, under, LongWork::check)
            }
        }

        fun pdf(pages: List<Page>, name: String, out: OutputStream) {
            val file = PdfFile(out, AndroidReportHands.glyphs(), name)
            pages.forEachIndexed { i, page ->
                said(i + 1, pages.size)
                val drawn = Drawn(page, i + 1, pages.size)
                file.page(page.leaf.sheet.width, page.leaf.sheet.height, drawn::on)
                page.rasters.forEach { it.forget() }
            }
            file.finish()
        }

        fun pictures(pages: List<Page>, out: OutputStream) {
            if (pages.size == 1) return picture(Drawn(pages[0], 1, 1), pages[0], out)
            val zip = ZipOutputStream(out)
            pages.forEachIndexed { i, page ->
                said(i + 1, pages.size)
                val name = page.leaf.name?.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_")?.take(60)?.let { "-$it" }.orEmpty()
                zip.putNextEntry(ZipEntry("${(i + 1).toString().padStart(pages.size.toString().length, '0')}$name.png"))
                picture(Drawn(page, i + 1, pages.size), page, zip)
                zip.closeEntry()
                page.rasters.forEach { it.forget() }
            }
            zip.finish()
        }

        // A strip of the sheet at a time, the whole sheet drawn over each: a sheet of A3 for print is more than a phone may have room for.
        private fun picture(drawn: Drawn, page: Page, out: OutputStream) {
            val unit = layout.dots / 25.4
            val (width, height) = ceil(page.leaf.sheet.width * unit).toInt() to ceil(page.leaf.sheet.height * unit).toInt()
            PngFile(out, width, height, Math.round(layout.dots / 0.0254).toInt()).use { png -> strips(drawn, png, width, height, unit) }
        }

        private fun strips(drawn: Drawn, png: PngFile, width: Int, height: Int, unit: Double) {
            val strip = Bitmap.createBitmap(width, STRIP, Bitmap.Config.ARGB_8888)
            try {
                val dots = IntArray(width * STRIP)
                for (top in 0 until height step STRIP) {
                    LongWork.check()
                    strip.eraseColor(MapDrawing.WHITE)
                    val canvas = Canvas(strip)
                    canvas.translate(0f, -top.toFloat())
                    drawn.on(CanvasFigurePaper(canvas, unit))
                    strip.getPixels(dots, 0, width, 0, 0, width, STRIP)
                    png.rows(dots, minOf(STRIP, height - top))
                }
            } finally {
                strip.recycle()
            }
            png.finish()
        }

        // All the sheets, and what the layers' shapes are like, thinned out: for the small map of where a sheet lies.
        private suspend fun overview(): Locator {
            val sheets = plan.leaves.map { it.sheet.ground }
            val lines = ArrayList<List<Xy>>()
            val points = ArrayList<Xy>()
            var room = OVERVIEW
            for (name in names) {
                LongWork.check()
                val fids = runCatching { fidsIn(name, WORLD) }.getOrNull() ?: continue
                if (fids.size > room) continue
                room -= fids.size
                for (from in fids.indices step PIECE) {
                    val read = runCatching { read(name, fids.copyOfRange(from, minOf(from + PIECE, fids.size)), plan.srs) }.getOrNull() ?: break
                    for (f in (read["features"] as? JsonArray).orEmpty()) {
                        val g = (f as? JsonObject)?.get("geometry") as? JsonObject ?: continue
                        Shapes.areas(g).mapTo(lines) { thin(it.first()) }
                        Shapes.lines(g).mapTo(lines, ::thin)
                        points += Shapes.points(g)
                    }
                }
            }
            val whole = checkNotNull(Shapes.box(sheets.flatMap(::ring) + lines.flatten() + points))
            return Locator(whole, lines, points, sheets, sheets.first())
        }

        private fun thin(line: List<Xy>): List<Xy> = if (line.size <= FINE) line else (line.indices step (line.size / FINE + 1)).map(line::get) + line.last()

        /** A raster as it lies on the sheet of [leaf], over [there] of its ground: made a square at a time by GDAL, as the phone's map shows it. */
        inner class SheetRaster(val at: Int, val raster: RasterInfo, val file: File, leaf: PrintLayout.Leaf, there: Box) {
            private val sheet = leaf.sheet
            private val g = sheet.ground
            private val dots = if (layout.picture) layout.dots else minOf(layout.dots, PDF_DOTS)
            private val metres = 25.4 / 1000 / dots * sheet.scale

            // Squares a dot over each other show no seam; seen through, the seam would be the darker for it.
            private val step = (if (raster.opacity >= 1f) SQUARE - 1 else SQUARE) * metres
            private val columns = floor((maxOf(there.minX, g.minX) - g.minX) / step).toInt()..floor((minOf(there.maxX, g.maxX) - g.minX) / step - 1e-9).toInt()
            private val rows = floor((g.maxY - minOf(there.maxY, g.maxY)) / step).toInt()..floor((g.maxY - maxOf(there.minY, g.minY)) / step - 1e-9).toInt()
            private val nothing = HashSet<File>()
            private val made = HashSet<File>()

            fun draw(paper: Paper) {
                for (r in rows) for (c in columns) {
                    LongWork.check()
                    val (west, north) = g.minX + c * step to g.maxY - r * step
                    val ground = Box(west, north - SQUARE * metres, west + SQUARE * metres, north)
                    val (a, b) = sheet.place(Xy(ground.minX, ground.maxY)) to sheet.place(Xy(ground.maxX, ground.minY))
                    val on = Box(a.x, a.y, b.x, b.y)
                    if (paper is CanvasPaper && !paper.shows(on)) continue
                    val square = square(r, c, ground) ?: continue
                    try {
                        when (paper) {
                            is PdfPaper -> paper.picture(pictureOf(square), on, raster.opacity.toDouble())
                            is CanvasPaper -> paper.picture(square, on, raster.opacity)
                        }
                    } finally {
                        square.recycle()
                    }
                }
            }

            private fun square(r: Int, c: Int, ground: Box): Bitmap? {
                val out = File(dir, "${raster.id}-$at-$r-$c.png")
                if (out in nothing) return null
                if (out !in made) {
                    out.delete()
                    runCatching {
                        GeoCrewNative.run(
                            arrayOf(
                                "raster", "reproject", "--output-crs", plan.srs, "--bbox", "${ground.minX},${ground.minY},${ground.maxX},${ground.maxY}",
                                "--size", "$SQUARE,$SQUARE", "-r", "bilinear", "--add-alpha", "--of", "PNG", file.path, out.path,
                            ),
                        )
                    }
                    made += out
                }
                val picture = BitmapFactory.decodeFile(out.path)
                if (picture == null) {
                    without += raster.name
                    nothing += out
                }
                return picture
            }

            fun forget() {
                made.forEach { it.delete() }
                made.clear()
            }
        }

        // As a PDF takes it: a JPEG, and how much of each dot is seen where it is not all of them.
        private fun pictureOf(square: Bitmap): Picture {
            val dots = IntArray(square.width * square.height)
            square.getPixels(dots, 0, square.width, 0, 0, square.width, square.height)
            val seen = ByteArray(dots.size) { (dots[it] ushr 24).toByte() }
            val all = seen.all { it == (-1).toByte() }
            val jpeg = ByteArrayOutputStream().also { square.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
            return Picture(square.width, square.height, alpha = if (all) null else ({ seen })) { jpeg }
        }
    }

    private fun rangeText(r: org.geocrew.core.style.StyleRange) = text(R.string.style_range, boundText(r.from), boundText(r.to))

    // As ruleText has it on the screen.
    private fun ruleWords(rule: StyleRule): String = rule.name ?: Filters.parse(rule.where)?.let { simple ->
        simple.conditions.joinToString(" ${text(if (simple.all) R.string.filter_and else R.string.filter_or)} ") { c -> listOfNotNull(c.field, OP_NAMES.toMap()[c.op]?.let(::text), c.value.takeIf { c.op != Filters.Op.EMPTY }).joinToString(" ") }
    } ?: rule.where

    private companion object {
        val WORLD = Box(-180.0, -90.0, 180.0, 90.0)
        const val MOST_DEGREES = 12.0
        const val EDGE = 8

        // How far a metre of the CRS may be off one of the ground.
        const val OFF = 0.02
        const val PIECE = 500
        const val HELD = 5_000
        const val STRIP = 512
        const val SQUARE = 1024
        const val PDF_DOTS = 200
        const val OVERVIEW = 3_000
        const val FINE = 100
    }
}
