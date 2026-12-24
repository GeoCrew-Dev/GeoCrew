package org.geocrew.core.project.maps

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/** What a map service says of its own tiles (TileJSON): from which zoom to which it has them, and whom to credit. */
data class TileJson(val minZoom: Int?, val maxZoom: Int?, val credit: List<Credit>) {
    companion object {
        /** The TileJSON [text]; null when it is something else (a page asking to sign in, say). */
        fun read(text: String): TileJson? {
            val o = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
            if ("tiles" !in o && "tilejson" !in o) return null
            fun zoom(key: String) = (o[key] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }?.toInt()?.coerceIn(0, 22)
            return TileJson(zoom("minzoom"), zoom("maxzoom"), credits((o["attribution"] as? JsonPrimitive)?.contentOrNull.orEmpty()))
        }

        /** The credit in a bit of HTML: each link on its own, and what stands between them. Other tags and what is not https go. */
        fun credits(html: String): List<Credit> {
            val out = ArrayList<Credit>()
            fun add(piece: String, link: String?) {
                val words = unescape(Regex("<[^>]*>").replace(piece, "")).replace(Regex("""\s+"""), " ").trim().trim('|', ',').trim()
                if (words.isNotEmpty()) out += Credit(words, link)
            }
            var at = 0
            for (m in LINK.findAll(html)) {
                add(html.substring(at, m.range.first), null)
                add(m.groupValues[2], unescape(m.groupValues[1]).takeIf { it.startsWith("https://", ignoreCase = true) })
                at = m.range.last + 1
            }
            add(html.substring(at), null)
            return out.distinctBy { it.text }
        }

        private fun unescape(text: String) = text.replace("&copy;", "©").replace("&#169;", "©").replace("&nbsp;", " ").replace("&quot;", "\"").replace("&#39;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

        private val LINK = Regex("""<a\s[^>]*?href\s*=\s*["']([^"']*)["'][^>]*>(.*?)</a\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    }
}
