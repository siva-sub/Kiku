package com.kiku.pipeline.asr

import com.kiku.core.SlotStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class SpeechRoute { ENGLISH, MANDARIN, REGIONAL }

/**
 * One per stream, run serially on the capture inference worker. PCM lives for one VAD span (max 12 s).
 * A confirmed switch replays that span to a code-switch-capable recognizer, rather than splicing two
 * partial strings at an invented word boundary. Only its final result is committed.
 */
class SpecialistAsr private constructor(
    private val models: SpecialistModels, private val buffered: Boolean = false
) : StreamingAsrSlot {
    constructor(openId: () -> SpokenLanguageId, openAsr: (SpeechRoute) -> StreamingAsrSlot) :
        this(SpecialistModels(openId, openAsr))

    override val displayName = "VoxNexus + regional speech"
    override val capabilities = AsrCapabilities(streaming = true, languageDetection = true)
    private val pcm = FloatArray(VadSegmenter.MAX_SEGMENT_SAMPLES)
    private val voice = FloatArray(pcm.size)
    private var size = 0
    private var voiced = 0
    private var nextProbe = FIRST_PROBE
    private var route: SpeechRoute? = null
    private var importRoute: SpeechRoute? = null
    private var challenger: SpeechRoute? = null
    private var hint: SpeechRoute? = null
    private var conflicting = false
    private var unanimous = true
    private var decoder: StreamingAsrSlot? = null
    private var decoding: SpeechRoute? = null
    private var previewFailed = false
    private var earlyWords: String? = null
    private var prepared = false

    override fun status(): SlotStatus = if (prepared) SlotStatus.Ready else
        SlotStatus.Error("Language router is closed", "LID_NOT_PREPARED")

    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        if (!prepared) {
            onStatus("Loading spoken language identification")
            models.acquire()
            prepared = true
        }
        onProgress(1.0)
    }

    /**
     * Run on the meeting setup worker before the first PCM block. Load only selected weights, never a
     * decoder stream: acoustic votes still choose every turn. An empty set keeps all routes lazy.
     */
    suspend fun preload(routes: Set<SpeechRoute>, warn: (String) -> Unit) {
        check(prepared)
        for (target in routes) models.preload(target, warn)
    }

    /** An explicit single-language file import, never inferred from advisory meeting preloads. */
    fun useImportLanguage(language: SpeechRoute) {
        check(prepared && size == 0)
        importRoute = language
    }

    override fun fork(): SpecialistAsr = fork(buffered = false)

    /** Already separated PCM has no draft reader. Vote as usual but open only the winning decoder. */
    internal fun replayFork(): SpecialistAsr = fork(buffered = true)

    private fun fork(buffered: Boolean): SpecialistAsr {
        check(prepared)
        models.acquire()
        return SpecialistAsr(models, buffered).also { it.prepared = true; it.importRoute = importRoute }
    }

    override fun startStream() {
        check(prepared)
        resetStream()
    }

    override fun isEndpoint() = false // Silero owns the sample clock.

    override suspend fun accept(samples: FloatArray): String = accept(samples, samples.size)

    /** Preroll and pauses go to ASR, but never count towards an acoustic vote or voiceprint. */
    internal suspend fun accept(
        samples: FloatArray, voicedTail: Int, preview: Boolean = false, worker: BufferedSpeechWorker? = null
    ): String {
        check(prepared)
        require(voicedTail in 0..samples.size && samples.size <= pcm.size - size)
        samples.copyInto(pcm, size)
        size += samples.size
        samples.copyInto(voice, voiced, samples.size - voicedTail)
        voiced += voicedTail
        if (importRoute != null) {
            route = importRoute
            hint = importRoute.takeUnless { it == SpeechRoute.REGIONAL }
        } else probeLanguage()
        if (buffered) return ""
        val target = route
        // A reader catching up can stop requesting previews mid-turn. Keep the existing regional
        // cache contiguous until a real vote and a ready specialist can replace it.
        if ((preview || decoding == SpeechRoute.REGIONAL) && waitingForSpecialist(target, worker)) {
            return if (models.ready(SpeechRoute.REGIONAL)) preview(samples) else ""
        }
        return if (target != decoding) replay(checkNotNull(target)) else decoder?.accept(samples).orEmpty()
    }

    private fun probeLanguage() {
        while (voiced >= nextProbe) {
            // Neither the regional route nor a veto on specialist refinement can be reversed this turn.
            if (route == SpeechRoute.REGIONAL && conflicting) return
            val window = voice.copyOfRange(maxOf(0, nextProbe - WINDOW), nextProbe)
            vote(models.classify(window))
            nextProbe += STRIDE
        }
    }

    // A warm multilingual hypothesis never counts as a vote. If the vote agrees, reuse its caches.
    private fun waitingForSpecialist(target: SpeechRoute?, worker: BufferedSpeechWorker?): Boolean {
        if (importRoute != null || target == SpeechRoute.REGIONAL || previewFailed) return false
        if (voiced < PREVIEW_START || !models.previewExpected) return false
        if (target == null) return true
        // A completed but failed load falls through to normal on-demand recognition.
        return worker != null && !models.ready(target) && worker.preparing(models, target)
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException") // Normal routing recovers failed previews.
    private suspend fun preview(samples: FloatArray): String = try {
        val text = decoder?.accept(samples) ?: replay(SpeechRoute.REGIONAL)
        // One independent endpoint peek through native lookahead. Its padding never enters live PCM,
        // language votes, speaker evidence or the final decoder. Preserve it only until a real partial.
        if (text.isNotBlank()) earlyWords = ""
        if (earlyWords == null && voiced < FIRST_PROBE) {
            earlyWords = decodeAs(SpeechRoute.REGIONAL, pcm.copyOf(size)).trim()
                .takeIf { it.any(Char::isLetterOrDigit) }.orEmpty()
        }
        text.ifBlank { earlyWords.orEmpty() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        previewFailed = true
        decoder?.close()
        decoder = null
        decoding = null
        ""
    }

    private fun vote(vote: LanguageVote?) {
        val specialist = vote?.specialist
        // A weak dissent need not switch the live decoder, but rules out a monolingual final.
        if (specialist == null || hint != null && hint != specialist) unanimous = false
        if (vote == null || (specialist == null && vote.confident)) conflicting = true
        if (specialist != null) {
            if (hint != null && hint != specialist) conflicting = true
            hint = specialist
        }
        val candidate = specialist?.takeIf { vote.confident } ?: SpeechRoute.REGIONAL
        when {
            route == null -> route = candidate
            route == candidate || route == SpeechRoute.REGIONAL -> challenger = null
            candidate == challenger -> {
                conflicting = true // A confirmed switch must stay multilingual, even on same-code weak votes.
                route = SpeechRoute.REGIONAL
            }
            else -> challenger = candidate
        }
    }

    private suspend fun replay(target: SpeechRoute): String {
        decoder?.close()
        decoder = null
        val active = models.decoder(target)
        decoder = active
        decoding = target
        active.startStream()
        if (!buffered) return active.accept(pcm.copyOf(size))
        // The native accept call holds a lock shared with live drafts. Release it between VAD blocks
        // rather than monopolizing recognition for an entire buffered turn (up to twelve seconds).
        acceptInBlocks(active, pcm, size)
        return ""
    }

    private suspend fun acceptInBlocks(active: StreamingAsrSlot, samples: FloatArray, count: Int) {
        var offset = 0
        while (offset < count) {
            currentCoroutineContext().ensureActive()
            val end = minOf(offset + VadSegmenter.CHUNK_SAMPLES, count)
            active.accept(samples.copyOfRange(offset, end))
            offset = end
        }
    }

    internal fun voicedAudio() = voice.copyOf(voiced)

    internal fun replayAudio(span: SpeechSpan): FloatArray {
        require(span.sampleCount in 1..size)
        // Exclude silence after the VAD boundary, never the real preroll or internal pauses.
        return pcm.copyOf(span.sampleCount)
    }

    /** The verifier may be processing the previous turn while this instance is already live. */
    internal suspend fun decodeAs(target: SpeechRoute, audio: FloatArray): String {
        val fork = models.decoder(target)
        return try {
            fork.startStream()
            acceptInBlocks(fork, audio, audio.size)
            fork.finishSegment()
        } finally {
            fork.close()
        }
    }

    override suspend fun finishSegment(): String = finishRouted().text

    internal suspend fun finishRouted(): RoutedFinal {
        check(prepared)
        if (size == 0) return RoutedFinal(SpeechRoute.REGIONAL, "", null)
        return try {
            // A switch near stop might never reach the next scheduled vote. Require at least half
            // a stride of fresh *voiced* material, not just silence or a repeat of the last window.
            if (route != SpeechRoute.REGIONAL && challenger != null && voiced >= nextProbe - STRIDE / 2) {
                vote(models.classify(voice.copyOfRange(voiced - WINDOW, voiced)))
            }
            if (route == null) route = SpeechRoute.REGIONAL
            // A late vote or a still-loading specialist must supersede the preview before commit.
            if (decoding != route) replay(checkNotNull(route))
            val verify = hint.takeIf { route == SpeechRoute.REGIONAL && !conflicting }
            val language = hint.takeIf { unanimous && !conflicting && challenger == null }
            val active = checkNotNull(decoder)
            RoutedFinal(checkNotNull(route), active.finishSegment(), verify,
                englishOnly = language == SpeechRoute.ENGLISH, pieces = active.finalPieces(),
                mandarinOnly = language == SpeechRoute.MANDARIN)
        } finally {
            resetStream()
        }
    }

    override fun resetStream() {
        decoder?.close()
        decoder = null
        decoding = null
        previewFailed = false
        earlyWords = null
        size = 0
        voiced = 0
        route = null
        challenger = null
        hint = null
        conflicting = false
        unanimous = true
        nextProbe = FIRST_PROBE
    }

    override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions): String {
        startStream()
        val result = mutableListOf<String>()
        var offset = 0
        while (offset < samples.size) {
            val count = minOf(pcm.size, samples.size - offset)
            accept(samples.copyOfRange(offset, offset + count))
            result += finishSegment()
            offset += count
        }
        return result.filter { it.isNotBlank() }.joinToString(" ")
    }

    override fun close() {
        if (!prepared) return
        prepared = false
        try { resetStream() } finally { models.release() }
    }

    private companion object {
        const val PREVIEW_START = 2 * VadSegmenter.CHUNK_SAMPLES
        // 1.5 s onset; re-evaluate every voiced second. Conservative top-two margin (not calibrated).
        const val FIRST_PROBE = 24_000
        const val STRIDE = 16_000
        const val WINDOW = 32_000
    }
}
