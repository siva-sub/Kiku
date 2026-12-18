package com.kiku.ml.desertant

import ai.desertant.voz.Voz
import android.content.Context
import com.kiku.core.SlotStatus
import com.kiku.ml.optional.OptionalEngine
import com.kiku.pipeline.asr.AsrSlot
import com.kiku.pipeline.asr.AsrCapabilities
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.asr.TimedAsrSlot
import com.kiku.pipeline.transcript.TimedTranscription
import com.kiku.pipeline.transcript.TimedWord
import kotlin.math.roundToLong
import kotlinx.coroutines.launch

/**
 * Voz (Desert Ant Labs) as the final ASR slot (ADR-0031): one decode over the whole stream, with the model's
 * own word times on an 80 ms grid.
 *
 * Voz is batch-only — there is no streaming API in its Kotlin SDK — so it fills the accuracy pass and never the
 * live one. The model is downloaded by the SDK into its own directory; Kiku never starts a 1.2 GB download on
 * its own, so [prepare] reports [SlotStatus.NeedsDownload] until the reader asks for it in Settings.
 *
 * This adapter is compiled only with `-Pkiku.desertant=true`; the default build has no `ai.desertant` dependency.
 */
class VozFinalAsr(
    context: Context,
    private val directory: String? = null,
    override val displayName: String = "Voz (Desert Ant)"
) : TimedAsrSlot, OptionalEngine {

    override val id: String get() = "voz"

    private val appContext = context.applicationContext

    @Volatile
    private var state: SlotStatus = SlotStatus.Error("Voz has not been prepared", "VOZ_UNPREPARED")

    @Volatile
    private var model: Voz? = null

    override val capabilities: AsrCapabilities = AsrCapabilities(wordTiming = true)

    override fun status(): SlotStatus = state

    override fun isDownloaded(): Boolean = model?.isDownloaded() ?: runCatching {
        Voz(appContext, directory).also { model = it }.isDownloaded()
    }.getOrDefault(false)

    override fun asrSlot(): AsrSlot = this

    override fun download(onProgress: (Double) -> Unit, onFinished: (Throwable?) -> Unit) {
        onProgress(0.0)
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            try {
                val voz = model ?: Voz(appContext, directory).also { model = it }
                voz.download()
                onProgress(1.0)
                onFinished(null)
            } catch (failure: Throwable) {
                onFinished(failure)
            }
        }
    }

    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        onStatus("Checking the Voz model")
        val voz = model ?: Voz(appContext, directory).also { model = it }
        if (voz.isDownloaded()) {
            state = SlotStatus.Ready
            onProgress(1.0)
        } else {
            state = SlotStatus.NeedsDownload(
                deliverableId = "voz",
                prompt = "Download the Voz model (about 1.2 GB) in Settings - Models"
            )
            onProgress(0.0)
        }
    }

    override suspend fun transcribeTimed(
        samples: FloatArray,
        options: AsrOptions
    ): TimedTranscription {
        if (samples.isEmpty()) return TimedTranscription("", emptyList())
        val voz = model ?: Voz(appContext, directory).also { model = it }
        check(voz.isDownloaded()) { "the Voz model is not downloaded" }
        val result = voz.transcribe(samples, SAMPLE_RATE)
        val words = result.words.mapNotNull { word ->
            val start = (word.start * 1000.0).roundToLong()
            val end = maxOf(start, (word.end * 1000.0).roundToLong())
            if (word.text.isBlank()) null else TimedWord(word.text, start, end)
        }
        return TimedTranscription(text = result.text, words = words)
    }

    override suspend fun transcribe(
        samples: FloatArray,
        previousContext: String?,
        options: AsrOptions
    ): String = transcribeTimed(samples, options).text

    override fun close() {
        model?.close()
        model = null
        state = SlotStatus.Error("Voz is closed", "VOZ_CLOSED")
    }

    private companion object {
        const val SAMPLE_RATE = 16_000.0
    }
}
