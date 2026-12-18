package com.kiku.pipeline.speaker

import com.kiku.core.NameSource
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerProfile
import com.kiku.core.Voiceprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The identification rule (ADR-0021), tested without a model, a phone or an audio file — which is the whole
 * point of keeping it a pure function.
 */
class SpeakerMatchingTest {

    private val ana = SpeakerId("ana")
    private val ben = SpeakerId("ben")

    private fun profile(id: SpeakerId, name: String) = SpeakerProfile(
        id = id,
        displayName = name,
        nameSource = NameSource.VOICEPRINT,
        enrolledSegments = 5,
        createdAtMs = 0L
    )

    private fun print(id: SpeakerId, vector: FloatArray, spread: Double = 0.03) = Voiceprint(
        speakerId = id,
        embedding = vector,
        spread = spread,
        segmentCount = 5,
        modelId = "wespeaker-resnet34-fp16",
        updatedAtMs = 0L
    )

    /** Two clearly different directions in a 4-d space. */
    private val anaVector = floatArrayOf(1f, 0f, 0f, 0f)
    private val benVector = floatArrayOf(0f, 1f, 0f, 0f)

    private val known = listOf(
        KnownSpeaker(profile(ana, "Ana"), print(ana, anaVector)),
        KnownSpeaker(profile(ben, "Ben"), print(ben, benVector))
    )

    private fun cluster(vector: FloatArray, speechMs: Long = 4_000, segments: Int = 3) =
        SpeakerCluster("remote_1", vector, speechMs, segments)

    @Test
    fun `a clear voice is matched`() {
        val result = SpeakerMatching.match(cluster(floatArrayOf(0.98f, 0.02f, 0f, 0f)), known)
        assertTrue("expected a match, got $result", result is Identification.Matched)
        val matched = result as Identification.Matched
        assertEquals(ana, matched.person)
        assertEquals("Ana", matched.name)
    }

    @Test
    fun `two close voices are ambiguous rather than guessed`() {
        val halfway = floatArrayOf(0.71f, 0.70f, 0f, 0f)
        val result = SpeakerMatching.match(cluster(halfway), known)
        assertTrue("expected ambiguity, got $result", result is Identification.Ambiguous)
    }

    @Test
    fun `a plausible but below-floor voice is ambiguous, not unknown`() {
        val result = SpeakerMatching.match(cluster(floatArrayOf(0.55f, 0f, 0.835f, 0f)), known)
        assertTrue("expected ambiguity in the ask band, got $result", result is Identification.Ambiguous)
    }

    @Test
    fun `the required margin grows with the number of enrolled voices`() {
        val vector = floatArrayOf(0.72f, 0.64f, 0.1f, 0.05f, 0f, 0f, 0f, 0f)
        fun eightVoices(): List<KnownSpeaker> = (0 until 8).map { index ->
            val id = SpeakerId("p$index")
            val basis = FloatArray(8) { if (it == index) 1f else 0f }
            KnownSpeaker(profile(id, "P$index"), print(id, basis))
        }
        val two = eightVoices().take(2)
        assertTrue("two voices should match", SpeakerMatching.match(cluster(vector), two) is Identification.Matched)
        assertTrue(
            "eight voices should require a wider margin",
            SpeakerMatching.match(cluster(vector), eightVoices()) is Identification.Ambiguous
        )
    }

    @Test
    fun `a distant voice is unknown`() {
        val result = SpeakerMatching.match(cluster(floatArrayOf(0f, 0f, 1f, 0f)), known)
        assertEquals(Identification.Unknown, result)
    }

    @Test
    fun `invalid model output never names the sole enrolled speaker`() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val probe = cluster(floatArrayOf(bad, 0f, 0f, 0f))
            assertEquals(Identification.Unknown, SpeakerMatching.match(probe, known.take(1)))
        }
    }

    @Test
    fun `invalid enrolment spread cannot bypass the score floor`() {
        val invalid = KnownSpeaker(profile(ana, "Ana"), print(ana, anaVector, spread = Double.NaN))
        assertEquals(Identification.Unknown, SpeakerMatching.match(cluster(benVector), listOf(invalid)))
    }

    @Test
    fun `too little speech is never guessed`() {
        assertEquals(
            Identification.NotEnoughSpeech,
            SpeakerMatching.match(cluster(anaVector, speechMs = 600, segments = 3), known)
        )
        assertEquals(
            Identification.NotEnoughSpeech,
            SpeakerMatching.match(cluster(anaVector, speechMs = 4_000, segments = 1), known)
        )
    }

    @Test
    fun `no enrolled voices means unknown, not a crash`() {
        assertEquals(Identification.Unknown, SpeakerMatching.match(cluster(anaVector), emptyList()))
    }

    @Test
    fun `a noisy enrolment relaxes that person's floor but never below the absolute minimum`() {
        val noisy = listOf(KnownSpeaker(profile(ana, "Ana"), print(ana, anaVector, spread = 0.5)))
        // 0.58 is under the default 0.62 floor; the relaxed floor is clamped at ABSOLUTE_FLOOR = 0.55.
        val borderline = cluster(floatArrayOf(0.58f, 0.815f, 0f, 0f))
        val result = SpeakerMatching.match(borderline, noisy)
        assertTrue("clamped floor should still admit 0.58, got $result", result is Identification.Matched)
    }

    @Test
    fun `normalisation accepts a clear voice above the z floor`() {
        fun voices(count: Int) = (0 until count).map { index ->
            val id = SpeakerId("z$index")
            val basis = FloatArray(4) { if (it == index % 4) 1f else 0f }
            KnownSpeaker(profile(id, "Z$index"), print(id, basis))
        }
        val clear = floatArrayOf(0.9f, 0.3f, 0.2f, 0.1f)
        val result = SpeakerMatching.match(
            cluster(clear),
            voices(4),
            SpeakerMatching.Thresholds(normalize = true)
        )
        assertTrue("expected a normalised match, got $result", result is Identification.Matched)
    }

    @Test
    fun `normalisation falls back to the raw rule when the cohort is degenerate`() {
        val result = SpeakerMatching.match(
            cluster(floatArrayOf(1f, 0.1f, 0f, 0f)),
            known,
            SpeakerMatching.Thresholds(normalize = true)
        )
        assertTrue("degenerate cohort must not reject a clear voice, got $result", result is Identification.Matched)
    }

    @Test
    fun `normalisation is skipped for a short enrolled list`() {
        val three = known + KnownSpeaker(profile(SpeakerId("cat"), "Cat"), print(SpeakerId("cat"), floatArrayOf(0f, 0f, 1f, 0f)))
        val result = SpeakerMatching.match(
            cluster(floatArrayOf(0.98f, 0.02f, 0f, 0f)),
            three,
            SpeakerMatching.Thresholds(normalize = true)
        )
        assertTrue(result is Identification.Matched)
    }

    @Test
    fun `cosine handles degenerate vectors without dividing by zero`() {
        assertEquals(0.0, SpeakerMatching.cosine(floatArrayOf(0f, 0f), floatArrayOf(0f, 0f)), 1e-9)
        assertEquals(0.0, SpeakerMatching.cosine(floatArrayOf(1f), floatArrayOf(1f, 2f)), 1e-9)
        assertEquals(1.0, SpeakerMatching.cosine(floatArrayOf(1f, 0f), floatArrayOf(1f, 0f)), 1e-9)
    }
}
