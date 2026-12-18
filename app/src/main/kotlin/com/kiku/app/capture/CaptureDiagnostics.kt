package com.kiku.app.capture

import com.kiku.core.Stream

/**
 * Content-free diagnostics (CODING_STANDARDS.md privacy rules). The `KikuCapture` markers are part of the
 * device-contract surface (docs/design/android-api-contracts.md), not a debugging nicety.
 */
interface CaptureDiagnostics {
    fun info(message: String)
    fun rms(stream: Stream, db: Double, elapsedSec: Long)
    fun silence(stream: Stream, silent: Boolean, platformSilenced: Boolean)
    fun remoteStopped(stream: Stream, reason: String)
    fun error(error: CaptureError)
}
