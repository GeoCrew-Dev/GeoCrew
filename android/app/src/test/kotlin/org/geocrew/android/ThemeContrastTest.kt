package org.geocrew.android

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.test.Test
import kotlin.test.assertEquals

/** The colours of high contrast: every pair words are drawn in is 7 to 1 apart or more, as WCAG has it at its strictest. */
class ThemeContrastTest {
    private fun apart(a: Color, b: Color): Double {
        val (light, dark) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (light + 0.05) / (dark + 0.05)
    }

    private fun pairs(c: ColorScheme) = listOf(c.surface, c.surfaceBright, c.surfaceDim, c.surfaceContainerLowest, c.surfaceContainerLow, c.surfaceContainer, c.surfaceContainerHigh, c.surfaceContainerHighest, c.surfaceVariant, c.background)
        .flatMap { on -> listOf("words" to c.onSurface, "small words" to c.onSurfaceVariant, "links" to c.primary, "mistakes" to c.error, "edges" to c.outline, "thin edges" to c.outlineVariant).map { (what, colour) -> Triple(what, colour, on) } } + listOf(
        Triple("a button", c.onPrimary, c.primary), Triple("a chosen thing", c.onPrimaryContainer, c.primaryContainer), Triple("secondary", c.onSecondary, c.secondary), Triple("a chip", c.onSecondaryContainer, c.secondaryContainer),
        Triple("tertiary", c.onTertiary, c.tertiary), Triple("tertiary container", c.onTertiaryContainer, c.tertiaryContainer), Triple("error", c.onError, c.error), Triple("error container", c.onErrorContainer, c.errorContainer),
        Triple("a message", c.inverseOnSurface, c.inverseSurface), Triple("a message's button", c.inversePrimary, c.inverseSurface),
    )

    @Test
    fun wordsStandOutFromWhatTheyAreOn() {
        for (c in listOf(LightContrast, DarkContrast)) assertEquals(emptyList(), pairs(c).filter { (_, a, b) -> apart(a, b) < 7 }.map { (what, a, b) -> "$what: ${apart(a, b)}" })
    }
}
