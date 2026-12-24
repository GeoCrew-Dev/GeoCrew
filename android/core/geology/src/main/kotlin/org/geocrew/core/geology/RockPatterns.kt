package org.geocrew.core.geology

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import org.geocrew.core.project.Shapes.Xy

/** A piece of a pattern, in mm from its tile's upper left corner. */
sealed interface Stroke {
    /** A line through [points]. */
    class Line(val points: List<Xy>) : Stroke

    /** A dot, or a ring when it is not [full]. */
    class Dot(val at: Xy, val radius: Double, val full: Boolean = true) : Stroke

    /** A shape filled all through. */
    class Patch(val ring: List<Xy>) : Stroke
}

/**
 * A pattern an area is filled with to say what rock it is of: a tile
 * [width] by [height] mm that repeats both ways without a seam. What reaches
 * over an edge of the tile comes in again at the other side. [id] is what it
 * is kept as; [names] what it is of, in each language the app speaks. Drawn
 * by us after what geologists everywhere draw (bricks for limestone, dots for
 * sand), none copied from a standard's plates.
 */
class RockPattern(val id: String, private val names: Pair<String, String>, val width: Double, val height: Double, val strokes: List<Stroke>) {
    fun name(zh: Boolean): String = if (zh) names.first else names.second

    /** The tile's strokes with those that come in from its neighbours: all that shows within one tile. */
    val whole: List<Stroke> by lazy {
        strokes.flatMap { s ->
            val (x0, x1, y0, y1) = reach(s)
            buildList {
                for (i in -ceil(x1 / width).toInt()..ceil(-x0 / width).toInt() + 1) for (j in -ceil(y1 / height).toInt()..ceil(-y0 / height).toInt() + 1) {
                    val dx = i * width
                    val dy = j * height
                    if (x1 + dx > -LINE && x0 + dx < width + LINE && y1 + dy > -LINE && y0 + dy < height + LINE) add(moved(s, dx, dy))
                }
            }
        }
    }

    private fun reach(s: Stroke): List<Double> = when (s) {
        is Stroke.Line -> listOf(s.points.minOf { it.x }, s.points.maxOf { it.x }, s.points.minOf { it.y }, s.points.maxOf { it.y })
        is Stroke.Dot -> listOf(s.at.x - s.radius, s.at.x + s.radius, s.at.y - s.radius, s.at.y + s.radius)
        is Stroke.Patch -> listOf(s.ring.minOf { it.x }, s.ring.maxOf { it.x }, s.ring.minOf { it.y }, s.ring.maxOf { it.y })
    }

    companion object {
        /** How wide the lines are, in mm. */
        const val LINE = 0.16

        internal fun moved(s: Stroke, dx: Double, dy: Double, size: Double = 1.0): Stroke {
            fun at(p: Xy) = Xy(p.x * size + dx, p.y * size + dy)
            return when (s) {
                is Stroke.Line -> Stroke.Line(s.points.map(::at))
                is Stroke.Dot -> Stroke.Dot(at(s.at), s.radius * size, s.full)
                is Stroke.Patch -> Stroke.Patch(s.ring.map(::at))
            }
        }
    }
}

/** Fills [rings], an outline and its holes, with [pattern] in [color], its tiles laid from [from] and [size] times as large. */
fun FigurePaper.fill(rings: List<List<Xy>>, pattern: RockPattern, color: Int, from: Xy = Xy(0.0, 0.0), size: Double = 1.0) {
    val outline = rings.firstOrNull()?.takeIf { it.size > 2 } ?: return
    val wide = pattern.width * size
    val high = pattern.height * size
    val columns = floor((outline.minOf { it.x } - from.x) / wide).toInt()..floor((outline.maxOf { it.x } - from.x) / wide).toInt()
    val rows = floor((outline.minOf { it.y } - from.y) / high).toInt()..floor((outline.maxOf { it.y } - from.y) / high).toInt()
    inside(rings) {
        for (i in columns) for (j in rows) for (s in pattern.strokes) stroke(RockPattern.moved(s, from.x + i * wide, from.y + j * high, size), color, RockPattern.LINE * size)
        // What the tiles just outside reach in with.
        for (i in listOf(columns.first - 1, columns.last + 1)) for (j in rows.first - 1..rows.last + 1) for (s in pattern.strokes) stroke(RockPattern.moved(s, from.x + i * wide, from.y + j * high, size), color, RockPattern.LINE * size)
        for (j in listOf(rows.first - 1, rows.last + 1)) for (i in columns) for (s in pattern.strokes) stroke(RockPattern.moved(s, from.x + i * wide, from.y + j * high, size), color, RockPattern.LINE * size)
    }
}

private fun FigurePaper.stroke(s: Stroke, color: Int, width: Double) = when (s) {
    is Stroke.Line -> line(s.points, width, color)
    is Stroke.Dot -> if (s.full) circle(s.at, s.radius, color) else circle(s.at, s.radius, null, color, width)
    is Stroke.Patch -> area(listOf(s.ring), color)
}

/** The rocks and soils that have a pattern, and which of them a rock written in words is ([of]). */
object RockPatterns {
    private fun l(vararg xy: Double) = Stroke.Line(xy.toList().chunked(2).map { (x, y) -> Xy(x, y) })
    private fun dot(x: Double, y: Double, r: Double = 0.17) = Stroke.Dot(Xy(x, y), r)
    private fun ring(x: Double, y: Double, r: Double) = Stroke.Dot(Xy(x, y), r, full = false)
    private fun oval(x: Double, y: Double, a: Double, b: Double) = Stroke.Line((0..12).map { k -> (k * PI / 6).let { Xy(x + a * cos(it), y + b * sin(it)) } })
    private fun wave(y: Double, wide: Double, high: Double) = Stroke.Line((0..12).map { k -> Xy(wide * k / 12, y + high * sin(k * PI / 6)) })
    private fun plus(x: Double, y: Double, r: Double = 0.6) = listOf(l(x - r, y, x + r, y), l(x, y - r, x, y + r))
    private fun vee(x: Double, y: Double, r: Double = 0.55) = l(x - r, y - r, x, y + r, x + r, y - r)

    // Bricks [wide] by [high], the upright joints leaning by [lean].
    private fun bricks(wide: Double, high: Double, lean: Double = 0.0) = listOf(
        l(0.0, 0.0, wide, 0.0), l(0.0, high, wide, high), l(wide * 0.25 + lean, 0.0, wide * 0.25 - lean, high), l(wide * 0.75 + lean, high, wide * 0.75 - lean, 2 * high),
    )

    private fun p(id: String, zh: String, en: String, width: Double, height: Double, vararg strokes: Any): RockPattern =
        RockPattern(id, zh to en, width, height, strokes.flatMap { s -> if (s is List<*>) s.filterIsInstance<Stroke>() else listOf(s as Stroke) })

    /** All of them, sediments first, then what came out of the melt, then what was changed, then loose ground. */
    val ALL: List<RockPattern> = listOf(
        p("conglomerate", "砾岩", "Conglomerate", 6.0, 4.4, oval(1.5, 1.1, 1.0, 0.62), oval(4.4, 0.9, 0.7, 0.5), oval(3.0, 3.2, 0.95, 0.6), oval(5.8, 3.1, 0.75, 0.55), dot(3.05, 1.6), dot(0.6, 2.4), dot(4.5, 2.3), dot(1.4, 3.9)),
        p("breccia", "角砾岩", "Breccia", 6.0, 4.4, l(0.6, 1.7, 1.5, 0.3, 2.4, 1.6, 0.6, 1.7), l(3.7, 0.4, 5.1, 0.6, 4.5, 1.8, 3.7, 0.4), l(2.2, 3.9, 2.9, 2.5, 3.9, 3.6, 2.2, 3.9), l(5.2, 2.6, 6.4, 3.0, 5.6, 4.1, 5.2, 2.6), dot(3.0, 1.9), dot(0.7, 2.9), dot(4.6, 2.6)),
        p("coarse-sandstone", "粗砂岩", "Coarse sandstone", 2.4, 2.4, dot(0.6, 0.6, 0.3), dot(1.8, 1.8, 0.3)),
        p("sandstone", "砂岩", "Sandstone", 1.8, 1.8, dot(0.45, 0.45, 0.19), dot(1.35, 1.35, 0.19)),
        p("fine-sandstone", "细砂岩", "Fine sandstone", 1.2, 1.2, dot(0.3, 0.3, 0.12), dot(0.9, 0.9, 0.12)),
        p("siltstone", "粉砂岩", "Siltstone", 4.0, 2.4, dot(0.4, 0.6, 0.13), dot(1.0, 0.6, 0.13), l(1.7, 0.6, 3.4, 0.6), dot(2.4, 1.8, 0.13), dot(3.0, 1.8, 0.13), l(3.7, 1.8, 5.4, 1.8)),
        p("mudstone", "泥岩", "Mudstone", 4.0, 2.0, l(0.4, 0.5, 2.4, 0.5), l(2.4, 1.5, 4.4, 1.5)),
        p("shale", "页岩", "Shale", 4.0, 0.9, l(0.0, 0.45, 4.0, 0.45)),
        p("limestone", "灰岩", "Limestone", 5.0, 3.0, bricks(5.0, 1.5)),
        p("dolomite", "白云岩", "Dolomite", 5.0, 3.0, bricks(5.0, 1.5, 0.35)),
        p("marl", "泥灰岩", "Marl", 6.0, 3.6, bricks(6.0, 1.8), l(2.6, 0.9, 3.8, 0.9), l(-0.4, 2.7, 0.8, 2.7)),
        p("chert", "硅质岩", "Chert", 4.0, 2.4, l(0.0, 0.0, 4.0, 0.0), l(0.0, 1.2, 4.0, 1.2), Stroke.Patch(listOf(Xy(0.8, 0.35), Xy(1.9, 0.35), Xy(1.9, 0.85), Xy(0.8, 0.85))), Stroke.Patch(listOf(Xy(2.8, 1.55), Xy(3.9, 1.55), Xy(3.9, 2.05), Xy(2.8, 2.05)))),
        p("coal", "煤", "Coal", 2.0, 1.0, Stroke.Patch(listOf(Xy(0.0, 0.0), Xy(2.0, 0.0), Xy(2.0, 0.72), Xy(0.0, 0.72)))),
        p("evaporite", "石膏和盐岩", "Gypsum and salt", 3.6, 3.6, l(0.0, 0.0, 3.6, 3.6), l(0.0, 3.6, 3.6, 0.0), l(1.8, 0.0, 1.8, 3.6)),
        p("granite", "花岗岩", "Granite", 4.4, 4.4, plus(1.1, 1.1), plus(3.3, 3.3)),
        p("diorite", "闪长岩", "Diorite", 4.4, 4.4, l(0.5, 0.8, 1.7, 0.8), l(1.1, 0.8, 1.1, 1.8), l(2.7, 3.0, 3.9, 3.0), l(3.3, 3.0, 3.3, 4.0)),
        p("gabbro", "辉长岩", "Gabbro", 4.4, 4.4, l(0.5, 0.6, 1.7, 0.6, 1.7, 1.6), l(2.7, 2.8, 3.9, 2.8, 3.9, 3.8), dot(1.0, 1.4), dot(3.2, 3.6)),
        p("ultramafic", "超基性岩", "Ultramafic rock", 4.4, 4.4, l(0.5, 0.5, 1.7, 1.7), l(1.7, 0.5, 0.5, 1.7), l(2.7, 2.7, 3.9, 3.9), l(3.9, 2.7, 2.7, 3.9)),
        p("basalt", "玄武岩", "Basalt", 4.4, 3.6, l(0.5, 1.5, 0.5, 0.4, 1.8, 0.4), l(2.7, 3.3, 2.7, 2.2, 4.0, 2.2)),
        p("andesite", "安山岩", "Andesite", 4.0, 3.6, vee(1.0, 0.9), vee(3.0, 2.7)),
        p("rhyolite", "流纹岩", "Rhyolite", 5.0, 3.6, l(0.4, 1.1, 0.9, 0.6, 1.5, 1.1, 2.1, 0.6, 2.6, 1.1), l(2.9, 2.9, 3.4, 2.4, 4.0, 2.9, 4.6, 2.4, 5.1, 2.9), dot(3.8, 0.9), dot(1.2, 2.7)),
        p("tuff", "凝灰岩", "Tuff", 4.0, 3.6, vee(1.0, 0.9, 0.42), vee(3.0, 2.7, 0.42), dot(2.6, 0.6), dot(3.4, 1.2), dot(0.6, 2.4), dot(1.4, 3.0)),
        p("slate", "板岩", "Slate", 2.0, 2.0, l(0.0, 2.0, 2.0, 0.0), l(0.0, 1.0, 1.0, 0.0), l(1.0, 2.0, 2.0, 1.0)),
        p("phyllite", "千枚岩", "Phyllite", 4.0, 1.5, wave(0.75, 4.0, 0.25)),
        p("schist", "片岩", "Schist", 4.8, 2.6, l(0.3, 0.8, 0.9, 0.4, 1.5, 0.9, 2.1, 0.5), l(2.7, 2.1, 3.3, 1.7, 3.9, 2.2, 4.5, 1.8)),
        p("gneiss", "片麻岩", "Gneiss", 4.8, 3.0, wave(0.75, 4.8, 0.45), l(0.5, 2.1, 1.7, 2.1), l(2.9, 2.4, 4.1, 2.4), dot(2.3, 2.2)),
        p("marble", "大理岩", "Marble", 5.0, 4.0, l(0.0, 0.0, 5.0, 0.0), l(0.0, 0.35, 5.0, 0.35), l(0.0, 2.0, 5.0, 2.0), l(0.0, 2.35, 5.0, 2.35), l(1.25, 0.35, 1.25, 2.0), l(3.75, 2.35, 3.75, 4.0)),
        p("quartzite", "石英岩", "Quartzite", 3.6, 2.4, l(0.0, 0.0, 3.6, 0.0), dot(0.6, 0.8), dot(1.8, 1.6), dot(3.0, 0.8)),
        p("gravel", "砾石土", "Gravel", 4.4, 3.6, ring(1.0, 0.9, 0.55), ring(3.2, 2.7, 0.55), ring(2.8, 0.7, 0.32), ring(0.9, 2.7, 0.32)),
        p("sand", "砂土", "Sand", 2.6, 2.6, dot(0.65, 0.65), dot(1.95, 1.95), dot(1.95, 0.4, 0.1), dot(0.65, 1.7, 0.1)),
        p("silt", "粉土", "Silt", 3.0, 2.4, l(0.75, 0.2, 0.75, 1.0), dot(2.25, 0.6, 0.13), l(2.25, 1.4, 2.25, 2.2), dot(0.75, 1.8, 0.13)),
        p("clay", "黏土", "Clay", 2.4, 2.0, l(0.0, 2.0, 1.2, 0.0), l(1.2, 2.0, 2.4, 0.0)),
        p("loess", "黄土", "Loess", 2.4, 3.2, l(0.6, 0.3, 0.6, 1.5), l(1.8, 1.9, 1.8, 3.1)),
        p("peat", "泥炭和淤泥", "Peat and mud", 4.0, 2.4, l(0.4, 0.8, 2.0, 0.8), l(0.8, 0.8, 0.6, 0.2), l(1.6, 0.8, 1.8, 0.2), l(2.4, 2.0, 4.0, 2.0), l(2.8, 2.0, 2.6, 1.4), l(3.6, 2.0, 3.8, 1.4)),
        p("fill", "填土", "Made ground", 4.0, 4.0, l(0.4, 0.4, 1.6, 1.6), l(1.6, 0.4, 0.4, 1.6), l(2.6, 2.6, 3.4, 2.6, 3.4, 3.4, 2.6, 3.4, 2.6, 2.6)),
        p("covered", "覆盖", "Covered", 6.0, 6.0, l(0.0, 6.0, 6.0, 0.0)),
    )

    private val BY_ID = ALL.associateBy { it.id }

    fun byId(id: String?): RockPattern? = BY_ID[id]

    // The words a rock is known by, Chinese and English; of those in a name the one that ends last says what it is: 泥质灰岩 is limestone.
    private val WORDS: List<Pair<String, String>> = listOf(
        "conglomerate" to "砾岩 底砾岩 conglomerate puddingstone", "breccia" to "角砾岩 构造角砾岩 断层角砾岩 碎裂岩 breccia cataclasite",
        "coarse-sandstone" to "粗砂岩 粗粒砂岩 粗粒石英砂岩 粗粒长石砂岩 含砾砂岩 砂砾岩 coarse_sandstone coarse-grained_sandstone pebbly_sandstone gritstone", "sandstone" to "砂岩 sandstone arkose greywacke graywacke 杂砂岩",
        "fine-sandstone" to "细砂岩 细粒砂岩 细粒石英砂岩 细粒长石砂岩 fine_sandstone fine-grained_sandstone", "siltstone" to "粉砂岩 siltstone",
        "mudstone" to "泥岩 黏土岩 粘土岩 mudstone claystone", "shale" to "页岩 油页岩 shale", "limestone" to "灰岩 石灰岩 生物碎屑灰岩 limestone chalk 白垩",
        "dolomite" to "白云岩 dolomite dolostone", "marl" to "泥灰岩 marl marlstone", "chert" to "硅质岩 燧石 燧石层 硅质页岩 chert", "coal" to "煤 煤层 煤线 coal lignite 褐煤",
        "evaporite" to "石膏 膏岩 盐岩 石盐 硬石膏 gypsum anhydrite halite salt evaporite",
        "granite" to "花岗岩 花岗斑岩 二长花岗岩 花岗闪长岩 granite granodiorite 伟晶岩 pegmatite", "diorite" to "闪长岩 闪长玢岩 正长岩 二长岩 diorite syenite monzonite",
        "gabbro" to "辉长岩 辉绿岩 gabbro diabase dolerite", "ultramafic" to "橄榄岩 蛇纹岩 辉石岩 超基性岩 金伯利岩 peridotite ultramafic_rock serpentinite pyroxenite dunite kimberlite",
        "basalt" to "玄武岩 basalt", "andesite" to "安山岩 英安岩 粗面岩 andesite dacite trachyte", "rhyolite" to "流纹岩 rhyolite", "tuff" to "凝灰岩 火山碎屑岩 熔结凝灰岩 tuff ignimbrite",
        "slate" to "板岩 slate", "phyllite" to "千枚岩 phyllite", "schist" to "片岩 糜棱岩 schist mylonite", "gneiss" to "片麻岩 混合岩 变粒岩 麻粒岩 斜长角闪岩 gneiss migmatite granulite amphibolite",
        "marble" to "大理岩 marble", "quartzite" to "石英岩 角岩 变质砂岩 quartzite hornfels",
        "gravel" to "砾石 卵石 碎石 砾石层 砾石土 碎石土 卵石土 圆砾 角砾 gravel cobbles pebbles boulders", "sand" to "砂土 粗砂 中砂 细砂 粉砂 砾砂 砂层 砂 sand",
        "silt" to "粉土 亚砂土 silt", "clay" to "黏土 粘土 粉质黏土 粉质粘土 亚黏土 亚粘土 红黏土 红粘土 clay", "loess" to "黄土 loess",
        "peat" to "泥炭 淤泥 淤泥质土 腐殖土 耕植土 表土 peat mud topsoil", "fill" to "填土 粉煤灰 煤矸石 矿渣 砂浆 混凝土 素填土 杂填土 人工填土 fill made_ground", "covered" to "覆盖 残积土 坡积土 风化土 残积层 坡积层 residual_soil 掩盖 浮土 残坡积 第四系覆盖 未出露 covered cover",
    ).flatMap { (id, words) -> words.split(' ').map { it.replace('_', ' ') to id } }

    // What comes after these is in the bed too, but is not what it is of: 砂岩夹泥岩; sandstone with shale.
    private val ASIDE = Regex("夹|、|/|＋|\\+|&|含[^砾]*薄层|互层|及|与|和|，|,|；|;|。|\\bwith\\b|\\band\\b|\\binterbedded\\b|\\(|（")

    /**
     * The pattern of the rock [text] says ("灰色中层状泥质灰岩夹页岩": limestone);
     * null when it says none known here, and nothing is guessed.
     */
    fun of(text: String?): RockPattern? {
        val said = text?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        val parts = ASIDE.split(said).filter { it.isNotBlank() }
        for (part in parts.ifEmpty { listOf(said) }) {
            var best: Triple<Int, Int, String>? = null
            for ((word, id) in WORDS) {
                val at = lastOf(part, word) ?: continue
                val end = at + word.length
                if (best == null || end > best.first || (end == best.first && word.length > best.second)) best = Triple(end, word.length, id)
            }
            best?.let { return BY_ID.getValue(it.third) }
        }
        return null
    }

    // Where [word] stands last in [text]: an English one as a word of its own, or with an s.
    private fun lastOf(text: String, word: String): Int? {
        if (word[0].code > 0x7f) return text.lastIndexOf(word).takeIf { it >= 0 }
        return Regex("(?<![a-z])${Regex.escape(word)}s?(?![a-z])").findAll(text).lastOrNull()?.range?.first
    }
}
