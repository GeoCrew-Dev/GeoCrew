package org.geocrew.core.geology

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Words to pick for a field instead of typing them: [name] is what the list is called, [fields] the names of the fields it is offered for. */
data class WordList(val id: String, val name: String, val fields: List<String>, val words: List<String>)

/**
 * The words people keep typing in the field, as lists to pick from: rocks
 * and ages come with the app, and the user adds words, takes words out and
 * makes lists of their own. Kept on the phone, as [text]: what was changed
 * only, so that words the app gets later come too.
 */
class WordLists private constructor(private val own: List<Own>, /** Colours of ages the user changed, by their codes. */ val colors: Map<String, Int>) {
    // What the user did to a list: [name] and [fields] null where they are the app's.
    private data class Own(val id: String, val name: String?, val fields: List<String>?, val added: List<String>, val removed: Set<String>)

    constructor() : this(emptyList(), emptyMap())

    /** All lists, the app's first, in Chinese ([zh]) or English; the words the user added stand before the app's. */
    fun all(zh: Boolean): List<WordList> {
        val given = listOf(
            WordList(ROCKS, if (zh) "岩性" else "Rocks and soils", if (zh) listOf("岩性", "岩石", "岩石名称", "岩土名称", "土类") else listOf("Rock", "Lithology", "Rock type", "Soil"), if (zh) ROCKS_ZH else ROCKS_EN),
            WordList(AGES, if (zh) "地层时代" else "Ages", if (zh) listOf("地层时代", "时代", "地质时代", "地层", "地层代号") else listOf("Age", "Period", "Unit", "Geological age"), Ages.PICKED.map { if (zh) "${it.code} ${it.zh}" else "${it.code} ${it.en}" }),
        )
        return given.map { l ->
            val mine = own.firstOrNull { it.id == l.id } ?: return@map l
            l.copy(fields = mine.fields ?: l.fields, words = (mine.added + l.words.filter { it !in mine.removed }).distinct())
        } + own.filter { o -> given.none { it.id == o.id } }.map { WordList(it.id, it.name.orEmpty(), it.fields.orEmpty(), it.added) }
    }

    fun list(id: String, zh: Boolean): WordList? = all(zh).firstOrNull { it.id == id }

    /** The list offered for a field called [field]: the user's own before the app's; null for none. */
    fun forField(field: String, zh: Boolean): WordList? {
        fun plain(s: String) = s.trim().lowercase()
        // The app's lists are offered in either language: a project may be in the other one.
        return (all(zh) + all(!zh)).filter { l -> l.fields.any { plain(it) == plain(field) } && l.words.isNotEmpty() }.minByOrNull { if (it.id in GIVEN) 1 else 0 }
    }

    private fun changed(id: String, change: (Own) -> Own): WordLists {
        val was = own.firstOrNull { it.id == id } ?: Own(id, null, null, emptyList(), emptySet())
        val now = change(was)
        return WordLists(if (own.any { it.id == id }) own.map { if (it.id == id) now else it } else own + now, colors)
    }

    /** With [words] in list [id], those it has already left where they are; blank ones and ones too long are not taken. */
    fun add(id: String, words: List<String>): WordLists {
        val has = (list(id, true)?.words.orEmpty() + list(id, false)?.words.orEmpty()).toSet()
        val fresh = words.map { it.trim() }.filter { it.isNotEmpty() && it.length <= LONGEST && it !in has }.distinct()
        return changed(id) { o -> o.copy(added = (o.added + fresh).take(MOST), removed = o.removed - words.map { it.trim() }.toSet()) }
    }

    fun remove(id: String, words: Set<String>): WordLists = changed(id) { o -> o.copy(added = o.added - words, removed = if (id in GIVEN) o.removed + words else emptySet()) }

    /** With a new list called [name], and its id. */
    fun make(name: String): Pair<WordLists, String> {
        val id = generateSequence(1) { it + 1 }.map { "list-$it" }.first { i -> own.none { it.id == i } }
        return WordLists(own + Own(id, name.trim(), listOf(name.trim()), emptyList(), emptySet()), colors) to id
    }

    /** Without list [id]; one of the app's is as it came again. */
    fun drop(id: String): WordLists = WordLists(own.filter { it.id != id }, colors)

    /** With list [id] offered for the fields of these names. */
    fun offer(id: String, fields: List<String>): WordLists = changed(id) { o -> o.copy(fields = fields.map { it.trim() }.filter { it.isNotEmpty() }.distinct()) }

    /** With age [code] painted in [color]; null for the app's colour again. */
    fun paint(code: String, color: Int?): WordLists = WordLists(own, if (color == null) colors - code else colors + (code to color))

    fun text(): String = buildJsonObject {
        putJsonArray("lists") {
            for (o in own) addJsonObject {
                put("id", o.id)
                o.name?.let { put("name", it) }
                o.fields?.let { f -> putJsonArray("fields") { f.forEach { add(it) } } }
                putJsonArray("added") { o.added.forEach { add(it) } }
                putJsonArray("removed") { o.removed.forEach { add(it) } }
            }
        }
        putJsonObject("colors") { for ((code, c) in colors) put(code, "#%06x".format(c and 0xffffff)) }
    }.toString()

    companion object {
        const val ROCKS = "rocks"
        const val AGES = "ages"
        private val GIVEN = setOf(ROCKS, AGES)

        /** The longest word, and the most of the user's own in one list. */
        const val LONGEST = 60
        const val MOST = 5_000

        /** The lists [text] keeps; the app's own when it is none. */
        fun of(text: String?): WordLists {
            val o = runCatching { Json.parseToJsonElement(text.orEmpty()).jsonObject }.getOrNull() ?: return WordLists()
            fun strings(from: JsonObject, key: String) = (from[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            val own = (o["lists"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { l ->
                Own((l["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null, (l["name"] as? JsonPrimitive)?.contentOrNull, strings(l, "fields"), strings(l, "added").orEmpty(), strings(l, "removed").orEmpty().toSet())
            }
            val colors = (o["colors"] as? JsonObject).orEmpty().mapNotNull { (code, c) -> (c as? JsonPrimitive)?.contentOrNull?.removePrefix("#")?.toLongOrNull(16)?.let { code to (0xff000000 or it).toInt() } }.toMap()
            return WordLists(own, colors)
        }

        private val ROCKS_ZH = (
            "灰岩 白云岩 泥灰岩 生物碎屑灰岩 鲕粒灰岩 泥质灰岩 砂岩 粗砂岩 中砂岩 细砂岩 粉砂岩 石英砂岩 长石砂岩 岩屑砂岩 含砾砂岩 砾岩 角砾岩 泥岩 页岩 碳质页岩 硅质岩 煤 石膏 " +
                "花岗岩 二长花岗岩 花岗闪长岩 闪长岩 正长岩 辉长岩 辉绿岩 橄榄岩 蛇纹岩 伟晶岩 玄武岩 安山岩 流纹岩 英安岩 凝灰岩 火山角砾岩 " +
                "板岩 千枚岩 片岩 云母片岩 片麻岩 斜长角闪岩 混合岩 大理岩 石英岩 角岩 糜棱岩 碎裂岩 断层角砾岩 " +
                "填土 耕植土 粉质黏土 黏土 粉土 粉砂 细砂 中砂 粗砂 砾砂 圆砾 卵石 碎石 黄土 淤泥 泥炭 残坡积 冲积物 洪积物"
            ).split(' ')
        private val ROCKS_EN = (
            "Limestone,Dolomite,Marl,Bioclastic limestone,Oolitic limestone,Sandstone,Coarse sandstone,Fine sandstone,Siltstone,Quartz sandstone,Arkose,Pebbly sandstone,Conglomerate,Breccia,Mudstone,Shale,Black shale,Chert,Coal,Gypsum," +
                "Granite,Granodiorite,Diorite,Syenite,Gabbro,Diabase,Peridotite,Serpentinite,Pegmatite,Basalt,Andesite,Rhyolite,Dacite,Tuff,Volcanic breccia," +
                "Slate,Phyllite,Schist,Mica schist,Gneiss,Amphibolite,Migmatite,Marble,Quartzite,Hornfels,Mylonite,Cataclasite,Fault breccia," +
                "Made ground,Topsoil,Silty clay,Clay,Silt,Fine sand,Medium sand,Coarse sand,Gravel,Cobbles,Loess,Mud,Peat,Colluvium,Alluvium"
            ).split(',')
    }
}
