package org.geocrew.core.style

import java.util.Locale
import kotlin.math.cbrt
import kotlin.math.pow
import kotlin.math.roundToInt

/** A colour a style has: its opacity, red, green and blue in eight bits each, the opacity the highest ([argb]). */
@JvmInline
value class StyleColor(private val argb: Int) {
    constructor(argb: Long) : this(argb.toInt())

    fun toArgb(): Int = argb

    /** How opaque it is, 0 to 1. */
    val alpha: Float get() = ((argb ushr 24) and 0xff) / 255f

    /** Its red, green and blue, 0 to 1 each. */
    val red: Float get() = ((argb ushr 16) and 0xff) / 255f
    val green: Float get() = ((argb ushr 8) and 0xff) / 255f
    val blue: Float get() = (argb and 0xff) / 255f

    fun copy(alpha: Float): StyleColor = StyleColor((argb and 0xffffff) or ((alpha.coerceIn(0f, 1f) * 255 + 0.5f).toInt() shl 24))

    override fun toString(): String = colorHex(this)

    companion object {
        val Black = StyleColor(0xFF000000)
        val White = StyleColor(0xFFFFFFFF)
        val Gray = StyleColor(0xFF888888)
        val Red = StyleColor(0xFFFF0000)
        val Blue = StyleColor(0xFF0000FF)

        /** None yet: one is chosen later. */
        val Unspecified = StyleColor(0L)
    }
}

/** Colours to choose from: strong enough to read on imagery, and told apart by colour-blind eyes as far as can be. */
val PALETTE: List<StyleColor> = listOf(
    0xFFE53935, 0xFFD81B60, 0xFF8E24AA, 0xFF5E35B1, 0xFF3949AB, 0xFF1E88E5, 0xFF039BE5, 0xFF00ACC1,
    0xFF00897B, 0xFF43A047, 0xFF7CB342, 0xFFC0CA33, 0xFFFDD835, 0xFFFFB300, 0xFFFB8C00, 0xFFF4511E,
    0xFF6D4C41, 0xFF757575, 0xFF546E7A, 0xFF000000, 0xFFFFFFFF,
).map { StyleColor(it) }

/** The colour of a code as a style keeps it, #rrggbb or #rrggbbaa in either case; null for anything else. */
fun colorOf(code: String): StyleColor? {
    val hex = code.takeIf { it.startsWith("#") }?.substring(1) ?: return null
    if ((hex.length != 6 && hex.length != 8) || !hex.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }) return null
    val a = if (hex.length == 8) hex.substring(6).toLong(16) else 0xffL
    return StyleColor((a shl 24) or hex.substring(0, 6).toLong(16))
}

/** A colour as a style keeps it: #rrggbb, or #rrggbbaa when it is not opaque. */
fun colorHex(color: StyleColor): String {
    val argb = color.toArgb()
    val a = (argb ushr 24) and 0xff
    return if (a != 0xff) "#%06x%02x".format(argb and 0xffffff, a) else "#%06x".format(argb and 0xffffff)
}

/** A colour as MapLibre takes it: #rrggbb, or rgba() when it is not opaque. */
fun mapColor(color: StyleColor): String {
    val argb = color.toArgb()
    val a = (argb ushr 24) and 0xff
    if (a == 0xff) return "#%06x".format(argb and 0xffffff)
    return "rgba(%d, %d, %d, %.3f)".format(Locale.ROOT, (argb shr 16) and 0xff, (argb shr 8) and 0xff, argb and 0xff, a / 255.0)
}

/** The colour a share [t] of the way from [from] to [to], as the eye sees it (in Oklab). */
fun lerp(from: StyleColor, to: StyleColor, t: Float): StyleColor {
    if (t <= 0f) return from
    if (t >= 1f) return to
    val (a, b) = oklab(from.toArgb()) to oklab(to.toArgb())
    val mixed = DoubleArray(3) { a[it] + (b[it] - a[it]) * t }
    val alpha = ((from.alpha + (to.alpha - from.alpha) * t) * 255).roundToInt()
    return StyleColor((alpha shl 24) or rgb(mixed))
}

// Björn Ottosson's Oklab of a colour's red, green and blue.
private fun oklab(argb: Int): DoubleArray {
    fun linear(shift: Int): Double = (((argb ushr shift) and 0xff) / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
    val (r, g, b) = Triple(linear(16), linear(8), linear(0))
    val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
    val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
    val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
    return doubleArrayOf(0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s, 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s, 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s)
}

private fun rgb(lab: DoubleArray): Int {
    fun cube(x: Double) = x * x * x
    val l = cube(lab[0] + 0.3963377774 * lab[1] + 0.2158037573 * lab[2])
    val m = cube(lab[0] - 0.1055613458 * lab[1] - 0.0638541728 * lab[2])
    val s = cube(lab[0] - 0.0894841775 * lab[1] - 1.2914855480 * lab[2])
    fun byte(x: Double): Int = ((if (x <= 0.0031308) x * 12.92 else 1.055 * x.pow(1 / 2.4) - 0.055).coerceIn(0.0, 1.0) * 255).roundToInt()
    return (byte(4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s) shl 16) or (byte(-1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s) shl 8) or
        byte(-0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s)
}
