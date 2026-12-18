package com.kiku.pipeline.asr

/** Log probabilities over all supported languages from bounded, voiced mono 16 kHz PCM. */
interface SpokenLanguageId : AutoCloseable {
    fun scores(samples: FloatArray): Map<String, Double>
}
