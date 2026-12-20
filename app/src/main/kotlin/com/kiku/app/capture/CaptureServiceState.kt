package com.kiku.app.capture

/**
 * The service's single-owner lifecycle gate. Prepare and every terminal path (stop, cancel, a failed commit and
 * onDestroy) ask this gate for the right to touch the session; only the winner tears it down, so tapes are never
 * closed from two threads. A generation token rejects a finished session's late callbacks before they can
 * overwrite a new session's state.
 */
internal class CaptureServiceState {

    private val lock = Any()
    private var mode = Mode.IDLE
    private var generation = 0L

    /** Claims a prepare; the returned token must be handed to the session callback so stale callbacks fail. */
    fun beginPrepare(): PrepareClaim = synchronized(lock) {
        when (mode) {
            Mode.IDLE -> {
                mode = Mode.PREPARING
                PrepareClaim.Started(++generation)
            }
            Mode.PREPARING -> PrepareClaim.Rejected(
                CaptureErrorCode.INTERNAL,
                "a session is already being prepared"
            )
            Mode.ACTIVE -> PrepareClaim.Rejected(CaptureErrorCode.INTERNAL, "a session is already prepared")
            Mode.FINALIZING -> PrepareClaim.Rejected(
                CaptureErrorCode.SERVICE_UNAVAILABLE,
                "previous session is finalizing"
            )
        }
    }

    fun finishPrepare() = synchronized(lock) {
        if (mode == Mode.PREPARING) mode = Mode.ACTIVE
    }

    /** A failed prepare never produced a visible session; return to idle and reject its late callbacks. */
    fun abandonPrepare() = synchronized(lock) {
        if (mode == Mode.PREPARING) {
            mode = Mode.IDLE
            generation++
        }
    }

    /** An early reader failure has already released its tapes; claim exactly that prepared session. */
    fun claimFailedPrepare(token: Long): Boolean = synchronized(lock) {
        mode == Mode.ACTIVE && generation == token && beginTeardown()
    }

    /** True for the one caller that must tear the session down; every other caller must do nothing. */
    fun beginTeardown(): Boolean = synchronized(lock) {
        if (mode == Mode.PREPARING || mode == Mode.FINALIZING) return false
        mode = Mode.FINALIZING
        generation++
        true
    }

    fun finishTeardown() = synchronized(lock) {
        if (mode == Mode.FINALIZING) {
            mode = Mode.IDLE
            generation++
        }
    }

    fun isTearingDown(): Boolean = synchronized(lock) { mode == Mode.FINALIZING }

    /** A callback belongs to the current session only while that session is prepared/active and not tearing down. */
    fun accepts(token: Long): Boolean = synchronized(lock) {
        (mode == Mode.PREPARING || mode == Mode.ACTIVE) && token == generation
    }

    sealed interface PrepareClaim {
        data class Started(val token: Long) : PrepareClaim
        data class Rejected(val code: CaptureErrorCode, val message: String) : PrepareClaim
    }

    private enum class Mode { IDLE, PREPARING, ACTIVE, FINALIZING }
}
