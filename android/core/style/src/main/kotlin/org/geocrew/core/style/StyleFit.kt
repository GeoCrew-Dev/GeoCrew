package org.geocrew.core.style

/** What of a style was left out as another layer cannot take it ([fittedTo]): [name] is the field it needed, [count] how many rules. */
data class StyleLoss(val kind: Kind, val name: String? = null, val count: Int = 0) {
    enum class Kind {
        /** The colours by the values or ranges of field [name], which the layer lacks: it is drawn in one colour. */
        FIELD,

        /** Ranges of field [name], which holds no numbers there: it is drawn in one colour. */
        NOT_NUMBERS,

        /** The colours by field [name], none of whose values the layer has: everything is drawn as "other". */
        VALUES,

        /** [count] rules whose conditions the layer cannot use. */
        RULES,

        /** The label by field [name], which the layer lacks. */
        LABEL,

        /** The label worded by an expression the layer cannot use. */
        LABEL_WORDS,
    }
}

/** A style as a layer can take it, and what was left out for that. */
class FittedStyle(val style: LayerStyle, val lost: List<StyleLoss>)

/** Whether a field of [type], as layer.info names it, holds numbers. */
fun holdsNumbers(type: String?): Boolean = type == "integer" || type == "integer64" || type == "real"

/**
 * This style for another layer, with [fields] (each name's type) and, when
 * [attitudes], the ones an attitude is drawn from; [usable] says whether it
 * can use an expression. What needs a field that is not there goes, and is
 * said, rather than drawing every feature as "other" without a word. Numbers
 * past what a style takes, as a file may have, are brought to the nearest
 * it takes.
 */
fun LayerStyle.fittedTo(fields: Map<String, String?>, attitudes: Boolean, usable: (String) -> Boolean): FittedStyle {
    val lost = ArrayList<StyleLoss>()
    val by = field
    val fits = when {
        by == null -> true
        by !in fields -> false.also { lost += StyleLoss(StyleLoss.Kind.FIELD, by) }
        ranges != null && !holdsNumbers(fields[by]) -> false.also { lost += StyleLoss(StyleLoss.Kind.NOT_NUMBERS, by) }
        else -> true
    }
    val kept = rules?.filter { it.where.isNotBlank() && usable(it.where) }?.take(MAX_RULES)
    if (rules != null && kept!!.size < rules.size) lost += StyleLoss(StyleLoss.Kind.RULES, count = rules.size - kept.size)
    val words = labelExpr?.takeIf(usable)
    if (labelExpr != null && words == null) lost += StyleLoss(StyleLoss.Kind.LABEL_WORDS)
    // Empty says no label: that goes for any layer.
    val named = label?.takeIf { it.isEmpty() || it in fields }
    // Behind an expression that is used, nobody saw it.
    if (label != null && named == null && words == null) lost += StyleLoss(StyleLoss.Kind.LABEL, label)
    fun Look.within() = copy(size = size?.coerceIn(Look.SIZES), width = width?.coerceIn(Look.WIDTHS))
    return FittedStyle(
        copy(
            size = size.coerceIn(Look.SIZES),
            width = width.coerceIn(Look.WIDTHS),
            fill = fill.coerceIn(0f, 1f),
            field = by.takeIf { fits },
            classes = if (fits) classes.distinctBy { it.value }.take(MAX_CLASSES).map { it.copy(look = it.look.within()) } else emptyList(),
            ranges = if (fits) ranges?.filter { it.from <= it.to }?.take(MAX_CLASSES)?.map { it.copy(look = it.look.within()) } else null,
            method = method.takeIf { fits },
            rules = kept?.map { it.copy(look = it.look.within()) }?.ifEmpty { null },
            label = named,
            labelExpr = words,
            attitude = attitude && attitudes,
            labelSize = labelSize.coerceIn(LABEL_SIZES),
        ),
        lost,
    )
}

/** The sizes labels take, in dp. */
val LABEL_SIZES = 8f..32f
