package com.kiku.app.overlay

import android.content.Context

/**
 * The bubble's position never leaves the process. Values are normalised fractions, so no display size or
 * absolute coordinate is stored; a corrupt or absent pair falls back to the documented right-edge anchor.
 */
class SharedPreferencesOverlayPositionStore(context: Context) : OverlayPositionStore {
    private val preferences = context.applicationContext
        .getSharedPreferences("kiku.live-surface", Context.MODE_PRIVATE)

    override fun load(): OverlayPosition {
        val x = preferences.getFloat(KEY_X, OverlayPosition.Default.xFraction)
        val y = preferences.getFloat(KEY_Y, OverlayPosition.Default.yFraction)
        return runCatching { OverlayPosition(x, y) }.getOrDefault(OverlayPosition.Default)
    }

    override fun save(position: OverlayPosition) {
        preferences.edit()
            .putFloat(KEY_X, position.xFraction)
            .putFloat(KEY_Y, position.yFraction)
            .apply()
    }

    private companion object {
        const val KEY_X = "bubble-x"
        const val KEY_Y = "bubble-y"
    }
}
