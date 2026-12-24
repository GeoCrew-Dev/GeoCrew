package org.geocrew.core.ai

/** A layer as the model is told of it (ADR 0028): its [name], [kind] (POINT and so on) and [fields], and no value of any feature. */
data class LayerTold(val name: String, val kind: String?, val fields: List<String>)

/**
 * The open project's layers for the model, as much as fits in [MOST] letters: of those there is no room for only the names,
 * then how many more there are.
 */
object LayersTold {
    const val MOST = 4_000

    /** Room kept for saying that there are more. */
    private const val REST = 30

    fun of(layers: List<LayerTold>, most: Int = MOST): String {
        if (layers.isEmpty()) return ""
        val out = StringBuilder("Layers:\n")
        for ((i, l) in layers.withIndex()) {
            val name = "- ${l.name}"
            val whole = name + l.kind?.let { " ($it)" }.orEmpty() + (if (l.fields.isEmpty()) "" else ": " + l.fields.joinToString(", ")) + "\n"
            out.append(listOf(whole, "$name\n").firstOrNull { out.length + it.length + REST <= most } ?: return out.append("and ${layers.size - i} more").toString())
        }
        return out.toString().trimEnd()
    }
}
