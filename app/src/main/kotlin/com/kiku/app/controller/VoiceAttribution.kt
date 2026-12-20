package com.kiku.app.controller

import com.kiku.core.SlotName
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.pipeline.asr.AsrAudioRouting
import com.kiku.pipeline.asr.LiveSegment
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.speaker.Identification
import com.kiku.pipeline.speaker.KnownSpeaker
import com.kiku.pipeline.speaker.LiveOwnerMatching
import com.kiku.pipeline.speaker.OwnerMatch
import com.kiku.pipeline.speaker.RoutedVoices
import com.kiku.pipeline.speaker.SpeakerCluster
import com.kiku.pipeline.speaker.SpeakerEvidence
import com.kiku.pipeline.speaker.SpeakerIdentifier
import kotlinx.coroutines.CancellationException

internal data class LiveOwnerDecision(val match: OwnerMatch, val profileId: SpeakerId?)

/** In-process voice matching only. The caller's model worker owns this model and its complete file lease. */
internal class VoiceAttribution(
    private val matcher: SpeakerIdentifier?,
    private val lease: ModelPackLease?,
    private val offers: VoiceOffers? = null,
    private val profiles: () -> List<KnownSpeaker>
) : AutoCloseable {
    private val known: List<KnownSpeaker>
        get() = profiles().filter { it.print.modelId == matcher?.modelId }
    private val tracks = RoutedVoices(matcher?.modelId.orEmpty())
    val ownerEnrolled: Boolean get() = known.count { it.profile.isOwner } == 1

    /** Owner evidence is needed by the echo filter. Only a retained line may commit a track vote. */
    class Routed(val owner: LiveOwnerDecision? = null, decide: () -> RoutedVoices.Decision) {
        val decision by lazy(LazyThreadSafetyMode.NONE, decide)
    }

    /** Null delegates to classic attribution, which may read the original microphone span. */
    suspend fun routed(segment: LiveSegment): Routed? {
        if (segment.unresolvedOverlap) return Routed { RoutedVoices.Decision(SpeakerLabel.Overlap) }
        if (segment.voiceMatchingBlocked || segment.span.boundaryOrigin != AsrAudioRouting.VAD_GATED) {
            return Routed { fallback(segment) }
        }
        val audio = segment.voicedAudio
        if (segment.needsClassicAttribution()) return null
        val span = segment.span
        if (matcher == null || audio == null || segment.text.isBlank()) {
            return Routed { fallback(segment) }
        }
        // Compute only once; owner and gallery decisions must see the same isolated source and profiles.
        val expected = if (segment.anonymousPrimary) audio.size else span.voicedSamples
        val embedding = isolatedEmbedding(matcher, audio, expected) ?: return Routed { fallback(segment) }
        if (segment.anonymousPrimary) return Routed {
            // The transcript can include a brief interruption. Only the clean excerpts may link
            // anonymous turns; the original time range must never become a gallery sample.
            tracks.anonymousExcerpt(span.stream, embedding, audio.size / 16L, span.startMs, span.endMs)
        }
        val current = known
        val owner = if (span.stream == Stream.ME) {
            LiveOwnerDecision(LiveOwnerMatching.match(embedding, current),
                current.singleOrNull { it.profile.isOwner }?.person)
        } else null
        val speechMs = audio.size / 16L
        return Routed(owner) {
            val result = tracks.route(span.id, span.stream, embedding, speechMs, span.startMs, span.endMs, current)
            updateOffers(result, segment, matcher.modelId, embedding, speechMs)
            result
        }
    }

    private fun updateOffers(
        result: RoutedVoices.Decision, segment: LiveSegment, modelId: String, embedding: FloatArray, speechMs: Long
    ) {
        val label = result.label
        if (label !is SpeakerLabel.Local && label !is SpeakerLabel.Remote) return
        if (!result.offerEligible) offers?.discard(label)
        else if (segment.sourceIndex == null) {
            offers?.observe(label, modelId, embedding, segment.span.startMs, segment.span.endMs, speechMs)
        }
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException") // A bad optional embedding cannot cost ASR text.
    private suspend fun isolatedEmbedding(
        active: SpeakerIdentifier, audio: FloatArray, voicedSamples: Int
    ): FloatArray? {
        if (audio.size < MIN_VOICE_SAMPLES || audio.size != voicedSamples || !EnrolmentQuality.clean(audio)) return null
        return try {
            active.embed(audio)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun LiveSegment.needsClassicAttribution() =
        voicedAudio == null && sourceIndex == null && !anonymousPrimary

    private fun fallback(segment: LiveSegment): RoutedVoices.Decision {
        // Keep distinct labels for full separated lanes barred from biometric use. Short replies and
        // failed embeddings provide no stable identity, and separator indices may swap at every turn.
        val lane = segment.voiceMatchingBlocked && segment.sourceIndex != null && segment.text.isNotBlank() &&
            segment.span.voicedSamples >= MIN_VOICE_SAMPLES
        return RoutedVoices.Decision(if (lane) tracks.anonymous(segment.span.stream) else SpeakerLabel.Unknown)
    }

    fun discard(id: String) = tracks.discard(id)

    suspend fun owner(samples: FloatArray): LiveOwnerDecision {
        val gallery = known
        val selected = gallery.singleOrNull { it.profile.isOwner }?.person
        val uncertain = LiveOwnerDecision(OwnerMatch.Uncertain(0.0), selected)
        val active = matcher ?: return uncertain
        if (gallery.none { it.profile.isOwner } || samples.size < MIN_VOICE_SAMPLES) return uncertain
        val embedding = active.embed(samples)
        val current = known
        // The decision carries its identity: a subsequent switch cannot reuse an old owner score.
        return LiveOwnerDecision(LiveOwnerMatching.match(embedding, current),
            current.singleOrNull { it.profile.isOwner }?.person)
    }

    suspend fun identify(label: SpeakerLabel, segments: List<FloatArray>): SpeakerLabel {
        val active = matcher ?: return label
        if (segments.size < 2 || known.isEmpty()) return label
        val embeddings = segments.map { active.embed(it) }
        val mean = FloatArray(embeddings.first().size) { dimension ->
            embeddings.sumOf { it[dimension].toDouble() }.toFloat() / embeddings.size
        }
        val cluster = SpeakerCluster(label.storageKey, mean, segments.sumOf { it.size * 1000L / 16000 }, segments.size)
        return when (val result = active.identify(listOf(cluster), known).single()) {
            is Identification.Matched -> {
                // A name needs enough evidence; a plausible short cluster says "maybe" so the reader can
                // confirm it, instead of silently writing a name or dropping the hint entirely.
                when (SpeakerEvidence.confidence(cluster.speechMs, cluster.segmentCount)) {
                    SpeakerEvidence.Confidence.NAMING -> SpeakerLabel.Named(result.person, result.name)
                    SpeakerEvidence.Confidence.ASKING -> SpeakerLabel.Maybe(result.person, result.name)
                    SpeakerEvidence.Confidence.INSUFFICIENT -> label
                }
            }
            is Identification.Ambiguous -> {
                val top = result.candidates.firstOrNull()
                if (top != null && cluster.speechMs >= SpeakerEvidence.ASKING_MS) {
                    SpeakerLabel.Maybe(top.person, top.name)
                } else {
                    label
                }
            }
            else -> label
        }
    }

    override fun close() { matcher?.close(); lease?.close() }

    companion object {
        private const val MIN_VOICE_SAMPLES = 24_000

        @Suppress("TooGenericExceptionCaught") // a native load failure is rethrown unchanged after cleanup
        suspend fun open(env: AppEnvironment, trackAnonymous: Boolean = false): VoiceAttribution {
            val all = env.voices.all()
            if (all.isEmpty() && !trackAnonymous) return VoiceAttribution(null, null) { env.voices.all() }
            val pack = env.selectedPack(SlotName.SPEAKER_EMBEDDING)
                ?: return VoiceAttribution(null, null) { env.voices.all() }
            val lease = env.models.lease(pack.id) ?: return VoiceAttribution(null, null) { env.voices.all() }
            return try {
                val model = SpeakerMatchers.open(env, pack, lease)
                // An old owner print is never used against a different embedding space.
                VoiceAttribution(model, lease, env.voiceOffers) { env.voices.all() }
            } catch (failure: Exception) {
                lease.close()
                throw failure
            }
        }
    }
}
