package com.kiku.pipeline.asr

/** One span only. The four powerset bits cannot be used as speaker IDs outside this window. */
internal class DiariZenTurns private constructor(internal val masks: IntArray) {
    private val occupied = masks.count { it != 0 }
    private val speakers = masks.fold(0, Int::or)
    private val main = LANES.maxBy { bit -> masks.count { it == bit } }

    val activity: SpeechActivity
        get() {
            if (speakers.countOneBits() == 1) return SpeechActivity.Single
            // Only a single, unambiguous switch can cut the audio. Never split a simultaneous frame.
            if (speakers.countOneBits() != 2 || masks.any { it.countOneBits() > 1 }) {
                return SpeechActivity.Simultaneous
            }
            val first = masks.first { it != 0 }
            val next = masks.indexOfFirst { it != 0 && it != first }
            val last = masks.indexOfLast { it == first }
            val firstFrames = masks.count { it == first }
            if (last >= next || firstFrames < MIN_SIDE || occupied - firstFrames < MIN_SIDE) {
                return SpeechActivity.Simultaneous
            }
            return SpeechActivity.Handoff((last + 1 + next) * STEP / 2)
        }

    /**
     * A short interruption does not justify re-transcribing an entire turn as two voices. Keep the
     * words, but use only exclusive frames (with a 60 ms guard either side) for an anonymous track.
     * This is never evidence for a name, an owner vote or a voiceprint. Longer overlaps still split.
     */
    fun primary(audio: FloatArray): FloatArray? {
        val other = masks.count { it != 0 && it != main }
        if (other > MAX_INTERRUPTION || other * 5 > occupied) return null
        val secondarySolo = masks.count { it != 0 && it and main == 0 }
        if (secondarySolo > MAX_OTHER_SOLO) return null
        val clean = FloatArray(audio.size)
        var size = 0
        for (frame in GUARD until masks.size - GUARD) {
            if ((frame - GUARD..frame + GUARD).any { masks[it] != main }) continue
            val from = frame * STEP
            audio.copyInto(clean, size, from, from + STEP)
            size += STEP
        }
        return if (size >= MIN_CLEAN) clean.copyOf(size) else null
    }

    companion object {
        private val LANES = intArrayOf(1, 2, 4, 8)
        // Pyannote enumerates subsets by cardinality then lexicographic order, NOT bit order.
        private val SUBSETS = intArrayOf(0, 1, 2, 4, 8, 3, 5, 9, 6, 10, 12, 7, 11, 13, 14, 15)
        private const val STEP = 320 // 20 ms at 16 kHz
        private const val MIN_SIDE = 35
        private const val MAX_INTERRUPTION = 50
        private const val MAX_OTHER_SOLO = 20
        private const val GUARD = 3
        private const val MIN_CLEAN = 24_000

        fun from(classes: IntArray, samples: Int): DiariZenTurns? {
            if (classes.size != 799 || samples !in STEP..256_000 || classes.any { it !in SUBSETS.indices }) {
                return null
            }
            val count = minOf(classes.size, samples / STEP)
            if (count < 11) return null
            val bits = IntArray(count) { SUBSETS[classes[it]] }
            // Match the 11-frame reflect median, but trim padding first so silence cannot cast a vote.
            val smooth = IntArray(count) { frame ->
                var mask = 0
                for (bit in LANES) {
                    val votes = (frame - 5..frame + 5).count { i ->
                        val j = when {
                            i < 0 -> -1 - i
                            i >= count -> count * 2 - 1 - i
                            else -> i
                        }
                        bits[j] and bit != 0
                    }
                    if (votes >= 6) mask = mask or bit
                }
                mask
            }
            if (smooth.count { it != 0 } < MIN_SIDE) return null
            return DiariZenTurns(smooth)
        }
    }
}
