package com.kiku.ml.desertant

import android.content.Context
import com.kiku.ml.optional.OptionalEngine

/** Reflection entry point for the optional Desert Ant adapters; see [com.kiku.ml.optional.OptionalEngines]. */
object DesertAntFactory {

    @JvmStatic
    fun create(context: Context, id: String, directory: String?): OptionalEngine? = when (id) {
        "voz" -> VozFinalAsr(context, directory)
        "who" -> WhoDiarizationSlot(context, directory)
        else -> null
    }
}
