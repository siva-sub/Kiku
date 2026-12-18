package com.kiku.app.capture

import com.kiku.core.Stream
import java.io.IOException

/** Maps platform exceptions to the exact reason the UI and the meeting file must show (ADR-0003). */
internal object CaptureErrors {

    fun from(failure: Throwable, stream: Stream): CaptureError {
        val code = when (failure) {
            is CaptureSourceException -> failure.code
            is IOException -> CaptureErrorCode.OUTPUT_UNAVAILABLE
            is SecurityException -> CaptureErrorCode.RECORD_AUDIO_PERMISSION
            else -> if (stream == Stream.ME) CaptureErrorCode.MIC_READ_FAILED else CaptureErrorCode.SHIZUKU_DIED
        }
        return CaptureError(code, failure.message ?: code.name, stream)
    }

    fun internal(message: String): CaptureError =
        CaptureError(CaptureErrorCode.INTERNAL, message)
}
