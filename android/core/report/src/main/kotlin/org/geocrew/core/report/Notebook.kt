package org.geocrew.core.report

import java.time.LocalDate
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale
import org.geocrew.core.geology.Figure
import org.geocrew.core.project.Shapes.Xy

/** A photo of a record: how it is read ([picture]; null for one the phone has not got or cannot read), when it was taken and where the camera looked, from true north or, with [magnetic], from magnetic. */
class NotebookPhoto(val picture: Picture?, val time: LocalTime?, val azimuth: Double?, val magnetic: Boolean = false)

/**
 * One feature as a page of a notebook: what it is called, the [day] and
 * [time] it is of (null when nothing says), its [route], where it is, as a
 * place in degrees ([at]) and in words ([where]), its [lines] for the map,
 * its [values] as they are to be written, by name, and how many photos it
 * has ([photoCount]); [others] is how many recordings and other files besides.
 */
class NotebookRecord(
    val name: String, val day: LocalDate?, val time: LocalTime? = null, val route: String? = null, val at: Xy? = null, val where: String = "",
    val lines: List<List<Xy>> = emptyList(), val values: List<Pair<String, String>> = emptyList(), val others: Int = 0, val photoCount: Int = 0, private val read: () -> List<NotebookPhoto> = { emptyList() },
) {
    /** Its photos, looked at anew each time they are asked for: only when it is written down, so that not all are held at once. */
    fun photos(): List<NotebookPhoto> = read()
}

/** How a notebook is made: photos [across] to a row (0 leaves them out), and a small map for each day. */
class NotebookOptions(val across: Int = 2, val maps: Boolean = true)

/** A field notebook out of the records of a project: a part for each day, in it each route, in it the records in the order of their times. */
class Notebook(private val records: List<NotebookRecord>, private val options: NotebookOptions, private val zh: Boolean, private val draw: (Figure) -> Picture) {
    private fun say(chinese: String, english: String) = if (zh) chinese else english

    private fun dayName(d: LocalDate): String = "$d " + d.dayOfWeek.getDisplayName(TextStyle.FULL, if (zh) Locale.SIMPLIFIED_CHINESE else Locale.ENGLISH)

    /** The days there are records of, first to last, then null for those of no day. */
    val days: List<LocalDate?> = records.map { it.day }.distinct().sortedWith(nullsLast(naturalOrder()))

    /** The notebook called [title], of project [project]: worked out as it is written, a record at a time. */
    fun blocks(title: String, project: String): Sequence<Block> = sequence {
        yield(Block.Heading(1, title))
        val dated = days.filterNotNull()
        val span = when {
            dated.isEmpty() -> null
            dated.size == 1 -> "${dated[0]}"
            else -> say("${dated.first()} 到 ${dated.last()}", "${dated.first()} to ${dated.last()}")
        }
        val photos = if (options.across > 0) records.sumOf { it.photoCount } else 0
        yield(Block.Paragraph(listOfNotNull(project, span, say("${records.size} 条记录", "records: ${records.size}"), say("$photos 张照片", "photos: $photos").takeIf { photos > 0 }).joinToString(" · "), small = true))
        for (day in days) day(day, records.filter { it.day == day })
    }

    private suspend fun SequenceScope<Block>.day(day: LocalDate?, all: List<NotebookRecord>) {
        yield(Block.Heading(2, if (day != null) dayName(day) else say("没有日期的", "Without a date")))
        if (options.maps) {
            val places = all.map { DayMap.Place(it.name, it.at, it.lines) }
            val far = DayMap.far(places)
            DayMap.of(places - far.toSet(), say("北", "N"))?.let { yield(Block.Drawing(it, draw(it))) }
            if (far.isNotEmpty()) {
                val names = far.take(10).joinToString(say("、", ", ")) { it.name } + if (far.size > 10) " …" else ""
                yield(Block.Paragraph(say("离别的点太远，没画在小地图上，看看坐标有没有写错：$names", "Too far from the others to be on the map; see whether their coordinates are right: $names"), small = true))
            }
        }
        // Routes by when they were begun; what is of none comes last.
        val order = compareBy<NotebookRecord, LocalTime?>(nullsLast(naturalOrder())) { it.time }
        val routes = all.groupBy { it.route }.entries.sortedWith(compareBy<Map.Entry<String?, List<NotebookRecord>>> { it.key == null }.thenBy(nullsLast(naturalOrder<LocalTime>())) { it.value.mapNotNull(NotebookRecord::time).minOrNull() }.thenBy { it.key })
        for ((route, those) in routes) {
            if (route != null) yield(Block.Heading(3, say("路线 $route", "Route $route"))) else if (routes.size > 1) yield(Block.Heading(3, say("不在路线上的", "On no route")))
            for (r in those.sortedWith(order)) record(r)
        }
    }

    private suspend fun SequenceScope<Block>.record(r: NotebookRecord) {
        yield(Block.Heading(4, r.name))
        val where = listOfNotNull(r.time?.let { "%02d:%02d".format(Locale.ROOT, it.hour, it.minute) }, r.where.takeIf { it.isNotEmpty() })
        if (where.isNotEmpty()) yield(Block.Paragraph(where.joinToString("  "), small = true))
        for ((name, value) in r.values) if (value.isNotBlank()) yield(Block.Paragraph(value.trim(), name = name + say("：", ":")))
        if (options.across > 0) {
            val photos = r.photos()
            val there = photos.withIndex().mapNotNull { (i, p) -> p.picture?.let { it to photo(i + 1, p) } }
            if (there.isNotEmpty()) yield(Block.Pictures(options.across, there))
            val missing = photos.size - there.size
            if (missing > 0) yield(Block.Paragraph(say("还有 $missing 张照片不在这台手机上，或者打不开", "$missing more photos are not on this phone or cannot be opened"), small = true))
        }
        if (r.others > 0) yield(Block.Paragraph(say("另有录音、录像或文件 ${r.others} 个", "Recordings and other files: ${r.others}"), small = true))
    }

    private fun photo(n: Int, p: NotebookPhoto): String {
        val way = p.azimuth?.let { a ->
            val degrees = Math.round(a).toInt() % 360
            if (p.magnetic) say("朝向 $degrees°（磁北）", "facing $degrees° (magnetic)") else say("朝向 $degrees°", "facing $degrees°")
        }
        return listOfNotNull(say("照片 $n", "Photo $n"), way, p.time?.let { "%02d:%02d".format(Locale.ROOT, it.hour, it.minute) }).joinToString(say("，", ", "))
    }
}
