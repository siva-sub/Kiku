package com.kiku.pipeline.diarize

import org.junit.Assert.assertEquals
import org.junit.Test

class CrossChunkSpeakersTest {

    private val a = floatArrayOf(1f, 0f, 0f, 0f)
    private val a2 = floatArrayOf(0.99f, 0.05f, 0f, 0f)
    private val b = floatArrayOf(0f, 1f, 0f, 0f)
    private val b2 = floatArrayOf(0.05f, 0.99f, 0f, 0f)

    private fun speaker(chunk: Int, local: Int, embedding: FloatArray, startMs: Long) =
        CrossChunkSpeakers.ChunkSpeaker(chunk, local, listOf(embedding), startMs)

    @Test
    fun `the same voice in two chunks gets one number`() {
        val mapping = CrossChunkSpeakers.merge(
            listOf(speaker(0, 0, a, 0), speaker(1, 0, a2, 5_000))
        )
        assertEquals(mapping[0 to 0], mapping[1 to 0])
    }

    @Test
    fun `two voices in each chunk get two numbers, in first-appearance order`() {
        val mapping = CrossChunkSpeakers.merge(
            listOf(
                speaker(0, 0, b, 0),
                speaker(0, 1, a, 1_000),
                speaker(1, 1, b2, 5_000),
                speaker(1, 0, a2, 6_000)
            )
        )
        assertEquals(0, mapping[0 to 0])
        assertEquals(1, mapping[0 to 1])
        assertEquals(0, mapping[1 to 1])
        assertEquals(1, mapping[1 to 0])
    }

    @Test
    fun `a voice under the threshold becomes a new speaker`() {
        val distant = floatArrayOf(0.6f, 0.8f, 0f, 0f)
        val mapping = CrossChunkSpeakers.merge(
            listOf(speaker(0, 0, a, 0), speaker(1, 0, distant, 1_000))
        )
        assertEquals(0, mapping[0 to 0])
        assertEquals(1, mapping[1 to 0])
    }

    @Test
    fun `several embeddings for one local speaker are averaged`() {
        val mapping = CrossChunkSpeakers.merge(
            listOf(
                CrossChunkSpeakers.ChunkSpeaker(0, 0, listOf(a, a2), 0),
                speaker(1, 0, a, 2_000)
            )
        )
        assertEquals(mapping[0 to 0], mapping[1 to 0])
    }

    @Test
    fun `degenerate embeddings are skipped rather than merged`() {
        val mapping = CrossChunkSpeakers.merge(
            listOf(speaker(0, 0, FloatArray(4), 0), speaker(0, 1, a, 1_000))
        )
        assertEquals(null, mapping[0 to 0])
        assertEquals(0, mapping[0 to 1])
    }

    @Test
    fun `near identical locals never share a global ID within a chunk`() {
        val mapping = CrossChunkSpeakers.merge(
            listOf(speaker(0, 8, a2, 1_000), speaker(0, 9, a, 0))
        )
        assertEquals(mapOf((0 to 9) to 0, (0 to 8) to 1), mapping)
    }

    @Test
    fun `a contested old ID goes to the strongest local even when it speaks later`() {
        val speakers = listOf(speaker(0, 0, a, 0), speaker(1, 0, a2, 5_000), speaker(1, 1, a, 6_000))
        val expected = mapOf((0 to 0) to 0, (1 to 0) to 1, (1 to 1) to 0)
        assertEquals(expected, CrossChunkSpeakers.merge(speakers))
        assertEquals(expected, CrossChunkSpeakers.merge(speakers, CrossChunkSpeakers.Rules(cumulativeCentroid = true)))
    }

    @Test
    fun `chunk assignment maximizes total eligible similarity rather than local greed`() {
        val mapping = CrossChunkSpeakers.merge(
            listOf(
                speaker(0, 0, a, 0),
                speaker(0, 1, b, 1_000),
                speaker(1, 0, floatArrayOf(0.8f, 0.6f, 0f, 0f), 5_000),
                speaker(1, 1, floatArrayOf(0.9f, 0.436f, 0f, 0f), 6_000)
            ),
            CrossChunkSpeakers.Rules(threshold = 0.40)
        )
        assertEquals(mapOf((0 to 0) to 0, (0 to 1) to 1, (1 to 0) to 1, (1 to 1) to 0), mapping)
    }

    @Test
    fun `two weaker eligible links do not displace one stronger link`() {
        val mapping = CrossChunkSpeakers.merge(
            listOf(
                speaker(0, 0, a, 0),
                speaker(0, 1, b, 1_000),
                speaker(1, 0, floatArrayOf(0.93f, 0.3f, 0.21f, 0f), 5_000),
                speaker(1, 1, floatArrayOf(0.3f, 0.1f, 0.95f, 0f), 6_000)
            ),
            CrossChunkSpeakers.Rules(threshold = 0.20)
        )
        assertEquals(mapOf((0 to 0) to 0, (0 to 1) to 1, (1 to 0) to 0, (1 to 1) to 2), mapping)
    }

    @Test
    fun `similarity ties prefer older IDs regardless of input row order`() {
        val speakers = listOf(
            speaker(1, 7, a, 5_000),
            speaker(0, 1, a, 1_000),
            speaker(0, 0, a, 0)
        )
        val expected = mapOf((0 to 0) to 0, (0 to 1) to 1, (1 to 7) to 0)
        assertEquals(expected, CrossChunkSpeakers.merge(speakers))
        assertEquals(expected, CrossChunkSpeakers.merge(speakers.reversed()))
    }

    @Test
    fun `a match updates its centroid before the next chunk`() {
        val shifted = floatArrayOf(0.8f, 0.6f, 0f, 0f)
        val later = floatArrayOf(0.6f, 0.8f, 0f, 0f)
        val mapping = CrossChunkSpeakers.merge(
            listOf(speaker(0, 0, a, 0), speaker(1, 1, shifted, 5_000), speaker(2, 2, later, 10_000))
        )
        assertEquals(mapOf((0 to 0) to 0, (1 to 1) to 0, (2 to 2) to 0), mapping)
    }

    @Test
    fun `cumulative memory keeps a returning voice that the default loses after recent drift`() {
        val speakers = listOf(
            a, a, a,
            floatArrayOf(0.8f, 0.6f, 0f, 0f),
            floatArrayOf(0.6f, 0.8f, 0f, 0f),
            floatArrayOf(0.5f, 0.8660254f, 0f, 0f),
            a
        ).mapIndexed { chunk, embedding -> speaker(chunk, 0, embedding, chunk * 5_000L) }
        val cumulative = speakers.indices.associate { (it to 0) to 0 }
        val legacy = cumulative + ((6 to 0) to 1)

        assertEquals(legacy.entries.toList(), CrossChunkSpeakers.merge(speakers.reversed()).entries.toList())
        assertEquals(legacy, CrossChunkSpeakers.merge(speakers, CrossChunkSpeakers.Rules(cumulativeCentroid = false)))
        assertEquals(cumulative, CrossChunkSpeakers.merge(speakers, CrossChunkSpeakers.Rules(cumulativeCentroid = true)))
    }

    @Test
    fun `a linked local centroid casts one vote regardless of how many embeddings it represents`() {
        val shifted = floatArrayOf(0.8f, 0.6f, 0f, 0f)
        val spread = floatArrayOf(0.28f, 0.96f, 0f, 0f)
        val probe = floatArrayOf(0.8660254f, -0.5f, 0f, 0f)
        val speakers = listOf(
            speaker(0, 0, a, 0),
            speaker(1, 0, a, 5_000),
            speaker(2, 0, a, 10_000),
            speaker(3, 0, shifted, 15_000),
            speaker(4, 0, probe, 20_000)
        )
        // The many-embedding local has the same unit centroid as `shifted`.
        val manyEmbeddings = speakers.map {
            if (it.chunk == 3) it.copy(embeddings = List(64) { a } + List(64) { spread }) else it
        }
        val expected = speakers.indices.associate { (it to 0) to 0 }
        val rules = CrossChunkSpeakers.Rules(cumulativeCentroid = true)

        assertEquals(expected, CrossChunkSpeakers.merge(speakers, rules))
        assertEquals(expected, CrossChunkSpeakers.merge(manyEmbeddings, rules))
    }

    @Test
    fun `malformed rows and all copies of duplicate UIDs abstain`() {
        val nonfinite = floatArrayOf(Float.NaN, 0f, 0f, 0f)
        val mapping = CrossChunkSpeakers.merge(
            listOf(
                speaker(0, 0, a, 0),
                speaker(1, 0, b, 5_000),
                speaker(1, 0, a, 5_100),
                CrossChunkSpeakers.ChunkSpeaker(1, 1, listOf(a, nonfinite), 5_200),
                CrossChunkSpeakers.ChunkSpeaker(1, 2, listOf(a, floatArrayOf(1f)), 5_300),
                speaker(1, 3, floatArrayOf(1f), 5_400),
                CrossChunkSpeakers.ChunkSpeaker(1, 4, listOf(a, FloatArray(4)), 5_500),
                CrossChunkSpeakers.ChunkSpeaker(1, 5, listOf(a, FloatArray(0)), 5_600),
                CrossChunkSpeakers.ChunkSpeaker(1, 6, listOf(a, floatArrayOf(-1f, 0f, 0f, 0f)), 5_700),
                speaker(1, 7, floatArrayOf(Float.POSITIVE_INFINITY, 0f, 0f, 0f), 5_800),
                speaker(1, 8, b, 6_000)
            ),
            CrossChunkSpeakers.Rules(threshold = 0.0)
        )
        assertEquals(mapOf((0 to 0) to 0, (1 to 8) to 0), mapping)
    }

    @Test(timeout = 5_000)
    fun `assignment remains injective with many ambiguous diagnostic labels`() {
        val speakers = (0 until 32).flatMap { local ->
            listOf(speaker(0, local, a, 0), speaker(1, local, a, 5_000))
        }
        val mapping = CrossChunkSpeakers.merge(speakers.reversed())
        assertEquals(speakers.associate { (it.chunk to it.local) to it.local }, mapping)
    }
}
