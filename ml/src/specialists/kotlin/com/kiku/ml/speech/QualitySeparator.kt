package com.kiku.ml.speech

import java.io.File

/**
 * FLA-SepReformer-B, 8 kHz waveform graph, checked 2026-12-20. Non-commercial research ASR only.
 * https://modelscope.cn/models/damo/speech_flatsepreformer_separation_temporal_8k_base_libri2mix100
 * One complete short overlap per call on the replay worker; no stitching across speaker permutations.
 */
internal class QualitySeparator(model: File) : ShortSeparator(model) {
    override fun split(samples: FloatArray): List<FloatArray> {
        val mix = HalfBandResampler.downsample(samples)
        // The dynamic export drops up to three trailing samples off stride. Pad only the graph input.
        val length = (mix.size + 3) / 4 * 4
        return infer(mix.copyOf(length), longArrayOf(1, length.toLong(), 2)) { streams ->
            // As in SepFormer, fit signed gains to the unpadded mix and reject degenerate pairs.
            val buffer = SeparationBuffer(mix)
            if (buffer.append(0, streams)) buffer.restore(samples.size) else emptyList()
        }
    }
}
