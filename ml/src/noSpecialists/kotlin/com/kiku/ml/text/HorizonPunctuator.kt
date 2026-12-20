package com.kiku.ml.text

import java.io.Closeable
import java.io.File

/** The alternate build has no compatible ONNX runtime; never report an unchanged turn as a result. */
@Suppress("UNUSED_PARAMETER")
class HorizonPunctuator(model: File, tokenizer: File) : Closeable {
    init {
        error(MESSAGE)
    }

    fun punctuate(text: String): String = error(MESSAGE)

    override fun close() = Unit

    private companion object {
        const val MESSAGE = "Rebuild with -Pkiku.specialists=true and without Moonshine"
    }
}
