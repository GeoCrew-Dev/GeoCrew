package org.geocrew.core.project

import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType

/**
 * The fields a point layer can have for how each point's place was found
 * (ADR 0004): the user adds them, and a point put where the phone or the
 * receiver was gets them filled in. They are known by their names in any
 * language of the app, like an attitude's; [others] are names without the
 * unit. The height is over the ellipsoid, and never goes into a field that
 * only says "height", which most take for the one above the sea.
 */
enum class PositionField(val type: FieldType, val names: Map<String, String>, private val others: Set<String>) {
    /** How far off it may be, in metres. */
    ERROR(FieldType.REAL, mapOf("zh" to "定位误差（米）", "en" to "Position error (m)"), setOf("定位误差", "position error")),

    /** What found it: the phone, or a receiver with a fixed solution, say. */
    SOURCE(FieldType.STRING, mapOf("zh" to "定位方式", "en" to "Position from"), emptySet()),

    HEIGHT(FieldType.REAL, mapOf("zh" to "椭球高（米）", "en" to "Ellipsoidal height (m)"), setOf("椭球高", "ellipsoidal height")),
    ;

    /** Its name in [language] ("zh", "en"); English for any other. */
    fun name(language: String): String = names[language] ?: names.getValue("en")

    /** Whether a field called [name] is this one. */
    fun called(name: String): Boolean = plain(name).let { n -> names.values.any { plain(it) == n } || n in others }

    companion object {
        // Full-width brackets are typed as often as the others, with a space before them or not.
        private fun plain(name: String) = name.trim().lowercase().replace('（', '(').replace('）', ')').replace(" (", "(")

        /** Which of [fields] are these, by name; one that cannot take what it would get is not. */
        fun found(fields: List<Field>): Map<PositionField, String> = entries.mapNotNull { part ->
            fields.firstOrNull { it.type == part.type && it.options == null && part.called(it.name) }?.let { part to it.name }
        }.toMap()

        /** Whether one of the fields called [existing] would be in the way of adding these. */
        fun taken(existing: List<String>): Boolean = existing.any { name -> entries.any { it.called(name) } }
    }
}

/**
 * Keeps a form's [PositionField]s ([fields], by [PositionField.found]) true to
 * the coordinates beside them: written when these come from the phone or a
 * receiver, and emptied once the user changes the coordinates by hand, for
 * they say nothing of that place: those of a point there already too
 * ([original]), which come back with its coordinates.
 */
class PositionNote(private val fields: Map<PositionField, String>, private val original: Map<String, String>) {
    // What each field has that the user did not write since.
    private val put = HashMap<String, String>().apply { for (name in fields.values) this[name] = original[name].orEmpty() }

    /** The coordinates are now those of a position with [values]; a part it does not know is emptied, not left as it was for another place. */
    fun found(values: Map<PositionField, String>, texts: MutableMap<String, String>) {
        for ((part, name) in fields) {
            val text = values[part].orEmpty()
            texts[name] = text
            put[name] = text
        }
    }

    /** The coordinates were changed by hand, [back] to what they were when the form opened or not; what the user wrote into the fields since stays. */
    fun byHand(texts: MutableMap<String, String>, back: Boolean = false) {
        for (name in fields.values) {
            if (texts[name].orEmpty() != put[name]) continue
            val text = if (back) original[name].orEmpty() else ""
            texts[name] = text
            put[name] = text
        }
    }
}
