package com.kiku.app.overlay

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OverlayPositionStoreTest {
    @Test
    fun aNormalisedAnchorReloadsAndCorruptValuesFallBack() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SharedPreferencesOverlayPositionStore(context)
        store.save(OverlayPosition(0.25f, 0.75f))

        val reloaded = SharedPreferencesOverlayPositionStore(context).load()
        assertEquals(0.25f, reloaded.xFraction, 0f)
        assertEquals(0.75f, reloaded.yFraction, 0f)

        context.getSharedPreferences("kiku.live-surface", Context.MODE_PRIVATE)
            .edit()
            .putFloat("bubble-x", Float.NaN)
            .putFloat("bubble-y", 2f)
            .commit()
        assertEquals(OverlayPosition.Default, store.load())
    }
}
