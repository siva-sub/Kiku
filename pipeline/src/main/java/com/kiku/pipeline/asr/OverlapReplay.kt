package com.kiku.pipeline.asr

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Sample offsets are local to the retained VAD span, not the session. */
sealed interface SpeechActivity {
    data object Single : SpeechActivity
    data object Simultaneous : SpeechActivity
    data class Handoff(val boundary: Int) : SpeechActivity
}

/**
 * A detector or separator may report after the last phoneme. Replay the buffered turn on two new
 * stream contexts. Neither the mixed hypothesis nor a lone successful track is committed first.
 * Source indices are local to this span: each separator can swap outputs on every invocation.
 * [qualitySeparate] is an optional short-overlap pass for transcription only, never identification.
 */
class OverlapReplay(
    private val detect: ((FloatArray) -> SpeechActivity)?,
    private val separate: (FloatArray) -> List<FloatArray>,
    private val voice: () -> VadChunkClassifier,
    private val warn: (String) -> Unit = {},
    private val release: () -> Unit = {},
    private val fastSeparate: ((FloatArray) -> List<FloatArray>)? = null,
    private val diarizen: ((FloatArray) -> IntArray)? = null,
    private val qualitySeparate: ((FloatArray) -> List<FloatArray>)? = null,
    val screenOnly: Boolean = false
) : AutoCloseable {
    override fun close() = release()

    @Suppress("TooGenericExceptionCaught") // Native retries are optional; preserve the first-pass transcript.
    internal suspend fun resolve(
        mixed: LiveSegment,
        audio: FloatArray,
        slot: SpecialistAsr,
        final: RoutedFinal,
        regionalFinals: RegionalFinals? = null,
        progress: (SpeechStage) -> Unit = {}
    ): List<LiveSegment> {
        val fallback = listOf(mixed.copy(voicedAudio = null, unresolvedOverlap = true))
        val verifier = regionalFinals?.verifier
        return try {
            val detected = detect?.invoke(audio) ?: SpeechActivity.Single
            currentCoroutineContext().ensureActive()
            if (detected == SpeechActivity.Single) {
                val single = verifier?.retry(mixed, audio, final, slot)
                    ?: regionalFinals?.takeIf { final.route == SpeechRoute.REGIONAL }?.retry(mixed, audio)
                    ?: mixed
                return listOf(if (detect == null) single.withoutVoiceMatching() else single)
            }
            if (screenOnly) return listOf(mixed.withoutVoiceMatching())
            progress(SpeechStage.CHECKING)
            disputed(detected, mixed, audio, slot, final, verifier, progress) ?: fallback
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            warn("Voice separation unavailable (${failure.javaClass.simpleName}); kept the original speech")
            fallback
        }
    }

    private suspend fun disputed(
        detected: SpeechActivity, mixed: LiveSegment, audio: FloatArray, slot: SpecialistAsr,
        final: RoutedFinal, verifier: SelectiveVerifier?, progress: (SpeechStage) -> Unit
    ): List<LiveSegment>? {
        val plan = refine(audio)
        currentCoroutineContext().ensureActive()
        val timing = plan?.activity
        val clean = plan?.primary(audio)
        if (clean != null && mixed.text.isNotBlank()) {
            val original = mixed.copy(voicedAudio = clean, anonymousPrimary = true)
            if (timing == SpeechActivity.Single) {
                return listOf(verifier?.retry(original, audio, final, slot) ?: original)
            }
            // Solo frames prove only who predominates, not that the other speaker had nothing to say.
            // Try a confirmed compact collision, keeping the guarded excerpt if either track fails.
            if (canRecoverInterruption(plan, audio.size)) {
                val pair = split(mixed.span, audio, slot, verifier, progress, qualitySeparate, shortOnly = true)
                return orderedPair(pair) ?: listOf(original)
            }
            return listOf(original)
        }
        if (timing == SpeechActivity.Simultaneous && final.pieces != null) {
            plan.recover(mixed, audio, final.pieces)?.let { return it }
        }
        // A positive collision vetoes a rough handoff. An unsupported solo estimate cannot clear it.
        val activity = timing?.takeUnless { it == SpeechActivity.Single } ?: detected
        val turns = if (activity is SpeechActivity.Handoff) {
            final.pieces?.handoff(mixed, audio, activity.boundary)?.let { return it }
            handoff(mixed.span, activity.boundary, audio, slot, verifier)
        } else {
            val quality = qualitySeparate?.takeIf { timing != SpeechActivity.Single && audio.size in SHORT_SPAN }
            split(mixed.span, audio, slot, verifier, progress, quality)
        }
        return orderedPair(turns)
    }

    private fun orderedPair(turns: List<List<LiveSegment>>): List<LiveSegment>? {
        if (turns.size != 2 || turns.any { it.isEmpty() }) return null
        return turns.flatten().sortedBy { it.span.startSample }
    }

    private fun canRecoverInterruption(plan: DiariZenTurns, size: Int): Boolean {
        if (fastSeparate == null || size !in SHORT_SPAN) return false
        val both = plan.masks.fold(0, Int::or)
        return both.countOneBits() == 2 && plan.masks.any { it == both }
    }

    @Suppress("TooGenericExceptionCaught") // An optional second opinion must never disable the basic path.
    private fun refine(audio: FloatArray): DiariZenTurns? {
        val analyze = diarizen ?: return null
        if (audio.size !in 24_000..256_000) return null
        return try {
            DiariZenTurns.from(analyze(audio), audio.size)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            warn("Speaker timing unavailable (${failure.javaClass.simpleName}); using basic detection")
            null
        }
    }

    private suspend fun handoff(
        span: SpeechSpan, cut: Int, audio: FloatArray, slot: SpecialistAsr, verifier: SelectiveVerifier?
    ): List<List<LiveSegment>> {
        require(cut in 1 until audio.size)
        return listOf(
            decode(span, slot, audio.copyOf(cut), 0, verifier, offset = 0),
            decode(span, slot, audio.copyOfRange(cut, audio.size), 1, verifier, offset = cut)
        )
    }

    @Suppress("TooGenericExceptionCaught") // An optional native graph or fork can fail without losing the turn.
    private suspend fun split(
        span: SpeechSpan, audio: FloatArray, slot: SpecialistAsr, verifier: SelectiveVerifier?,
        progress: (SpeechStage) -> Unit, quality: ((FloatArray) -> List<FloatArray>)?, shortOnly: Boolean = false
    ): List<List<LiveSegment>> {
        // Every attempt takes the original mixture. Only a pair of complete decodes can win.
        suspend fun attempt(
            name: String, separator: (FloatArray) -> List<FloatArray>
        ): List<List<LiveSegment>>? = try {
            currentCoroutineContext().ensureActive()
            tracks(separator(audio), span, audio.size, slot, verifier).takeIf { it.isNotEmpty() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            warn("$name separation unavailable (${failure.javaClass.simpleName}); retrying the original speech")
            null
        }

        progress(SpeechStage.SEPARATING)
        if (quality != null) {
            val precise = attempt("FLA-SepReformer", quality)
            // The research graph forbids biometric recognition. Keep lane timing but no voiceprint input.
            if (precise != null) return precise.map { lane -> lane.map { it.withoutVoiceMatching() } }
            progress(SpeechStage.RETRYING)
        }
        if (fastSeparate != null && audio.size in SHORT_SPAN) {
            attempt("Fast", fastSeparate)?.let { return it }
            if (shortOnly) return emptyList()
            if (quality == null) progress(SpeechStage.RETRYING)
        }
        currentCoroutineContext().ensureActive()
        return tracks(separate(audio), span, audio.size, slot, verifier)
    }

    private fun LiveSegment.withoutVoiceMatching() = copy(voicedAudio = null, voiceMatchingBlocked = true)

    private suspend fun tracks(
        sources: List<FloatArray>, span: SpeechSpan, size: Int, slot: SpecialistAsr, verifier: SelectiveVerifier?
    ): List<List<LiveSegment>> {
        // Native separation is synchronous: the meeting may have been cancelled while it was running.
        currentCoroutineContext().ensureActive()
        if (sources.size != 2 || sources[0].contentEquals(sources[1])) return emptyList()
        if (sources.any { it.size != size || it.any { x -> !x.isFinite() } }) return emptyList()
        // Both tracks must succeed; avoid opening more decoders for a pair already known to fail.
        return sources.mapIndexed { i, pcm ->
            decode(span, slot, pcm, i, verifier).ifEmpty { return emptyList() }
        }
    }

    private suspend fun decode(
        original: SpeechSpan,
        slot: SpecialistAsr,
        samples: FloatArray,
        index: Int,
        verifier: SelectiveVerifier?,
        offset: Int? = null
    ): List<LiveSegment> {
        val fork = slot.replayFork()
        try {
            // On a separated pair the detector already saw overlap. One voiced VAD block can be an
            // entire reply; handoffs still require the original half-second on each side.
            val minimum = if (offset == null) VadSegmenter.CHUNK_SAMPLES else 8_000
            val pass = LivePass(
                "${original.id}/source-$index", original.stream, fork, voice(),
                minSpeechSamples = minimum, silenceTimeoutMs = 750, verifier = verifier
            )
            pass.begin()
            val turns = pass.accept(samples, original.startSample + (offset ?: 0)) + pass.finish()
            return turns.filter { it.text.isNotBlank() }.map { it.copy(sourceIndex = index.takeIf { offset == null }) }
        } finally {
            fork.close()
        }
    }

    companion object {
        /** A saved voiceprint may match clean speech even when expensive separation is switched off. */
        fun screenOnly(
            detect: (FloatArray) -> SpeechActivity, warn: (String) -> Unit, release: () -> Unit
        ) = OverlapReplay(detect, { error("No separator") }, { error("No split VAD") }, warn, release,
            screenOnly = true)

        /** Keep language corrections, but do not identify an unscreened mixture or load any separator. */
        fun withoutSeparation() = OverlapReplay(null, { emptyList() }, { error("Separation disabled") })

        // Both optional graphs accept 0.5–4 s only (ADR-0033, ml ShortSeparator.SUPPORTED).
        private val SHORT_SPAN = 8_000..64_000
    }
}
