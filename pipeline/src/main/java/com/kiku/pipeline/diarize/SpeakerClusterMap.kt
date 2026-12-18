package com.kiku.pipeline.diarize

import com.kiku.pipeline.speaker.SpeakerMatching
import kotlin.math.sqrt

/**
 * The one global cluster map for a session (ADR-0006).
 *
 * pyannote's segmentation head reports **local** speakers for the window it just saw; the same voice in the
 * next window is not guaranteed the same local index. One map is created per session and fed embeddings in
 * first-heard turn order, so ids are creation order and never reset at a chunk boundary. A degenerate
 * (zero) embedding is [SpeakerClustering.DEGENERATE]: it has no direction and therefore no speaker.
 */
class SpeakerClusterMap(
    private val threshold: Double = 0.7,
) {
    init {
        require(threshold in 0.0..1.0) { "threshold must be in 0..1" }
    }

    private val centroids = mutableListOf<FloatArray>()
    private val counts = mutableListOf<Int>()

    val clusterCount: Int get() = centroids.size

    /** Assign [embedding] to the closest existing voice, or start a new cluster in arrival order. */
    fun assign(embedding: FloatArray): Int {
        val unit = unit(embedding) ?: return SpeakerClustering.DEGENERATE
        var bestCluster = SpeakerClustering.DEGENERATE
        var bestScore = -1.0
        for (cluster in centroids.indices) {
            val score = SpeakerMatching.cosine(unit, centroids[cluster])
            if (score > bestScore) {
                bestScore = score
                bestCluster = cluster
            }
        }
        if (bestCluster != SpeakerClustering.DEGENERATE && bestScore >= threshold) {
            counts[bestCluster] += 1
            val count = counts[bestCluster]
            val centroid = centroids[bestCluster]
            for (i in unit.indices) {
                centroid[i] = ((centroid[i] * (count - 1)) + unit[i]) / count
            }
            centroids[bestCluster] = unit(centroid) ?: centroid
            return bestCluster
        }
        centroids += unit.copyOf()
        counts += 1
        return centroids.lastIndex
    }

    private fun unit(vector: FloatArray): FloatArray? {
        var norm = 0.0
        for (value in vector) norm += value.toDouble() * value
        if (norm <= 0.0) return null
        norm = sqrt(norm)
        return FloatArray(vector.size) { (vector[it] / norm).toFloat() }
    }
}
