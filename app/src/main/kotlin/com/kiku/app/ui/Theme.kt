package com.kiku.app.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/**
 * Quiet Surface roles (Yomu’s token model, AGPL-3.0, and OpenOats’ card hierarchy, MIT). Warm paper
 * preserves the original palette. Dynamic maps Android’s colour roles to the same semantic contract.
 */
data class KikuColors(
    val surface: Color,
    val surfaceRaised: Color,
    val ink: Color,
    val inkMuted: Color,
    val live: Color,
    val onLive: Color,
    val info: Color,
    val edge: Color,
    val success: Color,
    val error: Color,
    val warn: Color,
    val isDark: Boolean
) {
    /** Interactive edges must remain visible on both paper and raised surfaces. */
    val controlOutline: Color get() = inkMuted.copy(alpha = 0.84f).compositeOver(surfaceRaised)
}

private val Day = KikuColors(
    surface = Color(0xFFF7F3EA),
    surfaceRaised = Color(0xFFFFFCF5),
    ink = Color(0xFF221F1B),
    inkMuted = Color(0xFF6A6459),
    live = Color(0xFFC2410C),
    onLive = Color(0xFFFFF7ED),
    info = Color(0xFF0E7490),
    edge = Color(0xFFDED5C4),
    success = Color(0xFF15803D),
    error = Color(0xFFB91C1C),
    warn = Color(0xFFB45309),
    isDark = false
)

private val Night = KikuColors(
    surface = Color(0xFF1C1A17),
    surfaceRaised = Color(0xFF26231F),
    ink = Color(0xFFEDE6D8),
    inkMuted = Color(0xFFA29A8B),
    live = Color(0xFFF97340),
    onLive = Color(0xFF1A1613),
    info = Color(0xFF38BDF8),
    edge = Color(0xFF453F36),
    success = Color(0xFF4ADE80),
    error = Color(0xFFF87171),
    warn = Color(0xFFFBBF24),
    isDark = true
)

val LocalKikuColors = staticCompositionLocalOf { Day }

/** Shorthand: `KikuTheme.colors.inkMuted`. */
object KikuTheme {
    val colors: KikuColors
        @Composable get() = LocalKikuColors.current
}

internal fun fixedColors(palette: ThemePalette, dark: Boolean): KikuColors = when (palette) {
    ThemePalette.DYNAMIC -> error("Dynamic colours require the Android theme")
    ThemePalette.PAPER -> if (dark) Night else Day
    ThemePalette.TIDE -> if (dark) {
        Night.copy(
            surface = Color(0xFF0E1918), surfaceRaised = Color(0xFF192524),
            ink = Color(0xFFE2F1EE), inkMuted = Color(0xFFB2C7C3), edge = Color(0xFF3C504E),
            live = Color(0xFF79DBCC), onLive = Color(0xFF003731), info = Color(0xFFA7C9F6)
        )
    } else {
        Day.copy(
            surface = Color(0xFFF0F7F5), surfaceRaised = Color(0xFFFAFFFD),
            ink = Color(0xFF10211E), inkMuted = Color(0xFF475E59), edge = Color(0xFFC8DAD6),
            live = Color(0xFF00685F), onLive = Color.White, info = Color(0xFF315F92)
        )
    }
    ThemePalette.IRIS -> if (dark) {
        Night.copy(
            surface = Color(0xFF16131E), surfaceRaised = Color(0xFF24202F),
            ink = Color(0xFFECE6F8), inkMuted = Color(0xFFC5BCD5), edge = Color(0xFF4C455C),
            live = Color(0xFFCBB5FF), onLive = Color(0xFF351965), info = Color(0xFFFFB0CC)
        )
    } else {
        Day.copy(
            surface = Color(0xFFF6F3FC), surfaceRaised = Color(0xFFFFFBFF),
            ink = Color(0xFF211A2D), inkMuted = Color(0xFF5C536C), edge = Color(0xFFDCD3E9),
            live = Color(0xFF6842A5), onLive = Color.White, info = Color(0xFF90365D)
        )
    }
}

private fun KikuColors.scheme(): ColorScheme {
    val base = if (isDark) darkColorScheme() else lightColorScheme()
    fun tint(alpha: Float) = live.copy(alpha = alpha).compositeOver(surfaceRaised)
    return base.copy(
        primary = live, onPrimary = onLive, primaryContainer = tint(0.17f), onPrimaryContainer = ink,
        secondary = info, onSecondary = onLive, secondaryContainer = tint(0.12f), onSecondaryContainer = ink,
        tertiary = info, onTertiary = onLive,
        tertiaryContainer = info.copy(alpha = 0.14f).compositeOver(surfaceRaised), onTertiaryContainer = ink,
        background = surface, onBackground = ink, surface = surface, onSurface = ink,
        surfaceVariant = tint(0.07f), onSurfaceVariant = inkMuted, surfaceTint = live,
        surfaceContainerLowest = if (isDark) surface else surfaceRaised,
        surfaceContainerLow = surfaceRaised, surfaceContainer = tint(0.05f),
        surfaceContainerHigh = tint(0.08f), surfaceContainerHighest = tint(0.11f),
        outline = inkMuted, outlineVariant = edge, error = error,
        inverseSurface = ink, inverseOnSurface = surface, inversePrimary = onLive
    )
}

private fun ColorScheme.dynamicTokens(dark: Boolean) = (if (dark) Night else Day).copy(
    surface = surface, surfaceRaised = if (dark) surfaceContainer else surfaceContainerLowest,
    ink = onSurface, inkMuted = onSurfaceVariant, live = primary, onLive = onPrimary,
    info = tertiary, edge = outlineVariant, error = error
)

@Composable
internal fun dynamicScheme(dark: Boolean): ColorScheme {
    val context = LocalContext.current
    return remember(context, LocalConfiguration.current, dark) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    }
}

@Composable
fun KikuTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val appearance = rememberAppearance()
    val useDark = appearance.value.mode.isDark(systemDark = dark)
    val choice = appearance.value.palette
    val dynamic = if (choice == ThemePalette.DYNAMIC) dynamicScheme(useDark) else null
    val colors = remember(choice, useDark, dynamic) {
        dynamic?.dynamicTokens(useDark) ?: fixedColors(choice, useDark)
    }
    val scheme = dynamic ?: remember(colors) { colors.scheme() }
    SystemBarContrast(useDark)
    CompositionLocalProvider(
        LocalAppearance provides appearance,
        LocalContentColor provides colors.ink,
        LocalKikuColors provides colors,
        LocalReduceMotion provides rememberReduceMotion()
    ) {
        MaterialTheme(colorScheme = scheme, typography = ReadingType, content = content)
    }
}

/** Consistent titles and secondary lines on a phone. Keep Android’s user-selected font scaling. */
private val ReadingType = Typography().run {
    copy(
        headlineSmall = headlineSmall.copy(fontSize = 20.sp, lineHeight = 26.sp),
        titleLarge = titleLarge.copy(fontSize = 18.sp, lineHeight = 24.sp),
        titleMedium = titleMedium.copy(fontSize = 15.sp, lineHeight = 21.sp),
        bodyLarge = bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp),
        bodyMedium = bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp)
    )
}

/** Edge-to-edge icons otherwise keep the OS mode even when the reader selects a different one. */
@Composable
private fun SystemBarContrast(dark: Boolean) {
    val window = LocalActivity.current?.window ?: return
    val view = LocalView.current
    if (!view.isInEditMode) SideEffect {
        val bars = WindowCompat.getInsetsController(window, view)
        bars.isAppearanceLightStatusBars = !dark
        bars.isAppearanceLightNavigationBars = !dark
    }
}
