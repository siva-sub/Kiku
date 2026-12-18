package com.kiku.pipeline.asr

import kotlinx.coroutines.CancellationException

/** Sample offsets are local to the retained VAD span, not the session. */
sealed interface SpeechActivity {
    data object Single : SpeechActivity
    data object Simultaneous : SpeechActivity
    data class Handoff(val boundary: Int) : SpeechActivity
}

/**
 * A detector or separator may report after the last phoneme. Replay the buffered turn on two new
 * stream contexts. Neither the mixed hypothesis nor a lone successful track is committed first.
 * Source indices are local to this span: SepFormer can swap the two outputs on every invocation.
 */
class OverlapReplay(
    private val detect: (FloatArray) -> SpeechActivity,
    private val separate: (FloatArray) -> List<FloatArray>,
    private val voice: () -> VadChunkClassifier,
    private val warn: (String) -> Unit = {},
    private val release: () -> Unit = {},
    private val fastSeparate: ((FloatArray) -> List<FloatArray>)? = null,
    private val diarizen: ((FloatArray) -> IntArray)? = null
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
            val detected = detect(audio)
            if (detected == SpeechActivity.Single) {
                val single = verifier?.retry(mixed, audio, final, slot)
                    ?: regionalFinals?.takeIf { final.route == SpeechRoute.REGIONAL }?.retry(mixed, audio)
                    ?: mixed
                return listOf(single)
            }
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
        val timing = plan?.activity
        val clean = plan?.primary(audio)
        if (clean != null && mixed.text.isNotBlank()) {
            val original = mixed.copy(voicedAudio = clean, anonymousPrimary = true)
            // An excerpt can link the primary anonymously, but cannot replace the interrupted transcript.
            if (timing != SpeechActivity.Single) return listOf(original)
            return listOf(verifier?.retry(original, audio, final, slot) ?: original)
        }
        if (timing == SpeechActivity.Simultaneous && final.pieces != null) {
            plan.recover(mixed, audio, final.pieces)?.let { return it }
        }
        // A positive collision vetoes a rough handoff. An unsupported solo estimate cannot clear it.
        val activity = timing?.takeUnless { it == SpeechActivity.Single } ?: detected
        val turns = if (activity is SpeechActivity.Handoff) {
            handoff(mixed.span, activity.boundary, audio, slot, verifier)
        } else split(mixed.span, audio, slot, verifier, progress)
        if (turns.size != 2 || turns.any { it.isEmpty() }) return null
        return turns.flatten().sortedBy { it.span.startSample }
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
        progress: (SpeechStage) -> Unit
    ): List<List<LiveSegment>> {
        progress(SpeechStage.SEPARATING)
        if (fastSeparate != null) {
            try {
                val quick = tracks(fastSeparate(audio), span, audio.size, slot, verifier)
                if (quick.size == 2 && quick.all { it.isNotEmpty() }) return quick
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                warn("Fast separation unavailable (${failure.javaClass.simpleName}); retrying with SepFormer")
            }
        }
        if (fastSeparate != null) progress(SpeechStage.RETRYING)
        // Never feed the partial fast output to the fallback, and never commit it ahead of the retry.
        return tracks(separate(audio), span, audio.size, slot, verifier)
    }

    private suspend fun tracks(
        sources: List<FloatArray>, span: SpeechSpan, size: Int, slot: SpecialistAsr, verifier: SelectiveVerifier?
    ): List<List<LiveSegment>> {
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
        val fork = slot.fork()
        try {
            val pass = LivePass(
                "${original.id}/source-$index", original.stream, fork, voice(),
                minSpeechSamples = 8_000, silenceTimeoutMs = 750, verifier = verifier
            )
            pass.begin()
            val turns = pass.accept(samples, original.startSample + (offset ?: 0)) + pass.finish()
            return turns.filter { it.text.isNotBlank() }.map { it.copy(sourceIndex = index.takeIf { offset == null }) }
        } finally {
            fork.close()
        }
    }
}
