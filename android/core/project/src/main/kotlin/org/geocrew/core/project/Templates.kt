package org.geocrew.core.project

import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType

/**
 * A field of a layer template: [key] says what it is for (the app finds a
 * point's number by it), [names] what it is called in each language the app
 * speaks, [description] what it means for the forms and the AI manual.
 */
data class TemplateField(val key: String, val type: FieldType, val names: Map<String, String>, val description: String) {
    /** Its name in [language] ("zh", "en"); English for any other. */
    fun name(language: String): String = names[language] ?: names.getValue(ENGLISH)

    fun field(language: String): Field = Field(name(language), type)
}

/**
 * A built-in kind of layer (ADR 0004): its table is named after [names] in the
 * project's language, [geometryType] is an OGC name, [crs] the CRS its
 * coordinates are kept in.
 */
data class LayerTemplate(
    val id: String,
    val names: Map<String, String>,
    val geometryType: String,
    val crs: String,
    val fields: List<TemplateField>,
) {
    fun name(language: String): String = names[language] ?: names.getValue(ENGLISH)

    /** Which of [columns] is the template's field [key], under its name in any language; null when none is. */
    fun column(key: String, columns: Collection<String>): String? {
        val names = fields.firstOrNull { it.key == key }?.names?.values ?: return null
        return columns.firstOrNull { it in names }
    }
}

private const val ENGLISH = "en"

/**
 * The built-in layer templates. Points are not only for geologists: a
 * hydrogeologist never measures dip. So a point has only a name and a
 * description besides its coordinates; everything else, such as rock type or
 * the depth to water, the user adds. Routes, sections and boreholes have rows of their own (stations,
 * beds, intervals) and come with their tools.
 */
object Templates {
    /** Where field points go, by hand or through the quick field-point flow (ADR 0004). */
    val FIELD_POINT = LayerTemplate(
        id = "field-point",
        names = mapOf("zh" to "野外点", "en" to "Field points"),
        geometryType = "POINT",
        crs = "EPSG:4490", // CGCS2000; GNSS positions are taken as CGCS2000 (ADR 0015)
        // The point's coordinates are its geometry; every other field the user adds.
        fields = listOf(
            TemplateField(NAME, FieldType.STRING, mapOf("zh" to "点名", "en" to "Name"), "the point's name, D001 and on by default"),
            TemplateField(DESCRIPTION, FieldType.STRING, mapOf("zh" to "描述", "en" to "Description"), "what was seen at the point"),
        ),
    )

    /** Lines drawn in the field (boundaries, faults, routes), with a name and a description like points. */
    val FIELD_LINE = LayerTemplate(
        id = "field-line",
        names = mapOf("zh" to "野外线", "en" to "Field lines"),
        geometryType = "LINESTRING",
        crs = "EPSG:4490",
        fields = listOf(
            TemplateField(NAME, FieldType.STRING, mapOf("zh" to "名称", "en" to "Name"), "the line's name"),
            TemplateField(DESCRIPTION, FieldType.STRING, mapOf("zh" to "描述", "en" to "Description"), "what the line is"),
        ),
    )

    /** Areas drawn in the field (outcrops, zones, plots), with a name and a description like points. */
    val FIELD_POLYGON = LayerTemplate(
        id = "field-polygon",
        names = mapOf("zh" to "野外面", "en" to "Field areas"),
        geometryType = "POLYGON",
        crs = "EPSG:4490",
        fields = listOf(
            TemplateField(NAME, FieldType.STRING, mapOf("zh" to "名称", "en" to "Name"), "the area's name"),
            TemplateField(DESCRIPTION, FieldType.STRING, mapOf("zh" to "描述", "en" to "Description"), "what the area is"),
        ),
    )

    /**
     * GPS tracks: the line walked, when its recording started and stopped (UTC)
     * and how long it is, worked out when it is saved.
     */
    val TRACK = LayerTemplate(
        id = "track",
        names = mapOf("zh" to "轨迹", "en" to "Tracks"),
        geometryType = "LINESTRING",
        crs = "EPSG:4490",
        fields = listOf(
            TemplateField(NAME, FieldType.STRING, mapOf("zh" to "名称", "en" to "Name"), "the track's name, when it started by default"),
            TemplateField(DESCRIPTION, FieldType.STRING, mapOf("zh" to "描述", "en" to "Description"), "what the track was for"),
            TemplateField(STARTED, FieldType.DATETIME, mapOf("zh" to "开始时间", "en" to "Started"), "when its recording started"),
            TemplateField(ENDED, FieldType.DATETIME, mapOf("zh" to "结束时间", "en" to "Ended"), "when its last position was recorded"),
            TemplateField(LENGTH, FieldType.REAL, mapOf("zh" to "长度（米）", "en" to "Length (m)"), "its length in metres along the WGS84 ellipsoid, when saved"),
        ),
    )

    /**
     * Samples taken in the field, of rock, soil, water or anything else: each
     * with a number of its own, which its label and the form that goes to the
     * laboratory carry too.
     */
    val SAMPLE = LayerTemplate(
        id = "sample",
        names = mapOf("zh" to "样品", "en" to "Samples"),
        geometryType = "POINT",
        crs = "EPSG:4490",
        fields = listOf(
            TemplateField(NAME, FieldType.STRING, mapOf("zh" to "样品编号", "en" to "Sample number"), "the sample's own number, YP001 and on by default (S001 in English), going on from the last one's own way of numbering"),
            TemplateField(SAMPLE_KIND, FieldType.STRING, mapOf("zh" to "样品类型", "en" to "Sample type"), "what it is of: rock, soil, water"),
            TemplateField(SAMPLED, FieldType.DATETIME, mapOf("zh" to "采样时间", "en" to "Sampled"), "when it was taken"),
            TemplateField(DEPTH, FieldType.REAL, mapOf("zh" to "采样深度（米）", "en" to "Sampling depth (m)"), "how far below the ground it was taken, in metres; empty at the surface"),
            TemplateField(TESTS, FieldType.STRING, mapOf("zh" to "测试项目", "en" to "Tests"), "what the laboratory is to measure in it"),
            TemplateField(DESCRIPTION, FieldType.STRING, mapOf("zh" to "描述", "en" to "Description"), "what the sample is like"),
        ),
    )

    /**
     * The legs of a traverse along which a section is measured: which section
     * each is of, its number, the way it goes, its slope and its length. The
     * point stands where the leg starts.
     */
    val SECTION_LEG = LayerTemplate(
        id = "section-leg",
        names = mapOf("zh" to "剖面导线", "en" to "Section legs"),
        geometryType = "POINT",
        crs = "EPSG:4490",
        fields = listOf(
            TemplateField(NAME, FieldType.STRING, mapOf("zh" to "导线号", "en" to "Leg"), "the leg's number, by the stops it goes between: 0-1, 1-2 and on"),
            TemplateField(SECTION, FieldType.STRING, mapOf("zh" to "剖面号", "en" to "Section"), "the section it is of; the same in the layer of its beds"),
            TemplateField(AZIMUTH, FieldType.REAL, mapOf("zh" to "导线方位（°）", "en" to "Leg azimuth (°)"), "the way it goes, in degrees clockwise from true north, 0 to 360"),
            TemplateField(SLOPE, FieldType.REAL, mapOf("zh" to "坡度（°）", "en" to "Slope (°)"), "how steeply it goes up, in degrees; down with a minus; 0 on the level"),
            TemplateField(SLOPE_LENGTH, FieldType.REAL, mapOf("zh" to "斜距（米）", "en" to "Slope length (m)"), "how long it is along the ground, in metres"),
            TemplateField(START_HEIGHT, FieldType.REAL, mapOf("zh" to "起点高程（米）", "en" to "Start height (m)"), "how high it starts, in metres; only the first leg's counts, and it may be left empty"),
            TemplateField(DESCRIPTION, FieldType.STRING, mapOf("zh" to "描述", "en" to "Description"), "what was seen on it"),
        ),
    )

    /**
     * The beds met along such a traverse, in the order they were walked
     * through: each from where the one before it ends to some way along a leg.
     */
    val SECTION_BED = LayerTemplate(
        id = "section-bed",
        names = mapOf("zh" to "剖面分层", "en" to "Section beds"),
        geometryType = "POINT",
        crs = "EPSG:4490",
        fields = listOf(
            TemplateField(NAME, FieldType.STRING, mapOf("zh" to "层号", "en" to "Bed"), "the bed's number, 1, 2 and on as they are walked through"),
            TemplateField(SECTION, FieldType.STRING, mapOf("zh" to "剖面号", "en" to "Section"), "the section it is of; the same in the layer of its legs"),
            TemplateField(END_LEG, FieldType.STRING, mapOf("zh" to "到哪条导线", "en" to "Ends on leg"), "the number of the leg it ends on"),
            TemplateField(END_AT, FieldType.REAL, mapOf("zh" to "到导线的多少米", "en" to "Ends at (m)"), "how far along that leg it ends, in metres along the slope from the leg's start; empty for the leg's end"),
            TemplateField(ROCK, FieldType.STRING, mapOf("zh" to "岩性", "en" to "Rock"), "what it is of, such as grey limestone"),
            TemplateField(UNIT, FieldType.STRING, mapOf("zh" to "地层", "en" to "Unit"), "the formation or age it belongs to"),
            TemplateField(DIP_DIRECTION, FieldType.REAL, mapOf("zh" to "倾向", "en" to "Dip direction"), "the way it dips, 0 to 360 degrees; empty where it was not measured"),
            TemplateField(DIP, FieldType.REAL, mapOf("zh" to "倾角", "en" to "Dip"), "how steeply it dips, 0 to 90 degrees"),
            TemplateField(DESCRIPTION, FieldType.STRING, mapOf("zh" to "描述", "en" to "Description"), "what it looks like"),
        ),
    )

    /**
     * The beds of boreholes, wells, pits and logged profiles, each from one
     * depth to another; which hole each is of is a field, so that one layer
     * holds them all. The point stands at the hole.
     */
    val BORE_BED = LayerTemplate(
        id = "bore-bed",
        names = mapOf("zh" to "钻孔分层", "en" to "Borehole beds"),
        geometryType = "POINT",
        crs = "EPSG:4490",
        fields = listOf(
            TemplateField(NAME, FieldType.STRING, mapOf("zh" to "层号", "en" to "Bed"), "the bed's number in its hole, 1, 2 and on from the top down"),
            TemplateField(HOLE, FieldType.STRING, mapOf("zh" to "孔号", "en" to "Hole"), "the borehole, well or pit it is in"),
            TemplateField(FROM, FieldType.REAL, mapOf("zh" to "起始深度（米）", "en" to "From (m)"), "how deep it begins, in metres below the top of the hole"),
            TemplateField(TO, FieldType.REAL, mapOf("zh" to "终止深度（米）", "en" to "To (m)"), "how deep it ends, in metres below the top of the hole"),
            TemplateField(ROCK, FieldType.STRING, mapOf("zh" to "岩性", "en" to "Rock"), "what it is of, rock or soil, such as silty clay"),
            TemplateField(UNIT, FieldType.STRING, mapOf("zh" to "地层", "en" to "Unit"), "the formation or age it belongs to"),
            TemplateField(DESCRIPTION, FieldType.STRING, mapOf("zh" to "描述", "en" to "Description"), "what it looks like"),
        ),
    )

    const val HOLE = "hole"
    const val FROM = "from"
    const val TO = "to"
    const val SECTION = "section"
    const val AZIMUTH = "azimuth"
    const val SLOPE = "slope"
    const val SLOPE_LENGTH = "slope-length"
    const val START_HEIGHT = "start-height"
    const val END_LEG = "end-leg"
    const val END_AT = "end-at"
    const val ROCK = "rock"
    const val UNIT = "unit"
    const val DIP_DIRECTION = "dip-direction"
    const val DIP = "dip"
    const val SAMPLE_KIND = "sample-kind"
    const val SAMPLED = "sampled"
    const val DEPTH = "depth"
    const val TESTS = "tests"
    const val NAME = "name"
    const val DESCRIPTION = "description"
    const val STARTED = "started"
    const val ENDED = "ended"
    const val LENGTH = "length"

    val all: List<LayerTemplate> = listOf(FIELD_POINT, FIELD_LINE, FIELD_POLYGON, TRACK, SAMPLE, SECTION_LEG, SECTION_BED, BORE_BED)

    fun byId(id: String?): LayerTemplate? = all.firstOrNull { it.id == id }

    /** The field template for features of [geometry] (POINT, LINESTRING, POLYGON): points, lines or areas. */
    fun forGeometry(geometry: String): LayerTemplate? = when (geometry) {
        "POINT" -> FIELD_POINT
        "LINESTRING" -> FIELD_LINE
        "POLYGON" -> FIELD_POLYGON
        else -> null
    }

    /**
     * What the part of a vector layer (ADR 0017) holding [geometry] is called
     * after the layer's name, in [language]: 断层 线, Faults lines.
     */
    fun partName(geometry: String, language: String): String {
        val zh = language.startsWith("zh")
        return when (geometry) {
            "POINT" -> if (zh) "点" else "points"
            "LINESTRING" -> if (zh) "线" else "lines"
            else -> if (zh) "面" else "areas"
        }
    }
}
