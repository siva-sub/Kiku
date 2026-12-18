package com.kiku.ml.litertlm

import android.content.Context
import com.kiku.ml.optional.OptionalEngine
import java.io.File

/** Reflection entry point for the opt-in LiteRT-LM runtime; absent from builds without -Pkiku.litertlm=true. */
object LiteRtLmFactory {
    @JvmStatic
    fun create(context: Context, id: String, directory: String?): OptionalEngine? {
        if (id != "lfm3-litertlm" || directory == null) return null
        val candidate = File(directory)
        val model = when {
            candidate.isFile -> candidate
            else -> candidate.listFiles()
                ?.firstOrNull { it.isFile && it.name.endsWith(".litertlm") }
                ?: candidate.listFiles()?.singleOrNull { it.isFile }
        } ?: return null
        return LiteRtLmTextGenerator(model, cacheDir = context.cacheDir)
    }
}
