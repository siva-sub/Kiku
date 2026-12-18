package com.kiku.app.capture

import android.util.Log
import com.kiku.core.Stream
import java.util.Locale

/**
 * The `KikuCapture` log contract from docs/design/android-api-contracts.md. Markers are content-free: levels and
 * state only, never transcript text, never a file path with a meeting title.
 */
object CaptureLog : CaptureDiagnostics {

    private const val TAG = "KikuCapture"

    override fun info(message: String) {
        Log.i(TAG, message)
    }

    override fun rms(stream: Stream, db: Double, elapsedSec: Long) {
        val key = if (stream == Stream.ME) "micRms" else "rms"
        Log.i(TAG, "$key=${formatDb(db)}dB t=${formatSeconds(elapsedSec)}s")
    }

    override fun silence(stream: Stream, silent: Boolean, platformSilenced: Boolean) {
        Log.i(TAG, "silence=${stream.name.lowercase()} silent=$silent platformSilenced=$platformSilenced")
    }

    override fun remoteStopped(stream: Stream, reason: String) {
        Log.i(TAG, "remote=STOPPED stream=${stream.name.lowercase()} reason=$reason")
    }

    override fun error(error: CaptureError) {
        val stream = error.stream?.name?.lowercase() ?: "session"
        Log.e(TAG, "error=${error.code} stream=$stream message=${error.message}")
    }

    fun playbackStarted(usageNames: String, uidCount: Int?) {
        Log.i(TAG, playbackStartLine(usageNames, uidCount))
    }

    /**
     * UID *count*, never the UIDs or package names: the marker must answer "was a filter applied?" without
     * becoming an app-usage dump. A null count is the platform's all-eligible filter (ADR-0030).
     */
    internal fun playbackStartLine(usageNames: String, uidCount: Int?): String =
        "playback=STARTED usage=$usageNames uids=${uidCount?.toString() ?: "all"}"

    fun playbackStopped(reason: String, elapsedSec: Long) {
        Log.i(TAG, "playback=STOPPED reason=$reason elapsed=${formatSeconds(elapsedSec)}s")
    }

    fun playbackError(reason: String) {
        Log.e(TAG, "playback=ERROR reason=$reason")
    }

    fun shizukuStatus(status: String) {
        Log.i(TAG, "shizuku=$status")
    }

    private fun formatDb(db: Double): String =
        if (db.isInfinite() || db.isNaN()) "-inf" else String.format(Locale.ROOT, "%.1f", db)

    private fun formatSeconds(seconds: Long): String =
        String.format(Locale.ROOT, "%.1f", seconds.toDouble())
}

/** Silent sink for JVM tests and for the probes that only need the state flow. */
object NoopDiagnostics : CaptureDiagnostics {
    override fun info(message: String) = Unit
    override fun rms(stream: Stream, db: Double, elapsedSec: Long) = Unit
    override fun silence(stream: Stream, silent: Boolean, platformSilenced: Boolean) = Unit
    override fun remoteStopped(stream: Stream, reason: String) = Unit
    override fun error(error: CaptureError) = Unit
}
