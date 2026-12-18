package com.kiku.pipeline.diarize

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * ADR-0006's global step: one cluster map for the whole meeting, fed in first-heard turn order. It must never
 * reset or renumber when a new chunk arrives, and it must agree with the batch assignment it replaces.
 */
class SpeakerClusterMapTest {

    @Test
    fun `a voice keeps its cluster when it returns after another voice`() {
        val map = SpeakerClusterMap(threshold = 0.8)
        val first = map.assign(floatArrayOf(1f, 0f, 0f))
        val second = map.assign(floatArrayOf(0f, 1f, 0f))
        val returning = map.assign(floatArrayOf(0.99f, 0.05f, 0f))
        assertEquals(0, first)
        assertEquals(1, second)
        assertEquals(0, returning)
        assertEquals(2, map.clusterCount)
    }

    @Test
    fun `the streaming map and the batch assignment agree`() {
        val embeddings = listOf(
            floatArrayOf(1f, 0f, 0f),
            floatArrayOf(0f, 1f, 0f),
            floatArrayOf(0.98f, 0.1f, 0f),
            floatArrayOf(0f, 0f, 1f)
        )
        val map = SpeakerClusterMap(threshold = 0.8)
        assertEquals(SpeakerClustering.assign(embeddings, 0.8), embeddings.map { map.assign(it) })
    }

    @Test
    fun `a degenerate embedding never becomes a cluster`() {
        val map = SpeakerClusterMap(threshold = 0.8)
        assertEquals(SpeakerClustering.DEGENERATE, map.assign(floatArrayOf(0f, 0f)))
        assertEquals(0, map.clusterCount)
    }
}
