package org.geocrew.android

import android.content.Context
import java.io.File

/**
 * The user's own Tianditu key (ADR 0015: users bring their keys). It lives in
 * the app's own files, out of backups; it is never logged, and goes only to
 * tianditu.gov.cn, as the `tk` of each tile request.
 */
object TiandituKey {
    private fun file(context: Context) = File(context.noBackupFilesDir, "keys/tianditu")

    fun read(context: Context): String? =
        file(context).takeIf { it.isFile }?.readText()?.removePrefix("\uFEFF")?.trim()?.takeIf(::isValid)

    fun write(context: Context, key: String) {
        require(isValid(key)) { "not a Tianditu key" }
        val f = file(context)
        f.parentFile?.mkdirs()
        f.writeText(key)
    }

    /** Tianditu keys are 32 hexadecimal digits. */
    fun isValid(key: String): Boolean = KEY.matches(key)

    private val KEY = Regex("[0-9a-fA-F]{32}")
}

/** MapLibre styles for the basemaps (ADR 0006, 0015). */
object MapStyles {
    /** One Tianditu Web Mercator tile host; tiles are spread over t0 to t7. */
    private const val TILE =
        "https://t@N@.tianditu.gov.cn/@L@_w/wmts?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=@L@&STYLE=default" +
            "&TILEMATRIXSET=w&FORMAT=tiles&TILEMATRIX={z}&TILEROW={y}&TILECOL={x}&tk=@TK@"

    /**
     * The Tianditu maps a project can show under its layers, each a base and
     * its labels: imagery (img, cia), the vector map (vec, cva) and terrain
     * (ter, cta). Tianditu's terrain goes to zoom 14.
     */
    enum class Tianditu(val base: String, val labels: String, val maxZoom: Int) {
        IMAGERY("img", "cia", 18),
        VECTOR("vec", "cva", 18),
        TERRAIN("ter", "cta", 14),
    }

    /** One of Tianditu's maps or labels ([layer]: img, cia, vec ...) as the map shows it, with the user's [key]. */
    internal fun tianditu(layer: String, key: String): ShownBase {
        val zoom = entries(layer)?.maxZoom ?: 18
        return ShownBase("$OWN_MAP-tianditu-$layer", (0..7).map { TILE.replace("@N@", "$it").replace("@L@", layer).replace("@TK@", key) }, 0f, zoom.toFloat(), 256, null, false, null)
    }

    private fun entries(layer: String) = Tianditu.entries.firstOrNull { it.base == layer || it.labels == layer }

    /** The style everything is put on: a plain ground. */
    const val BLANK = """{"version":8,"glyphs":"${Fonts.URL}","sources":{},"layers":[{"id":"bg","type":"background","paint":{"background-color":"#f2efe9"}}]}"""
}
