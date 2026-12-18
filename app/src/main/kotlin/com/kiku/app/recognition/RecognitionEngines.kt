package com.kiku.app.recognition

import com.kiku.pipeline.asr.AsrSlot

/**
 * The seam between the platform's `RecognitionService` and Kiku's on-device ASR. The app's integration installs a
 * factory (the speech module owns the real slot); until then the service reports `ERROR_SERVER` instead of
 * pretending to transcribe. This is the same ASR port the rest of the pipeline uses, not a parallel interface.
 */
fun interface RecognitionEngineFactory {
    fun create(options: RecognitionOptions): AsrSlot
}

object RecognitionEngines {

    @Volatile
    private var factory: RecognitionEngineFactory? = null

    fun install(factory: RecognitionEngineFactory?) {
        this.factory = factory
    }

    fun isInstalled(): Boolean = factory != null

    fun create(options: RecognitionOptions): AsrSlot? = factory?.create(options)
}
