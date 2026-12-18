package com.kiku.ml.optional

import android.content.Context
import com.kiku.pipeline.asr.AsrSlot
import com.kiku.pipeline.diarize.DiarizationSlot
import com.kiku.pipeline.speaker.SpeakerIdentifier
import com.kiku.pipeline.text.TextGenerator

/**
 * A model SDK that Kiku compiles only when asked for (currently the Desert Ant SDKs with
 * `-Pkiku.desertant=true`), reached without a hard dependency from the app module.
 *
 * The factory class is loaded by name, so the default build compiles without the SDK and the app can still
 * offer the engine when it is present. Downloads are asynchronous and report a coarse fraction: neither SDK
 * exposes real progress in its Kotlin API, and a fake smooth bar would be a lie.
 */
interface OptionalEngine {
    /** Stable id: `voz` or `who`. */
    val id: String

    fun isDownloaded(): Boolean

    /** Start the SDK's download. [onFinished] receives null on success; callbacks run off the main thread. */
    fun download(onProgress: (Double) -> Unit, onFinished: (Throwable?) -> Unit)

    /** The asr/diarization view of this engine, or null when this engine is not that kind. */
    fun asrSlot(): AsrSlot? = null

    fun diarizationSlot(): DiarizationSlot? = null

    /** The speaker-embedding view of this engine, or null when this engine is not one. */
    fun speakerIdentifier(): SpeakerIdentifier? = null

    /** The text-generation view of this engine, or null when this engine is not one. */
    fun textGenerator(): TextGenerator? = null

    fun close()
}

/** Reflection boundary: one class name, no compile-time SDK reference. */
object OptionalEngines {

    private val FACTORIES = listOf(
        "com.kiku.ml.desertant.DesertAntFactory",
        "com.kiku.ml.futo.FutoFactory",
        "com.kiku.ml.litertlm.LiteRtLmFactory"
    )

    /** True when the build included at least one optional engine. */
    fun available(): Boolean = FACTORIES.any { runCatching { Class.forName(it) }.isSuccess }

    fun create(context: Context, id: String, directory: String? = null): OptionalEngine? =
        FACTORIES.asSequence().mapNotNull { name ->
            runCatching {
                val type = Class.forName(name)
                type.getMethod("create", Context::class.java, String::class.java, String::class.java)
                    .invoke(null, context, id, directory) as? OptionalEngine
            }.getOrNull()
        }.firstOrNull()
}
