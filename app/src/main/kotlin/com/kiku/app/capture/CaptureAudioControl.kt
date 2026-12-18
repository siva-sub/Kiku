// Platform boundaries catch OEM-thrown runtime exceptions and map them to named CaptureErrors; Error is not caught.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.capture

/**
 * The microphone and clock run policy shared by pause, mute and a recoverable read failure. Muting stops only
 * the microphone, so a private remark never reaches the tape; pausing stops both streams and pauses the timebase
 * so a resumed session neither counts the gap nor writes microphone audio while muted.
 */
internal class CaptureAudioControl(
    private val streams: CaptureStreams,
    private val clock: SessionTimebase
) {

    fun pause() {
        streams.stopMicrophone()
        streams.pauseRemote()
        clock.pause()
    }

    /** Starts the microphone only when it is allowed to run; the failure is returned for the session to name. */
    fun startMicrophone(muted: Boolean): Throwable? {
        if (muted) return null
        return try {
            streams.startMicrophone()
            null
        } catch (failure: Exception) {
            failure
        }
    }

    fun mute() = streams.stopMicrophone()

    /** A recoverable read failure is a pause; [SessionTimebase.stop] would freeze a clock resume cannot restart. */
    fun failRecoverably() = pause()
}
