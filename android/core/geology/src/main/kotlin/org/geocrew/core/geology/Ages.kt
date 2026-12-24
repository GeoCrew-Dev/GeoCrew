package org.geocrew.core.geology

/**
 * A stretch of geological time: its [code] as maps write it (J), its names in Chinese and English, and the [color] units of it are
 * painted in unless the user has another (0xAARRGGBB). [begins] says how old it is at its beginning, in millions of years.
 */
class Age(val code: String, val zh: String, val en: String, val color: Int, val begins: Double, internal val words: List<String>)

/** An [age] as a value says it, with the [part] of it: 1 for the lower, up to 4; null when it says none. */
data class AgeSaid(val age: Age, val part: Int?)

/**
 * Geological ages, for picking them, putting them in order and painting
 * units by them. The colours follow the custom of geological maps (yellow for
 * the Quaternary, green for the Cretaceous, blue for the Jurassic) and are
 * chosen here, copied from no standard or chart.
 */
object Ages {
    private fun a(code: String, zh: String, en: String, color: Long, begins: Double, vararg words: String) = Age(code, zh, en, (0xff000000 or color).toInt(), begins, listOf(zh, en.lowercase()) + words)

    /** All of them, the youngest first. */
    val ALL: List<Age> = listOf(
        a("Q", "第四系", "Quaternary", 0xF8F1A8, 2.58, "第四纪"),
        a("N", "新近系", "Neogene", 0xFBDD55, 23.0, "新近纪", "上第三系", "晚第三纪", "新第三系", "新第三纪"),
        a("E", "古近系", "Paleogene", 0xF3AE58, 66.0, "古近纪", "下第三系", "早第三纪", "老第三系", "老第三纪", "palaeogene"),
        a("R", "第三系", "Tertiary", 0xF7C65A, 66.0, "第三纪"),
        a("K", "白垩系", "Cretaceous", 0x9CCB5E, 145.0, "白垩纪"),
        a("J", "侏罗系", "Jurassic", 0x5DAFD6, 201.0, "侏罗纪"),
        a("T", "三叠系", "Triassic", 0xB07CC0, 252.0, "三叠纪"),
        a("P", "二叠系", "Permian", 0xDF7650, 299.0, "二叠纪"),
        a("C", "石炭系", "Carboniferous", 0x9BA7AE, 359.0, "石炭纪"),
        a("D", "泥盆系", "Devonian", 0xC0894C, 419.0, "泥盆纪"),
        a("S", "志留系", "Silurian", 0xA7DCBB, 443.0, "志留纪"),
        a("O", "奥陶系", "Ordovician", 0x37A08B, 485.0, "奥陶纪"),
        a("∈", "寒武系", "Cambrian", 0x7D9B4E, 539.0, "寒武纪"),
        a("Z", "震旦系", "Ediacaran", 0xF0B7A6, 635.0, "震旦纪", "sinian", "埃迪卡拉系", "埃迪卡拉纪"),
        a("Nh", "南华系", "Cryogenian", 0xE79C8B, 780.0, "南华纪", "成冰系", "成冰纪"),
        a("Qb", "青白口系", "Qingbaikou", 0xDC8580, 1000.0, "青白口纪"),
        a("Jx", "蓟县系", "Jixian", 0xCB7078, 1600.0, "蓟县纪"),
        a("Ch", "长城系", "Changcheng", 0xB85F70, 1800.0, "长城纪"),
        a("Pt", "元古宇", "Proterozoic", 0xD77C8C, 2500.0, "元古宙", "元古界", "元古代"),
        a("Ar", "太古宇", "Archean", 0xC9547E, 4000.0, "太古宙", "太古界", "太古代", "archaean"),
        a("An∈", "前寒武系", "Precambrian", 0xC58CA0, 4600.0, "前寒武纪", "前寒武"),
        a("Cz", "新生界", "Cenozoic", 0xF5EB80, 66.0, "新生代", "cainozoic"),
        a("Mz", "中生界", "Mesozoic", 0x74C4B4, 252.0, "中生代"),
        a("Pz", "古生界", "Paleozoic", 0xA9BC86, 539.0, "古生代", "palaeozoic"),
    )
    private val BY_CODE = ALL.associateBy { it.code }

    /** Those people pick from: the systems, without what only holds several of them together or is called otherwise now. */
    val PICKED: List<Age> = ALL.filter { it.code !in setOf("R", "An∈", "Cz", "Mz", "Pz") }

    // Epochs with names of their own, and which part of which age they are.
    private val EPOCHS: List<Triple<String, String, Int>> = listOf(
        Triple("更新", "Q", 1), Triple("pleistocene", "Q", 1), Triple("全新", "Q", 4), Triple("holocene", "Q", 4), Triple("中新", "N", 1), Triple("miocene", "N", 1), Triple("上新", "N", 2), Triple("pliocene", "N", 2),
        Triple("古新", "E", 1), Triple("paleocene", "E", 1), Triple("palaeocene", "E", 1), Triple("始新", "E", 2), Triple("eocene", "E", 2), Triple("渐新", "E", 3), Triple("oligocene", "E", 3),
    )

    // A code at the start of a value: J2s, K₁, Qhal, Pt2-3. Alone or before a figure, so that Topsoil is not of the Trias.
    private val CODE = Regex("""^(An[∈Є€]|Cz|Mz|Pz|Pt|Ar|Nh|Qb|Jx|Ch|Qp|Qh|[QNEKRJTPCDSOZ∈Є€])(?:([1-4])(?![0-9]).*|(?:al|pl|dl|el|col|eol|gl|fgl|lgl|lac|m|ml|fl|h)?(?:[+\-/].*)?)$""")

    private const val SUBSCRIPTS = "₀₁₂₃₄₅₆₇₈₉"
    private const val SUPERSCRIPTS = "⁰¹²³⁴⁵⁶⁷⁸⁹"

    /**
     * The age [text] says, by its code or its name: J₂s, "中侏罗统", "Upper Permian". Null when it says none known here: a
     * formation's name alone, or a granite's γ; nothing is guessed.
     */
    fun of(text: String?): AgeSaid? {
        val said = text?.trim()?.map { c -> SUBSCRIPTS.indexOf(c).takeIf { it >= 0 }?.digitToChar() ?: SUPERSCRIPTS.indexOf(c).takeIf { it >= 0 }?.digitToChar() ?: c }?.joinToString("")?.takeIf { it.isNotEmpty() } ?: return null
        CODE.find(said)?.let { m ->
            val part = m.groupValues[2].toIntOrNull()
            return when (val code = m.groupValues[1]) {
                "Qp" -> AgeSaid(BY_CODE.getValue("Q"), part ?: 1)
                "Qh" -> AgeSaid(BY_CODE.getValue("Q"), 4)
                "An∈", "AnЄ", "An€" -> AgeSaid(BY_CODE.getValue("An∈"), null)
                "Є", "€" -> AgeSaid(BY_CODE.getValue("∈"), part)
                else -> AgeSaid(BY_CODE.getValue(code), part)
            }
        }
        val low = said.lowercase()
        // The first named is what a unit is: 侏罗系-白垩系 is painted as the Jurassic; of names that begin together the longest: 前寒武, not 寒武.
        val named = ALL.flatMap { age -> age.words.mapNotNull { w -> at(low, w)?.let { Triple(it, w.length, age) } } }
            .minWithOrNull(compareBy({ it.first }, { -it.second }))
        // 晚侏罗世 names the epoch, not the period.
        val stem = named ?: ALL.mapNotNull { age -> age.zh.takeIf { it.length > 2 }?.dropLast(1)?.let { w -> at(low, w)?.let { Triple(it, w.length, age) } } }.minWithOrNull(compareBy({ it.first }, { -it.second }))
        val epoch = EPOCHS.mapNotNull { (w, code, part) -> at(low, w)?.let { Triple(it, AgeSaid(BY_CODE.getValue(code), part), w) } }.minByOrNull { it.first }
        // The Pleistocene has parts of its own: 上更新统 is Qp3. An epoch after its own period, 第四系全新统, says more than that does.
        if (epoch != null && (stem == null || epoch.first <= stem.first || epoch.second.age == stem.third)) return epoch.second.let { e -> if (epoch.third in listOf("更新", "pleistocene")) e.copy(part = partBefore(low.substring(0, epoch.first), "", 3) ?: 1) else e }
        if (stem == null) return null
        return AgeSaid(stem.third, partBefore(low.substring(0, stem.first), low.substring(stem.first + stem.second), if (stem.third.code in TWO_PARTS) 2 else 3))
    }

    private fun at(text: String, word: String): Int? =
        if (word[0].code > 0x7f) text.indexOf(word).takeIf { it >= 0 } else Regex("(?<![a-z])${Regex.escape(word)}(?![a-z])").find(text)?.range?.first

    // Those of two parts, whose upper is the second: 上白垩统 is K2.
    private val TWO_PARTS = setOf("K", "N", "C")

    private fun partBefore(before: String, after: String, upper: Int): Int? {
        val b = before.trim()
        return when {
            b.endsWith("下") || b.endsWith("早") || b.endsWith("lower") || b.endsWith("early") || after.startsWith("下统") -> 1
            b.endsWith("中") || b.endsWith("middle") || b.endsWith("mid") || after.startsWith("中统") -> 2
            b.endsWith("上") || b.endsWith("晚") || b.endsWith("upper") || b.endsWith("late") || after.startsWith("上统") -> upper
            else -> null
        }
    }

    /**
     * What a unit of the age [text] says is painted in, null when it says none: the age's colour, [changed] by its code where the
     * user has another, a little darker for its lower part and lighter for its upper, so that J1, J2 and J3 can be told apart.
     */
    fun colorOf(text: String?, changed: Map<String, Int> = emptyMap()): Int? {
        val (age, part) = of(text) ?: return null
        val c = changed[age.code] ?: age.color
        val t = when (part) { 1 -> -0.18; 3 -> 0.28; 4 -> 0.45; else -> 0.0 }
        fun mixed(shift: Int): Int = (c shr shift and 0xff).let { v -> Math.round(if (t < 0) v * (1 + t) else v + (255 - v) * t).toInt() }
        return (0xff shl 24) or (mixed(16) shl 16) or (mixed(8) shl 8) or mixed(0)
    }

    /** Orders values by the ages they say, the youngest first and its upper parts before its lower; what says none comes last, as it stood. */
    val YOUNGEST_FIRST: Comparator<String> = compareBy({ of(it)?.age?.begins ?: Double.MAX_VALUE }, { of(it)?.let { s -> ALL.indexOf(s.age) } ?: ALL.size }, { of(it)?.part?.let { p -> -p } ?: 0 })
}
