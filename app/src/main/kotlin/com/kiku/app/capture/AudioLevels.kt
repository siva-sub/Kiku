package com.kiku.app.capture

import kotlin.math.log10
import kotlin.math.sqrt

/** Sample conversions and the two meter values the recording dock shows (docs/design/recording-ux.md). */
object AudioLevels {

    fun toFloat(samples: ShortArray, count: Int = samples.size): FloatArray {
        val limit = count.coerceIn(0, samples.size)
        return FloatArray(limit) { samples[it] / 32768.0f }
    }

    /** Full-scale-referenced RMS in dBFS; digital silence is -infinity, not an invented floor. */
    fun rmsDb(samples: ShortArray, count: Int = samples.size): Double {
        val limit = count.coerceIn(0, samples.size)
        if (limit == 0) return Double.NEGATIVE_INFINITY
        var sum = 0.0
        for (i in 0 until limit) {
            val value = samples[i].toDouble()
            sum += value * value
        }
        val rms = sqrt(sum / limit)
        return if (rms <= 0.0) Double.NEGATIVE_INFINITY else 20.0 * log10(rms / 32768.0)
    }

    /** Display only, from −72 dBFS to full scale. A quiet, working mic can read below 0.2% peak. */
    fun meter(peak: Float): Float {
        if (!peak.isFinite() || peak <= 0f) return 0f
        return (1f + 20f * log10(peak) / 72f).coerceIn(0f, 1f)
    }

    /** Peak 0..1 over [from] until [until]. Keep capture levels and silence tests linear. */
    fun peak(samples: ShortArray, from: Int = 0, until: Int = samples.size): Float {
        if (until <= from) return 0f
        var highest = 0
        for (i in from until minOf(until, samples.size)) {
            val magnitude = if (samples[i] < 0) -samples[i].toInt() else samples[i].toInt()
            if (magnitude > highest) highest = magnitude
        }
        return (highest / 32768.0f).coerceIn(0f, 1f)
    }
}
