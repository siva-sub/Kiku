package com.kiku.pipeline.diarize

/**
 * Global speaker clustering over real WeSpeaker embeddings (ADR-0006/0021).
 *
 * The pyannote segmentation head reports **local** speakers for the window it just saw; the same voice in
 * the next window is not guaranteed the same local index. Embeddings are clustered sequentially in time
 * order: a segment joins the closest existing centroid when cosine similarity clears [threshold], otherwise it
 * starts a new cluster. Cluster ids are creation order, which is arrival order, and the caller maps them with
 * `SpeakerLabel.forCluster`.
 *
 * A degenerate (zero) embedding is returned as `-1`: it has no direction and therefore no speaker. The
 * caller must skip it rather than assign the nearest voice.
 *
 * This batch entry point is a thin facade over [SpeakerClusterMap], the stateful map the bounded path feeds
 * one turn at a time; both assign ids in creation order.
 */
object SpeakerClustering {

    const val DEGENERATE = -1

    fun assign(embeddings: List<FloatArray>, threshold: Double = 0.7): List<Int> {
        require(threshold in 0.0..1.0) { "threshold must be in 0..1" }
        val map = SpeakerClusterMap(threshold)
        return embeddings.map { map.assign(it) }
    }
}
