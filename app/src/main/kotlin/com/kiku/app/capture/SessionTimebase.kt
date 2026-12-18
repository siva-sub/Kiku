package com.kiku.app.capture

/**
 * The common timebase for both capture streams (ADR-0002): one monotonic counter, paused when the session is
 * paused, converted to 16 kHz sample indices. The microphone and the playback stream are indexed against this,
 * so a stream that started late is padded rather than shifted, and the elapsed timer never counts a paused minute.
 *
 * [nowNanos] is injected so the arithmetic is unit tested on the JVM; production passes
 * `SystemClock.elapsedRealtimeNanos`, which also advances across deep sleep.
 */
class SessionTimebase(private val nowNanos: () -> Long) {

    private var startedAtNanos = -1L
    private var pausedAtNanos = -1L
    private var stoppedAtNanos = -1L
    private var pausedTotalNanos = 0L

    val isStarted: Boolean get() = startedAtNanos >= 0

    val isRunning: Boolean get() = isStarted && stoppedAtNanos < 0 && pausedAtNanos < 0

    @Synchronized
    fun start() {
        if (isStarted) return
        startedAtNanos = nowNanos()
        stoppedAtNanos = -1L
        pausedAtNanos = -1L
        pausedTotalNanos = 0L
    }

    @Synchronized
    fun pause() {
        if (!isStarted || stoppedAtNanos >= 0 || pausedAtNanos >= 0) return
        pausedAtNanos = nowNanos()
    }

    @Synchronized
    fun resume() {
        if (pausedAtNanos < 0 || stoppedAtNanos >= 0) return
        pausedTotalNanos += nowNanos() - pausedAtNanos
        pausedAtNanos = -1L
    }

    /** Freezes the counter. The final elapsed value stays readable for the session result. */
    @Synchronized
    fun stop() {
        if (!isStarted || stoppedAtNanos >= 0) return
        stoppedAtNanos = if (pausedAtNanos >= 0) pausedAtNanos else nowNanos()
    }

    @Synchronized
    fun elapsedNanos(): Long {
        if (!isStarted) return 0
        val end = when {
            stoppedAtNanos >= 0 -> stoppedAtNanos
            pausedAtNanos >= 0 -> pausedAtNanos
            else -> nowNanos()
        }
        return (end - startedAtNanos - pausedTotalNanos).coerceAtLeast(0)
    }

    fun elapsedMs(): Long = elapsedNanos() / 1_000_000L

    /** Position in the common 16 kHz sample index, truncated so two streams never disagree about a sample. */
    fun samples(): Long = elapsedNanos() * CaptureAudio.SAMPLE_RATE_HZ / 1_000_000_000L
}
