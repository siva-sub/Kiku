package com.kiku.pipeline.diarize

import kotlin.math.roundToLong

/** One pyannote output frame and the local speaker ids active in it. */
data class PyannoteFrame(val index: Int, val speakers: Set<Int>) {
    init {
        require(index >= 0) { "frame index must not be negative" }
        require(speakers.all { it in 0..2 }) { "pyannote has three local speaker channels" }
    }
}

/** One contiguous run of activity for one local pyannote speaker, in absolute milliseconds. */
data class LocalSpeakerTurn(val localSpeaker: Int, val startMs: Long, val endMs: Long) {
    val durationMs: Long get() = endMs - startMs
}

/**
 * pyannote-segmentation-3.0's powerset head, from the pinned LiteRT model card:
 *
 * ```
 * 7 classes: ∅, s1, s2, s3, s1∪s2, s1∪s3, s2∪s3
 * 56 frames per 1000 ms chunk
 * ```
 *
 * This is pure arithmetic so the mapping and turn stitching are tested without a model. Local speaker ids are
 * not global voices; [SpeakerClustering] is what turns them into structural labels.
 */
object PyannotePowerset {

    const val CLASSES = 7
    const val FRAMES_PER_CHUNK = 56
    const val FRAME_MS = 1_000.0 / FRAMES_PER_CHUNK

    fun speakersFor(classIndex: Int): Set<Int> = when (classIndex) {
        0 -> emptySet()
        1 -> setOf(0)
        2 -> setOf(1)
        3 -> setOf(2)
        4 -> setOf(0, 1)
        5 -> setOf(0, 2)
        6 -> setOf(1, 2)
        else -> throw IllegalArgumentException("powerset class must be 0..6, was $classIndex")
    }

    /** Argmax each frame's seven posteriors. [posteriors] is row-major `[frameCount, 7]`. */
    fun activeFrames(posteriors: FloatArray, frameCount: Int): List<PyannoteFrame> {
        require(frameCount >= 0) { "frameCount must not be negative" }
        require(posteriors.size >= frameCount * CLASSES) {
            "need ${frameCount * CLASSES} posteriors, got ${posteriors.size}"
        }
        return (0 until frameCount).map { frame ->
            var bestClass = 0
            var best = Float.NEGATIVE_INFINITY
            for (classIndex in 0 until CLASSES) {
                val value = posteriors[frame * CLASSES + classIndex]
                if (value > best) {
                    best = value
                    bestClass = classIndex
                }
            }
            PyannoteFrame(frame, speakersFor(bestClass))
        }
    }

    /** Stitch contiguous active frames into turns, one list entry per local speaker run. */
    fun turns(frames: List<PyannoteFrame>, frameDurationMs: Double = FRAME_MS): List<LocalSpeakerTurn> {
        if (frames.isEmpty()) return emptyList()
        val sorted = frames.sortedBy { it.index }
        val turns = mutableListOf<LocalSpeakerTurn>()
        for (speaker in 0..2) {
            var runStart = -1
            var previous = -1
            for (frame in sorted) {
                val active = speaker in frame.speakers
                if (active && runStart < 0) {
                    runStart = frame.index
                } else if (!active && runStart >= 0) {
                    turns += turn(speaker, runStart, previous + 1, frameDurationMs)
                    runStart = -1
                } else if (active && frame.index != previous + 1) {
                    turns += turn(speaker, runStart, previous + 1, frameDurationMs)
                    runStart = frame.index
                }
                if (active) previous = frame.index
            }
            if (runStart >= 0) turns += turn(speaker, runStart, previous + 1, frameDurationMs)
        }
        return turns.sortedWith(compareBy({ it.startMs }, { it.localSpeaker }))
    }

    /** Convert one contiguous frame run to the millisecond turn both batch and streaming paths use. */
    internal fun turn(speaker: Int, fromFrame: Int, toFrameExclusive: Int, frameMs: Double): LocalSpeakerTurn =
        LocalSpeakerTurn(
            localSpeaker = speaker,
            startMs = (fromFrame * frameMs).roundToLong(),
            endMs = (toFrameExclusive * frameMs).roundToLong()
        )
}
