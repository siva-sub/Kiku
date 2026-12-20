package com.kiku.app.player

import androidx.media3.common.PlaybackException
import com.kiku.app.audio.AudioVersion
import com.kiku.core.PlaybackCursor
import com.kiku.core.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSourceTest {
    private val cursor = PlaybackCursor(PlaybackState.PAUSED, 700, 3_000, speed = 1.5f, following = false)

    @Test fun `a copy failure retries Original once and identifies which copy failed`() {
        for (version in AudioVersion.entries - AudioVersion.ORIGINAL) {
            val failure = version.playbackFailure(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED)
            assertTrue(failure.retryOriginal)
            assertTrue(failure.message.contains(version.label))
            assertTrue(failure.message.contains(AudioVersion.ORIGINAL.label))
        }
        val original = AudioVersion.ORIGINAL.playbackFailure(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED)
        assertFalse(original.retryOriginal)
    }

    @Test fun `output errors do not change recordings and differ from missing or unreadable files`() {
        val output = AudioVersion.CLEANED.playbackFailure(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED)
        val missing = AudioVersion.ORIGINAL.playbackFailure(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        val denied = AudioVersion.ORIGINAL.playbackFailure(PlaybackException.ERROR_CODE_IO_NO_PERMISSION)
        val unsupported = AudioVersion.ORIGINAL.playbackFailure(
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
        )
        assertFalse(output.retryOriginal)
        assertNotEquals(output.message, missing.message)
        assertNotEquals(missing.message, denied.message)
        assertNotEquals(output.message, unsupported.message)
        assertNotEquals(unsupported.message, denied.message)
    }

    @Test fun `source changes preserve play intent at the decoder position and leave paused seeks alone`() {
        assertEquals(cursor.play().copy(positionMs = 798), cursor.play().changingSource(798, playWhenReady = true))
        assertEquals(cursor, cursor.changingSource(null, playWhenReady = false))
        assertEquals(cursor.play(), cursor.changingSource(null, playWhenReady = true))
    }

    @Test fun `play and seek before initial audio inspection survive selecting the preferred source`() {
        val requested = cursor.copy(state = PlaybackState.READY).seekTo(900).play()
        assertEquals(requested, requested.changingSource(null, playWhenReady = false))
    }

    @Test fun `switching at the end still lets play restart at zero rather than playing the last frame`() {
        val ended = cursor.copy(state = PlaybackState.ENDED, positionMs = 3_000)
        val after = ended.changingSource(null, playWhenReady = true)
        assertEquals(ended, after)
        assertEquals(0L, after.play().positionMs)
    }
}
