package com.kiku.pipeline.diarize

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Diarization's global step: cluster real WeSpeaker embeddings, labels assigned by first appearance. */
class SpeakerClusteringTest {

    @Test
    fun `similar embeddings share a cluster and different voices do not`() {
        val clusters = SpeakerClustering.assign(
            listOf(
                floatArrayOf(1f, 0f, 0f),
                floatArrayOf(0.99f, 0.05f, 0f),
                floatArrayOf(0f, 1f, 0f)
            ),
            threshold = 0.8
        )
        assertEquals(clusters[0], clusters[1])
        assertNotEquals(clusters[0], clusters[2])
    }

    @Test
    fun `cluster ids are numbered by first appearance in time order`() {
        val clusters = SpeakerClustering.assign(
            listOf(
                floatArrayOf(0f, 1f, 0f),
                floatArrayOf(1f, 0f, 0f),
                floatArrayOf(0f, 1f, 0f)
            ),
            threshold = 0.8
        )
        assertEquals(0, clusters[0])
        assertEquals(1, clusters[1])
        assertEquals(0, clusters[2])
    }

    @Test
    fun `degenerate or empty vectors never become a speaker`() {
        val clusters = SpeakerClustering.assign(
            listOf(floatArrayOf(0f, 0f), floatArrayOf(1f, 0f)),
            threshold = 0.8
        )
        assertEquals(-1, clusters[0])
        assertEquals(0, clusters[1])
    }

    @Test
    fun `one voice stays one cluster`() {
        val clusters = SpeakerClustering.assign(
            listOf(floatArrayOf(1f, 0f), floatArrayOf(0.98f, 0.1f), floatArrayOf(0.97f, -0.05f)),
            threshold = 0.7
        )
        assertEquals(setOf(0), clusters.toSet())
    }
}
