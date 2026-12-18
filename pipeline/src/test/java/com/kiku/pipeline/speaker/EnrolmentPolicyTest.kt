package com.kiku.pipeline.speaker

import com.kiku.core.NameSource
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EnrolmentPolicyTest {

    private fun sample(index: Int, vector: FloatArray, ms: Long = 10_000) =
        EnrolmentPolicy.Sample(index, ms, vector)

    private val a = floatArrayOf(1f, 0f, 0f, 0f)
    private val b = floatArrayOf(0.98f, 0.1f, 0f, 0f)
    private val c = floatArrayOf(0.95f, 0f, 0.12f, 0f)
    private val other = floatArrayOf(0f, 1f, 0f, 0f)

    @Test
    fun `three takes from one voice build a unit centroid`() {
        val result = EnrolmentPolicy.build(listOf(sample(0, a), sample(1, b), sample(2, c)))
        assertNull(result.reason)
        assertNotNull(result.centroid)
        assertEquals(listOf(0, 1, 2), result.acceptedIndexes)
        assertEquals(1.0, result.centroid!!.let { v -> v.sumOf { (it * it).toDouble() } }, 0.01)
        assertTrue(result.spread <= 0.2)
    }

    @Test
    fun `a take from a different voice is rejected, not averaged`() {
        val result = EnrolmentPolicy.build(listOf(sample(0, a), sample(1, b), sample(2, other)))
        assertEquals(listOf(0, 1), result.acceptedIndexes)
        assertEquals(listOf(2), result.rejected)
    }

    @Test
    fun `rejected speech does not count toward the six second minimum`() {
        val result = EnrolmentPolicy.build(listOf(sample(0, a, 2_000), sample(1, b, 2_000), sample(2, other)))
        assertNull(result.centroid)
        assertTrue(result.accepted.isEmpty())
        assertNotNull(result.reason)
    }

    @Test
    fun `an inconsistent third take cannot hide behind its own contribution to the mean`() {
        val outlier = floatArrayOf(0.35f, 0.94f, 0f, 0f)
        val result = EnrolmentPolicy.build(listOf(sample(0, a), sample(1, b), sample(2, outlier)))
        assertEquals(listOf(0, 1), result.acceptedIndexes)
        assertEquals(listOf(2), result.rejected)
    }

    @Test
    fun `a lone outlier near one good window does not invalidate an otherwise consistent majority`() {
        val bridge = floatArrayOf(0.8f, 0.6f, 0f, 0f)
        val samples = listOf(sample(0, a), sample(1, b), sample(2, c), sample(3, bridge), sample(4, other))
        val outcome = EnrolmentPolicy.build(samples)
        assertEquals(listOf(0, 1, 2, 3), outcome.acceptedIndexes)
        assertEquals(listOf(4), outcome.rejected)
    }

    @Test
    fun `a split between two equally represented voices fails closed`() {
        val result = EnrolmentPolicy.build(listOf(sample(0, a), sample(1, a), sample(2, other), sample(3, other)))
        assertNull(result.centroid)
        assertTrue(result.accepted.isEmpty())
    }

    @Test
    fun `outlier removal cannot leave only one prompt even if it has plenty of speech`() {
        val samples = listOf(
            sample(0, a, 3_000).copy(prompt = 0),
            sample(1, b, 3_000).copy(prompt = 0),
            sample(2, other, 3_000).copy(prompt = 1)
        )
        val result = EnrolmentPolicy.build(samples)
        assertNull(result.centroid)
        assertNotNull(result.reason)
    }

    @Test
    fun `identification uses a single speaker centroid across different prompt languages`() {
        val english = sample(0, a, 3_000)
        val mandarin = sample(1, b, 3_000)
        val policy = EnrolmentPolicy.build(listOf(english, mandarin))
        val id = SpeakerId("ana")
        val print = policy.voiceprint(id, "fixture-model", 123L)
        val profile = SpeakerProfile(id, "Ana", NameSource.TYPED, enrolledSegments = 2, createdAtMs = 1)
        assertEquals(2, print.segmentCount)
        assertEquals("fixture-model", print.modelId)
        for (probe in listOf(english, mandarin)) {
            val decision = SpeakerMatching.match(
                SpeakerCluster("remote", probe.embedding, 6_000, 2), listOf(KnownSpeaker(profile, print))
            )
            assertTrue(decision is Identification.Matched && decision.person == id)
        }
    }

    @Test
    fun `too little speech is refused with a reason`() {
        val result = EnrolmentPolicy.build(listOf(sample(0, a, 1_000), sample(1, b, 1_000)))
        assertNull(result.centroid)
        assertEquals("at least 6000 ms of speech", result.reason)
    }

    @Test
    fun `two disagreeing takes cannot make a voiceprint`() {
        val result = EnrolmentPolicy.build(listOf(sample(0, a), sample(1, other)))
        assertNull(result.centroid)
        assertTrue(result.reason!!.contains("disagree"))
    }

    @Test
    fun `degenerate embeddings are ignored`() {
        val result = EnrolmentPolicy.build(
            listOf(sample(0, a), sample(1, b), sample(2, FloatArray(4)))
        )
        assertEquals(listOf(0, 1), result.acceptedIndexes)
    }
}
