package com.kiku.pipeline.diarize

/**
 * Stitches pyannote's per-frame powerset decisions into local speaker turns as chunks arrive.
 *
 * The segmentation head emits 56 frames per one-second chunk and an active run can cross any number of
 * chunk boundaries, so open runs are kept between [accept] calls. Only turns are retained, never frames or
 * audio. Frame indexes must be non-decreasing; [finish] closes the remaining runs at the last real frame,
 * never at the zero-padded end of the final model chunk.
 */
class PyannoteTurnAccumulator(
    private val frameDurationMs: Double = PyannotePowerset.FRAME_MS,
) {
    init {
        require(frameDurationMs > 0.0) { "frame duration must be positive" }
    }

    private val runStart = IntArray(LOCAL_SPEAKERS) { -1 }
    private val previousFrame = IntArray(LOCAL_SPEAKERS) { -1 }
    private val completed = mutableListOf<LocalSpeakerTurn>()
    private var lastAcceptedFrame = -1

    /** Accept the frames of one model chunk in stream order. */
    fun accept(frames: List<PyannoteFrame>) {
        for (frame in frames) {
            require(frame.index >= lastAcceptedFrame) {
                "frame indexes must not go backwards: ${frame.index} after $lastAcceptedFrame"
            }
            for (speaker in 0 until LOCAL_SPEAKERS) {
                val active = speaker in frame.speakers
                when {
                    active && runStart[speaker] < 0 -> runStart[speaker] = frame.index
                    !active && runStart[speaker] >= 0 -> close(speaker)
                    active && frame.index != previousFrame[speaker] + 1 -> {
                        close(speaker)
                        runStart[speaker] = frame.index
                    }
                }
                if (active) previousFrame[speaker] = frame.index
            }
            lastAcceptedFrame = frame.index
        }
    }

    /** Flush the runs still open at the last accepted frame and return every turn in batch order. */
    fun finish(): List<LocalSpeakerTurn> {
        for (speaker in 0 until LOCAL_SPEAKERS) {
            if (runStart[speaker] >= 0) close(speaker)
        }
        return completed.sortedWith(compareBy({ it.startMs }, { it.localSpeaker }))
    }

    private fun close(speaker: Int) {
        completed += PyannotePowerset.turn(
            speaker = speaker,
            fromFrame = runStart[speaker],
            toFrameExclusive = previousFrame[speaker] + 1,
            frameMs = frameDurationMs
        )
        runStart[speaker] = -1
    }

    private companion object {
        const val LOCAL_SPEAKERS = 3
    }
}
