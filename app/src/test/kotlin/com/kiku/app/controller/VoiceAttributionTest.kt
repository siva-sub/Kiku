package com.kiku.app.controller

import com.kiku.core.NameSource
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.SpeakerProfile
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.core.Voiceprint
import com.kiku.pipeline.asr.LiveSegment
import com.kiku.pipeline.asr.SpeechSpan
import com.kiku.pipeline.speaker.KnownSpeaker
import com.kiku.pipeline.speaker.OwnerMatch
import com.kiku.pipeline.speaker.SpeakerCluster
import com.kiku.pipeline.speaker.SpeakerIdentifier
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class VoiceAttributionTest {
    private val offers = VoiceOffers()

    @Test
    fun `short or invalid separated turns do not consume room numbers or supply votes`() = runTest {
        val id = SpeakerId("known")
        val gallery = listOf(KnownSpeaker(SpeakerProfile(id, "Kim", NameSource.TYPED, enrolledSegments = 2,
            createdAtMs = 0), Voiceprint(id, voice, 0.0, 2, "cam", 0)))
        val voices = VoiceAttribution(matcher, null) { gallery }
        val mic = segment(0).let { it.copy(span = it.span.copy(stream = Stream.ME), sourceIndex = 1) }
        val short = mic.copy(span = mic.span.copy(voicedSamples = 8_000),
            voicedAudio = requireNotNull(mic.voicedAudio).copyOf(8_000))
        val invalid = mic.copy(span = mic.span.copy(voicedSamples = 32_000))
        for (turn in listOf(short, invalid, short.copy(voiceMatchingBlocked = true))) {
            val routed = requireNotNull(voices.routed(turn))
            assertEquals(null, routed.owner)
            assertEquals(SpeakerLabel.Unknown, routed.decision.label)
            assertEquals(false, routed.decision.offerEligible)
        }
        assertEquals(0, embeddings)
        val first = requireNotNull(voices.routed(mic)).decision
        assertEquals(SpeakerLabel.Local(1), first.label)
        val next = segment(1).let { it.copy(span = it.span.copy(stream = Stream.ME)) }
        val confirmed = requireNotNull(voices.routed(next)).decision
        assertEquals(SpeakerLabel.Named(id, "Kim"), confirmed.label)
        assertEquals(mapOf("line0" to first.label), confirmed.earlier)
    }

    @Test
    fun `withheld microphone evidence abstains instead of requesting a raw owner match`() = runTest {
        val voices = VoiceAttribution(matcher, null) { error("gallery must not be read") }
        val span = SpeechSpan("mic", Stream.ME, 0L, 48_000L, 48_000)
        val classic = LiveSegment(span, "hello")
        assertEquals(null, voices.routed(classic))
        for (turn in listOf(classic.copy(voiceMatchingBlocked = true), classic.copy(anonymousPrimary = true))) {
            val routed = requireNotNull(voices.routed(turn))
            assertEquals(null, routed.owner)
            assertEquals(SpeakerLabel.Unknown, routed.decision.label)
            assertEquals(false, routed.decision.offerEligible)
        }
        assertEquals(0, embeddings)
    }

    @Test
    fun `only an eligible isolated lane may match an enrolled owner even if blocked PCM is restored`() = runTest {
        val id = SpeakerId("owner")
        val owner = KnownSpeaker(SpeakerProfile(id, "Kim", NameSource.TYPED, enrolledSegments = 2,
            createdAtMs = 0, isOwner = true), Voiceprint(id, voice, 0.0, 2, "cam", 0))
        val voices = VoiceAttribution(matcher, null) { listOf(owner) }
        val input = segment(0)
        val mic = input.copy(span = input.span.copy(stream = Stream.ME), sourceIndex = 0)
        val lane = requireNotNull(voices.routed(mic.copy(voiceMatchingBlocked = true)))
        assertEquals(null, lane.owner)
        assertEquals(SpeakerLabel.Local(1), lane.decision.label)
        assertEquals(false, lane.decision.offerEligible)
        assertEquals(0, embeddings)
        val eligible = requireNotNull(voices.routed(mic))
        assertEquals(OwnerMatch.Owner(1.0), eligible.owner?.match)
        assertEquals(1, embeddings)
    }

    @Test
    fun `dominant voice from interrupted speech never enters identification or enrollment`() = runTest {
        offers.begin("s")
        val voices = VoiceAttribution(matcher, null, offers) { error("gallery must not be read") }
        repeat(3) {
            val mixed = segment(it).copy(anonymousPrimary = true)
            val decision = requireNotNull(voices.routed(mixed)).decision
            assertEquals(SpeakerLabel.Remote(1), decision.label)
            assertEquals(false, decision.offerEligible)
            assertEquals(emptyMap<String, SpeakerLabel>(), decision.earlier)
        }
        assertEquals(3, embeddings)
    }

    private val voice = floatArrayOf(1f, 0f)
    private var embeddings = 0
    private val matcher = object : SpeakerIdentifier {
        override val modelId = "cam"
        override suspend fun embed(samples: FloatArray): FloatArray {
            embeddings++
            return voice
        }
        override suspend fun identify(clusters: List<SpeakerCluster>, known: List<KnownSpeaker>) = error("no batch")
        override fun enrol(person: SpeakerId, segments: List<FloatArray>, modelId: String, nowMs: Long) =
            error("no implicit enrolment")
        override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) = Unit
        override fun close() = Unit
    }

    // Public Sherpa 16 kHz mono PCM fixture, not user audio. The matcher is scripted, not a quality test.
    private fun segment(index: Int): LiveSegment {
        val file = File(System.getenv("KIKU_HF_EVAL"), "en/test_wavs/0.wav")
        assumeTrue(file.isFile)
        val bytes = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        bytes.position(44) // Sherpa test_wavs/0.wav has a standard PCM16 WAV header.
        val audio = FloatArray(48_000) { bytes.short / 32768f }
        val start = index * 64_000L
        val span = SpeechSpan("line$index", Stream.THEM, start, start + 64_000, audio.size)
        return LiveSegment(span, "hello", voicedAudio = audio)
    }

    @Test
    fun `offer only standalone unknown turns using voiced duration and original timing`() = runTest {
        offers.begin("s")
        val voices = VoiceAttribution(matcher, null, offers) { emptyList() }
        val clipped = segment(4).also { requireNotNull(it.voicedAudio).fill(1f, 0, 1000) }
        val segments = listOf(segment(0), segment(1).copy(sourceIndex = 1), segment(2),
            segment(3).copy(unresolvedOverlap = true), clipped, segment(5).copy(text = ""))
        val lines = segments.map { segment ->
            val decision = requireNotNull(voices.routed(segment)).decision
            Utterance(segment.span.id, "s", Stream.THEM, decision.label, segment.text,
                startMs = segment.span.startMs, endMs = segment.span.endMs)
        }
        assertEquals(SpeakerLabel.Overlap, lines[3].speaker)
        assertEquals(SpeakerLabel.Unknown, lines[4].speaker)
        assertEquals(3, embeddings)
        val hint = offers.finish("s", lines).single()
        assertEquals(6000L, hint.speechMs)
        assertEquals(setOf("line0", "line2"), offers.take(hint, lines)?.windows?.keys)
    }

    @Test
    fun `anonymous interruptions neither erase votes nor receive retroactive names`() = runTest {
        val id = SpeakerId("known")
        val gallery = listOf(KnownSpeaker(SpeakerProfile(id, "Kim", NameSource.TYPED, enrolledSegments = 2,
            createdAtMs = 0), Voiceprint(id, voice, 0.0, 2, "cam", 0)))
        val voices = VoiceAttribution(matcher, null, offers) { gallery }
        val initial = requireNotNull(voices.routed(segment(0))).decision
        val interruption = requireNotNull(voices.routed(segment(1).copy(anonymousPrimary = true))).decision
        assertEquals(initial.label, interruption.label)
        val next = requireNotNull(voices.routed(segment(2))).decision
        assertEquals(SpeakerLabel.Named(id, "Kim"), next.label)
        assertEquals(mapOf("line0" to initial.label), next.earlier)
    }

    @Test
    fun `a dropped turn cannot supply a vote and a likely profile never triggers an offer`() = runTest {
        val id = SpeakerId("known")
        val gallery = listOf(KnownSpeaker(SpeakerProfile(id, "Kim", NameSource.TYPED, enrolledSegments = 2,
            createdAtMs = 0), Voiceprint(id, voice, 0.0, 2, "cam", 0)))
        offers.begin("s")
        val voices = VoiceAttribution(matcher, null, offers) { gallery }
        voices.routed(segment(0)) // discarded before committing a speaker decision
        val first = requireNotNull(voices.routed(segment(1))).decision
        val second = requireNotNull(voices.routed(segment(2))).decision
        assertEquals(SpeakerLabel.Remote(1), first.label)
        assertEquals(SpeakerLabel.Named(id, "Kim"), second.label)
        assertEquals(mapOf("line1" to first.label), second.earlier)
        assertEquals(false, first.offerEligible)
        assertEquals(3, embeddings)
    }

    @Test
    fun `a later likely match withdraws anonymous samples already collected for an offer`() = runTest {
        offers.begin("s")
        var gallery = emptyList<KnownSpeaker>()
        val voices = VoiceAttribution(matcher, null, offers) { gallery }
        val lines = (0..2).map { i ->
            if (i == 2) {
                val id = SpeakerId("known")
                gallery = listOf(KnownSpeaker(SpeakerProfile(id, "Kim", NameSource.TYPED, enrolledSegments = 2,
                    createdAtMs = 0), Voiceprint(id, voice, 0.0, 2, "cam", 0)))
            }
            val input = segment(i)
            val label = requireNotNull(voices.routed(input)).decision.label
            Utterance(input.span.id, "s", Stream.THEM, label, input.text,
                startMs = input.span.startMs, endMs = input.span.endMs)
        }
        assertEquals(emptyList<VoiceHint>(), offers.finish("s", lines))
    }

    @Test
    fun `a failed embedding never loses the transcript or supplies a candidate`() = runTest {
        val failed = object : SpeakerIdentifier by matcher {
            override suspend fun embed(samples: FloatArray): FloatArray = error("invalid CAM++ result")
        }
        val voices = VoiceAttribution(failed, null, offers) { emptyList() }
        val result = requireNotNull(voices.routed(segment(0))).decision
        assertEquals(SpeakerLabel.Unknown, result.label)
        assertEquals(false, result.offerEligible)
    }
}
