package com.kiku.app.controller

import android.content.Context
import com.kiku.ml.optional.OptionalEngine
import com.kiku.ml.optional.OptionalEngines

/** One row of the settings list for a build-time optional engine (currently Desert Ant Voz and Who). */
data class OptionalEngineRow(
    val id: String,
    val label: String,
    val available: Boolean,
    val downloaded: Boolean,
    val enabled: Boolean,
    val busy: Boolean = false,
    val detail: String = ""
)

/**
 * The optional engines the build was compiled with, their download state and the reader's choice.
 *
 * The flag `-Pkiku.desertant=true` compiles the adapters; this class reaches them through
 * [OptionalEngines] (a class-name boundary), so the default build has no reference to the SDK at all.
 * The choice is a preference, not a model-pack selection: the SDK owns its download, and Kiku only asks it to.
 */
internal class OptionalEngineSelection(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val cache = linkedMapOf<String, OptionalEngine>()

    fun rows(busy: String? = null): List<OptionalEngineRow> = ids().map { id ->
        OptionalEngineRow(
            id = id,
            label = label(id),
            available = OptionalEngines.available(),
            downloaded = isDownloaded(id),
            enabled = enabled(id),
            busy = busy == id,
            detail = if (OptionalEngines.available()) "" else "not included in this build"
        )
    }

    fun ids(): List<String> = listOf("voz", "who")

    fun label(id: String): String = when (id) {
        "voz" -> "Voz — final speech recognition (Desert Ant)"
        "who" -> "Who — speaker diarization (Desert Ant)"
        else -> id
    }

    fun enabled(id: String): Boolean = prefs.getBoolean("enabled.$id", false)

    fun setEnabled(id: String, enabled: Boolean) {
        prefs.edit().putBoolean("enabled.$id", enabled).apply()
    }

    /** True only when the engine is compiled in, selected, and its weights are on the device. */
    fun usable(id: String): Boolean = enabled(id) && isDownloaded(id)

    fun isDownloaded(id: String): Boolean {
        if (!OptionalEngines.available()) return false
        val engine = engine(id) ?: return false
        return runCatching { engine.isDownloaded() }.getOrDefault(false)
    }

    fun engine(id: String): OptionalEngine? {
        cache[id]?.let { return it }
        return OptionalEngines.create(appContext, id)?.also { cache[id] = it }
    }

    fun download(id: String, onProgress: (Double) -> Unit, onFinished: (Throwable?) -> Unit) {
        val engine = engine(id) ?: run {
            onFinished(IllegalStateException("this build does not include $id"))
            return
        }
        engine.download(onProgress) { failure ->
            onFinished(failure)
        }
    }

    fun close() {
        cache.values.forEach { runCatching { it.close() } }
        cache.clear()
    }

    private companion object {
        const val PREFS = "kiku.optional-engines"
    }
}
