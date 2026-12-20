package com.kiku.pipeline.asr

import kotlinx.coroutines.CancellationException

/** Only the winner and margin matter. A score can be a log probability or a logit. */
internal data class LanguageVote(val code: String, val gap: Double) {
    val confident get() = gap >= 2.9
    val specialist get() = when (code) {
        "en" -> SpeechRoute.ENGLISH
        "zh" -> SpeechRoute.MANDARIN
        else -> null
    }

    companion object {
        fun from(scores: Map<String, Double>): LanguageVote? {
            if (scores.size < 2 || scores.values.any { !it.isFinite() }) return null
            val best = scores.maxBy { it.value }
            val next = scores.filterKeys { it != best.key }.values.max()
            return LanguageVote(best.key, best.value - next)
        }
    }
}

/** Owned by one serialized replay worker. No model load or native call for ineligible turns. */
class SelectiveVerifier(
    open: (() -> SpokenLanguageId)?,
    private val warn: (String) -> Unit,
    openEnglish: (() -> AsrSlot)? = null,
    openMandarin: (() -> AsrSlot)? = null
) : AutoCloseable {
    // Before Mandarin was optional, a trailing factory lambda always meant English.
    constructor(open: () -> SpokenLanguageId, warn: (String) -> Unit, openEnglish: () -> AsrSlot) :
        this(open, warn, openEnglish, null)

    private val model = open?.let { lazy(it) }
    private val english = openEnglish?.let { SpecialistFinals("English", "Kroko XL", it, warn) }
    private val mandarin = openMandarin?.let { SpecialistFinals("Mandarin", "SenseVoice", it, warn) }
    private var disabled = false

    @Suppress("TooGenericExceptionCaught") // Optional loader and decoder failures must not erase speech.
    internal suspend fun retry(
        live: LiveSegment, pcm: FloatArray, final: RoutedFinal, slot: SpecialistAsr
    ): LiveSegment? {
        // A direct specialist turn already has a Vox fallback; do not open AmberNet or fork Vox again.
        if (final.route != SpeechRoute.REGIONAL) {
            return refinement(final.route, final)?.decode(live, pcm)
        }
        val hint = final.hint
        val voice = live.voicedAudio ?: return null
        if (model == null || disabled || hint == null || voice.size < 24_000) return null
        return try {
            val speech = if (voice.size > 64_000) voice.copyOf(64_000) else voice
            val vote = LanguageVote.from(model.value.scores(speech)) ?: return null
            if (!vote.confident || vote.specialist != hint) return null
            refinement(hint, final)?.decode(live, pcm)
                ?: live.corrected(slot.decodeAs(hint, pcm), hint.decoderName)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            disabled = true
            warn("Language verification unavailable (${failure.javaClass.simpleName}); keeping regional recognition")
            null
        }
    }

    private fun refinement(route: SpeechRoute, final: RoutedFinal): SpecialistFinals? = when (route) {
        SpeechRoute.ENGLISH -> english.takeIf { final.englishOnly }
        SpeechRoute.MANDARIN -> mandarin.takeIf { final.mandarinOnly }
        SpeechRoute.REGIONAL -> null
    }

    override fun close() {
        disabled = true
        try { mandarin.use { english?.close() } } finally { if (model?.isInitialized() == true) model.value.close() }
    }
}

/** Single meeting, both streams. Only the serialized replay worker calls this with a bounded VAD span. */
private class SpecialistFinals(
    private val language: String, private val decoderName: String,
    private val open: () -> AsrSlot, private val warn: (String) -> Unit
) : AutoCloseable {
    private var active: AsrSlot? = null
    private var disabled = false

    @Suppress("TooGenericExceptionCaught") // Loader and decode failures disable only this optional correction.
    suspend fun decode(live: LiveSegment, pcm: FloatArray): LiveSegment? {
        if (disabled) return null
        return try {
            val slot = active ?: open().also {
                active = it
                it.prepare({}, {})
            }
            live.corrected(slot.transcribe(pcm, null), decoderName)
        } catch (cancelled: CancellationException) {
            // A cancelled prepare may have allocated a native graph without finishing initialization.
            runCatching { close() }
            throw cancelled
        } catch (failure: Exception) {
            // Release a broken model now, not at meeting end; cleanup must not erase live speech.
            runCatching { close() }
            warn("$language refinement unavailable (${failure.javaClass.simpleName}); keeping VoxNexus")
            null
        }
    }

    override fun close() {
        disabled = true
        val slot = active
        active = null
        slot?.close()
    }
}

internal val SpeechRoute.decoderName: String
    get() = when (this) {
        SpeechRoute.ENGLISH -> "VoxNexus English"
        SpeechRoute.MANDARIN -> "VoxNexus Mandarin"
        SpeechRoute.REGIONAL -> "Regional"
    }

internal data class RoutedFinal(
    val route: SpeechRoute, val text: String, val hint: SpeechRoute?, val englishOnly: Boolean = false,
    val pieces: RecognitionPieces? = null, val mandarinOnly: Boolean = false
)
