package com.kiku.ml.diarize

import com.kiku.core.NameSource
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerProfile
import com.kiku.core.Voiceprint
import com.kiku.pipeline.speaker.Identification
import com.kiku.pipeline.speaker.KnownSpeaker
import com.kiku.pipeline.speaker.SpeakerCluster
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SherpaCampPlusTest {
    private val matcher = SherpaCampPlus(File("missing-campplus.onnx"), "campplus-zh-en-v1")
    private val id = SpeakerId("ana")
    private val vector = FloatArray(192).apply { this[0] = 1f }
    private val cluster = SpeakerCluster("remote_1", vector, 6_000, 2)
    private val profile = SpeakerProfile(id, "Ana", NameSource.TYPED, enrolledSegments = 2, createdAtMs = 0L)
    private val print = Voiceprint(id, vector, 0.02, 2, matcher.modelId, 1L)

    @Test
    fun `CAM++ returns a unit vector without changing direction even for large outputs`() {
        val raw = FloatArray(192).apply { this[0] = 3e25f; this[191] = -4e25f }
        val result = normalizeCampPlusEmbedding(raw)
        assertEquals(192, result.size)
        assertEquals(0.6f, result.first(), 1e-6f)
        assertEquals(-0.8f, result.last(), 1e-6f)
        assertEquals(1.0, result.sumOf { it.toDouble() * it }, 1e-6)
    }

    @Test
    fun `a malformed or degenerate native result never becomes a voiceprint`() {
        val invalid = listOf(
            vector.copyOf(191), vector.copyOf(256), FloatArray(192),
            vector.copyOf().apply { this[1] = Float.NaN },
            vector.copyOf().apply { this[1] = Float.POSITIVE_INFINITY }
        )
        for (raw in invalid) {
            assertThrows(IllegalArgumentException::class.java) { normalizeCampPlusEmbedding(raw) }
        }
    }

    @Test
    fun `matching excludes another model even if its dimensions and coordinates coincide`() = runTest {
        val other = KnownSpeaker(profile, print.copy(modelId = "campplus-other-revision"))
        val matches = matcher.identify(listOf(cluster), listOf(other))
        assertEquals(Identification.Unknown, matches.single())
        assertThrows(IllegalArgumentException::class.java) {
            matcher.enrol(id, emptyList(), other.print.modelId, 1L)
        }
    }

    @Test
    fun `a nonfinite print cannot win and a bad query cannot be named`() = runTest {
        val corrupt = vector.copyOf().apply { this[2] = Float.NaN }
        val invalid = KnownSpeaker(profile, print.copy(embedding = corrupt))
        assertEquals(Identification.Unknown, matcher.identify(listOf(cluster), listOf(invalid)).single())
        val clusters = listOf(cluster, cluster.copy(embedding = corrupt), cluster.copy(segmentCount = 1))
        val decisions = matcher.identify(clusters, listOf(KnownSpeaker(profile, print)))
        assertEquals(id, (decisions[0] as Identification.Matched).person)
        assertEquals(Identification.Unknown, decisions[1])
        assertEquals(Identification.NotEnoughSpeech, decisions[2])
    }

    @Test
    fun `a missing graph fails before JNI and leaves no session to release`() = runTest {
        val failure = runCatching { matcher.prepare({}, {}) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        matcher.close()
        matcher.close()
    }
}
