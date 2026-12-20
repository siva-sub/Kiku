package com.kiku.app.player

import androidx.media3.common.PlaybackException
import com.kiku.app.audio.AudioVersion
import com.kiku.core.PlaybackCursor
import com.kiku.core.PlaybackState

internal data class PlaybackFailure(val message: String, val retryOriginal: Boolean = false)

/** Do not display decoder messages: even file read errors may include a private path. */
internal fun AudioVersion.playbackFailure(code: Int): PlaybackFailure {
    val outputFailure = when (code) {
        PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED -> true
        else -> false
    }
    return when {
        outputFailure -> PlaybackFailure("Check your speakers or headphones, then reopen the meeting.")
        this != AudioVersion.ORIGINAL -> PlaybackFailure(
            "$label audio could not be played. Switched to Original.", retryOriginal = true
        )
        else -> PlaybackFailure(originalError(code))
    }
}

private fun originalError(code: Int): String = when (code) {
    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "The recording file is missing."
    PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
    PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> "Kiku couldn’t read the recording file."
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE -> "The recording file is incomplete or damaged."
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ->
        "This device doesn’t support the recording format."
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FAILED -> "This device couldn’t decode the recording."
    else -> "Audio playback failed. Reopen the meeting to try again."
}

/** Keep seek and play requests made before inspection finishes, including when a copy fails to open. */
internal fun PlaybackCursor.changingSource(playerPositionMs: Long?, playWhenReady: Boolean): PlaybackCursor {
    val next = when {
        state == PlaybackState.ENDED -> PlaybackState.ENDED
        isPlaying || (playWhenReady && hasAudio) -> PlaybackState.PLAYING
        state == PlaybackState.READY -> PlaybackState.READY
        else -> PlaybackState.PAUSED
    }
    return copy(state = next, positionMs = playerPositionMs?.coerceAtLeast(0) ?: positionMs)
}
