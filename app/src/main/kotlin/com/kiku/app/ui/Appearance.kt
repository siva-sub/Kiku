package com.kiku.app.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext

internal enum class ThemeMode(val title: String) {
    SYSTEM("System"), LIGHT("Light"), DARK("Dark");

    fun isDark(systemDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }
}

internal enum class ThemePalette(val title: String) {
    DYNAMIC("Dynamic"), PAPER("Warm paper"), TIDE("Tide"), IRIS("Iris")
}

internal data class Appearance(val mode: ThemeMode, val palette: ThemePalette) {
    companion object {
        fun restore(mode: String?, palette: String?) = Appearance(
            ThemeMode.entries.firstOrNull { it.name == mode } ?: ThemeMode.SYSTEM,
            ThemePalette.entries.firstOrNull { it.name == palette } ?: ThemePalette.DYNAMIC
        )
    }
}

internal val LocalAppearance = staticCompositionLocalOf<AppearanceState> { error("Missing KikuTheme") }

/** Appearance is UI-local, not part of the meeting store. Apply the new colours before the disk write. */
internal class AppearanceState(private val preferences: SharedPreferences) {
    var value by mutableStateOf(
        Appearance.restore(preferences.getString("mode", null), preferences.getString("palette", null))
    )
        private set

    fun select(appearance: Appearance) {
        value = appearance
        preferences.edit().putString("mode", appearance.mode.name).putString("palette", appearance.palette.name).apply()
    }
}

@Composable
internal fun rememberAppearance(): AppearanceState {
    val context = LocalContext.current.applicationContext
    return remember(context) {
        AppearanceState(context.getSharedPreferences("kiku.appearance", Context.MODE_PRIVATE))
    }
}
