package com.kiku.app.player

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.ExoPlayer
import com.kiku.core.PlaybackCursor
import com.kiku.core.PlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * Playback for one session (ADR-0025: every transcript line is a seek target).
 *
 * ExoPlayer rather than MediaPlayer because a meeting is long: ExoPlayer handles a two-hour file, survives
 * interruptions, and reports position without the drift MediaPlayer has after a pause. The player owns nothing
 * about the transcript — [cursor] is the only thing the UI reads, and it is a pure value from `core` so the
 * highlight rules stay unit-tested while the decoder does as it likes.
 */
class SessionPlayer(context: Context, private val scope: CoroutineScope) {

    // Built on the caller's thread, which is the main thread: ExoPlayer requires it, and this class is created
    // from composition (remember { }) so there is exactly one per screen.
    private val player: ExoPlayer = ExoPlayer.Builder(context).build()

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            cursor = cursor.copy(
                state = when {
                    isPlaying -> PlaybackState.PLAYING
                    player.playbackState == Player.STATE_ENDED -> PlaybackState.ENDED
                    cursor.state == PlaybackState.UNAVAILABLE -> PlaybackState.UNAVAILABLE
                    else -> PlaybackState.PAUSED
                }
            )
            if (!isPlaying) ticker?.cancel()
        }

        override fun onPlaybackStateChanged(state: Int) {
            when (state) {
                Player.STATE_READY -> {
                    val duration = player.duration.orZero().takeIf { it > 0 } ?: cursor.durationMs
                    if (cursor.state == PlaybackState.UNAVAILABLE) {
                        cursor = cursor.copy(state = PlaybackState.READY, durationMs = duration)
                    } else {
                        cursor = cursor.copy(durationMs = duration)
                    }
                }
                Player.STATE_ENDED -> {
                    ticker?.cancel()
                    cursor = cursor.copy(state = PlaybackState.ENDED)
                }
                else -> Unit
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            // The message can carry a path, so the UI gets a content-free sentence instead.
            playbackError = "The audio for this session could not be played."
            ticker?.cancel()
            cursor = PlaybackCursor(state = PlaybackState.UNAVAILABLE, durationMs = cursor.durationMs)
        }
    }

    var cursor by mutableStateOf(PlaybackCursor(state = PlaybackState.UNAVAILABLE))
        private set

    var playbackError by mutableStateOf<String?>(null)
        private set

    private var ticker: Job? = null

    // Registered after both fields exist, so the listener can read `player` without a lazy or lateinit dance.
    init {
        player.addListener(listener)
    }

    /**
     * Loads one session's audio. A second call replaces the first completely: ticker, media, position and
     * error. Absent audio is a supported state, not an error — imported sessions have none.
     */
    fun load(file: File?, durationHintMs: Long) {
        ticker?.cancel()
        player.stop()
        player.clearMediaItems()
        playbackError = null
        if (file == null || !file.exists()) {
            cursor = PlaybackCursor(state = PlaybackState.UNAVAILABLE, durationMs = durationHintMs)
            return
        }
        player.setMediaItem(MediaItem.fromUri(file.toURI().toString()))
        player.prepare()
        cursor = PlaybackCursor(state = PlaybackState.READY, durationMs = durationHintMs)
    }

    fun play() {
        if (cursor.state == PlaybackState.UNAVAILABLE) return
        if (cursor.state == PlaybackState.ENDED) {
            player.seekTo(0)
            cursor = cursor.copy(positionMs = 0)
        }
        player.play()
        cursor = cursor.play()
        startTicker()
    }

    fun pause() {
        player.pause()
        cursor = cursor.pause()
        ticker?.cancel()
    }

    fun toggle() = if (cursor.isPlaying) pause() else play()

    /** A transcript line, a citation, or a scrub: all three are the same operation with the same clamping. */
    fun seekTo(positionMs: Long) {
        if (cursor.state == PlaybackState.UNAVAILABLE) return
        val clamped = positionMs.coerceIn(0, cursor.durationMs.takeIf { it > 0 } ?: positionMs)
        player.seekTo(clamped)
        // Cursor owns the highlight even while paused; the next tick reconciles with the decoder.
        cursor = cursor.seekTo(clamped)
    }

    fun setSpeed(speed: Float) {
        val safe = speed.coerceIn(0.5f, 2f)
        player.playbackParameters = PlaybackParameters(safe)
        cursor = cursor.atSpeed(safe)
    }

    fun readerScrolled() {
        cursor = cursor.readerScrolled()
    }

    fun resumeFollowing() {
        cursor = cursor.resumeFollowing()
    }

    fun release() {
        ticker?.cancel()
        player.release()
    }

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (isActive && cursor.isPlaying) {
                cursor = cursor.tick(player.currentPosition)
                // 200 ms is fast enough that a highlighted line matches the voice, and slow enough that a
                // long transcript is not recomposed sixty times a second.
                delay(TICK_MS)
            }
        }
    }

    private fun Long?.orZero(): Long = this?.takeIf { it > 0 } ?: 0L

    private companion object {
        const val TICK_MS = 200L
    }
}
