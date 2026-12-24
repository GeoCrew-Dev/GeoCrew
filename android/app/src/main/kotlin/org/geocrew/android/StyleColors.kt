package org.geocrew.android

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlinx.serialization.json.JsonObject
import org.geocrew.core.style.LayerStyle
import org.geocrew.core.style.StyleColor

// Between the colours of styles (core:style) and Compose's.

/** This colour of a style as Compose draws it. */
val StyleColor.ui: Color get() = Color(toArgb())

/** This colour, picked on the screen, as a style has it. */
val Color.ofStyle: StyleColor get() = StyleColor(toArgb())

/** A layer's style as project.current lists it, with [fallback] for its colour when it has none of its own. */
fun styleOf(layer: JsonObject, fallback: Color): LayerStyle = org.geocrew.core.style.styleOf(layer, fallback.ofStyle)

/** A colour as a style keeps it: #rrggbb, or #rrggbbaa when it is not opaque. */
fun colorHex(color: Color): String = org.geocrew.core.style.colorHex(color.ofStyle)

/** A colour as MapLibre takes it: #rrggbb, or rgba() when it is not opaque. */
fun mapColor(color: Color): String = org.geocrew.core.style.mapColor(color.ofStyle)
