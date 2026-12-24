package org.geocrew.android

import android.app.Activity
import android.content.res.Configuration
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import kotlin.math.roundToInt

/**
 * Material 3 (ADR 0016) with the phone's own colours by default (dynamic colour,
 * Android 12+), or GeoCrew's teal when the user turns that off; light or dark as
 * the settings say. The status and navigation bar icons follow the app's theme.
 */
@Composable
fun GeoCrewTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val dark = when (settings.themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val colors = when {
        settings.highContrast -> if (dark) DarkContrast else LightContrast
        settings.dynamicColor && dark -> dynamicDarkColorScheme(context)
        settings.dynamicColor -> dynamicLightColorScheme(context)
        dark -> DarkTeal
        else -> LightTeal
    }
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    CompositionLocalProvider(LocalHighContrast provides settings.highContrast) { MaterialTheme(colorScheme = colors, content = content) }
}

/** Whether the user asked for high contrast: what is see-through otherwise is not then. */
val LocalHighContrast = staticCompositionLocalOf { false }

/** How see-through the buttons and panels over the map are: not at all in high contrast. */
val translucency: Float
    @Composable @ReadOnlyComposable get() = if (LocalHighContrast.current) 1f else TRANSLUCENT

/** How much bigger everything is that is measured in dp for fingers in gloves: a button of 48 is one of 58, and what is between them grows alike. */
private const val GLOVED = 1.2f

/**
 * What [base] is like for fingers in gloves: every dp bigger, letters as they were. The whole activity gets it, so that
 * dialogs, sheets and menus, which measure for themselves, do too.
 */
internal fun gloved(base: Configuration): Configuration = Configuration().apply {
    densityDpi = (base.densityDpi * GLOVED).roundToInt()
    fontScale = base.fontScale / GLOVED
}

/**
 * Light status bar icons while it shows, whatever the theme: the map runs under
 * the status bar, and imagery is mostly dark. When it goes, the icons are those
 * of the theme by then: the phone may have gone dark meanwhile.
 */
@Composable
internal fun LightStatusIcons() {
    val view = LocalView.current
    val lightTheme by rememberUpdatedState(MaterialTheme.colorScheme.surface.luminance() > 0.5f)
    val bars = remember(view) { (view.context as? Activity)?.window?.let { WindowCompat.getInsetsController(it, view) } }
    // Comes after the theme's own, which sets them anew when it changes.
    SideEffect { bars?.isAppearanceLightStatusBars = false }
    DisposableEffect(bars) { onDispose { bars?.isAppearanceLightStatusBars = lightTheme } }
}

private val LightTeal = lightColorScheme(
    primary = Color(0xFF006A60),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF9EF2E4),
    onPrimaryContainer = Color(0xFF00201C),
    secondary = Color(0xFF4A635F),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCCE8E2),
    onSecondaryContainer = Color(0xFF05201C),
    tertiary = Color(0xFF456179),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFCCE5FF),
    onTertiaryContainer = Color(0xFF001E31),
    background = Color(0xFFF4FBF8),
    onBackground = Color(0xFF161D1C),
    surface = Color(0xFFF4FBF8),
    onSurface = Color(0xFF161D1C),
    surfaceVariant = Color(0xFFDAE5E1),
    onSurfaceVariant = Color(0xFF3F4946),
    outline = Color(0xFF6F7976),
)

private val DarkTeal = darkColorScheme(
    primary = Color(0xFF82D5C8),
    onPrimary = Color(0xFF003731),
    primaryContainer = Color(0xFF005048),
    onPrimaryContainer = Color(0xFF9EF2E4),
    secondary = Color(0xFFB1CCC6),
    onSecondary = Color(0xFF1C3531),
    secondaryContainer = Color(0xFF334B47),
    onSecondaryContainer = Color(0xFFCCE8E2),
    tertiary = Color(0xFFADCAE5),
    onTertiary = Color(0xFF153349),
    tertiaryContainer = Color(0xFF2D4960),
    onTertiaryContainer = Color(0xFFCCE5FF),
    background = Color(0xFF0E1513),
    onBackground = Color(0xFFDDE4E1),
    surface = Color(0xFF0E1513),
    onSurface = Color(0xFFDDE4E1),
    surfaceVariant = Color(0xFF3F4946),
    onSurfaceVariant = Color(0xFFBEC9C5),
    outline = Color(0xFF899390),
)

// Every pair of colours that words and signs are drawn in is at least 7 to 1 apart (WCAG AAA; ThemeContrastTest), and
// edges that part one thing from another are as dark, or as light, as the words.
internal val LightContrast = lightColorScheme(
    primary = Color(0xFF00382F), onPrimary = Color.White, primaryContainer = Color(0xFFB9F2E7), onPrimaryContainer = Color.Black, inversePrimary = Color(0xFFA6FFF0),
    secondary = Color(0xFF1F3733), onSecondary = Color.White, secondaryContainer = Color(0xFFCFE6E0), onSecondaryContainer = Color.Black,
    tertiary = Color(0xFF14304A), onTertiary = Color.White, tertiaryContainer = Color(0xFFD3E6FB), onTertiaryContainer = Color.Black,
    background = Color.White, onBackground = Color.Black, surface = Color.White, onSurface = Color.Black, surfaceVariant = Color(0xFFE6E6E6), onSurfaceVariant = Color.Black, surfaceTint = Color(0xFF00382F),
    inverseSurface = Color.Black, inverseOnSurface = Color.White, error = Color(0xFF8C0009), onError = Color.White, errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color.Black,
    outline = Color.Black, outlineVariant = Color.Black,
    surfaceBright = Color.White, surfaceDim = Color(0xFFE6E6E6), surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color(0xFFF5F5F5), surfaceContainerHigh = Color(0xFFF0F0F0), surfaceContainerHighest = Color(0xFFE6E6E6),
)

internal val DarkContrast = darkColorScheme(
    primary = Color(0xFFA6FFF0), onPrimary = Color.Black, primaryContainer = Color(0xFF004A41), onPrimaryContainer = Color.White, inversePrimary = Color(0xFF00382F),
    secondary = Color(0xFFD6F0EA), onSecondary = Color.Black, secondaryContainer = Color(0xFF263D39), onSecondaryContainer = Color.White,
    tertiary = Color(0xFFD3E6FB), onTertiary = Color.Black, tertiaryContainer = Color(0xFF1D3850), onTertiaryContainer = Color.White,
    background = Color.Black, onBackground = Color.White, surface = Color.Black, onSurface = Color.White, surfaceVariant = Color(0xFF2A2A2A), onSurfaceVariant = Color.White, surfaceTint = Color(0xFFA6FFF0),
    inverseSurface = Color.White, inverseOnSurface = Color.Black, error = Color(0xFFFFD2CC), onError = Color.Black, errorContainer = Color(0xFF7A0008), onErrorContainer = Color.White,
    outline = Color.White, outlineVariant = Color.White,
    surfaceBright = Color(0xFF2A2A2A), surfaceDim = Color.Black, surfaceContainerLowest = Color.Black, surfaceContainerLow = Color.Black, surfaceContainer = Color(0xFF141414), surfaceContainerHigh = Color(0xFF1C1C1C), surfaceContainerHighest = Color(0xFF2A2A2A),
)
