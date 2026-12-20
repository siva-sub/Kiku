package com.kiku.app.player

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.ExoPlayer
import com.kiku.app.audio.AudioCopies
import com.kiku.app.audio.AudioVersion
import com.kiku.app.audio.AudioVersions
import com.kiku.app.audio.cleanSavedAudio
import com.kiku.core.PlaybackCursor
import com.kiku.core.PlaybackState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Playback for one session (ADR-0025: every transcript line is a seek target).
 *
 * ExoPlayer rather than MediaPlayer because a meeting is long: ExoPlayer handles a two-hour file, survives
 * interruptions, and reports position without the drift MediaPlayer has after a pause. The player owns nothing
 * about the transcript — [cursor] is the only thing the UI reads, and it is a pure value from `core` so the
 * highlight rules stay unit-tested while the decoder does as it likes.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SessionPlayer(
    context: Context,
    private val scope: CoroutineScope,
    private val processAudio: suspend (suspend () -> Unit) -> Unit = { it() }
) {

    // Built on the caller's thread, which is the main thread: ExoPlayer requires it, and this class is created
    // from composition (remember { }) so there is exactly one per screen.
    private val audition = AuditionProcessor()
    private val player = ExoPlayer.Builder(context, ListeningRenderers(context, audition)).build()
    internal var listening by mutableStateOf(ListenTrack.BOTH)
        private set

    internal fun listen(track: ListenTrack) {
        if (track == listening || audioVersions == null) return
        listening = track
        audition.track = track
        selectAudio(selectedAudio) // Flush queued stereo audio at the existing cursor.
    }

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
            if (isPlaying) startTicker() else ticker?.cancel()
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
            ticker?.cancel()
            val failure = selectedAudio.playbackFailure(error.errorCode)
            if (failure.retryOriginal) {
                selectAudio(AudioVersion.ORIGINAL)
            } else {
                cursor = cursor.copy(state = PlaybackState.UNAVAILABLE)
            }
            playbackError = failure.message
        }
    }

    var cursor by mutableStateOf(PlaybackCursor(state = PlaybackState.UNAVAILABLE))
        private set

    var playbackError by mutableStateOf<String?>(null)
        private set

    private var ticker: Job? = null
    private val appContext = context.applicationContext
    private var inspectCopies: Job? = null
    private var cleanup: Job? = null
    private val percent = MutableStateFlow<Int?>(null)
    internal val cleanupProgress = percent.asStateFlow()
    internal var audioVersions by mutableStateOf<AudioVersions?>(null)
        private set
    internal var selectedAudio by mutableStateOf(AudioVersion.ORIGINAL)
        private set
    internal var processingAudio by mutableStateOf<AudioVersion?>(null)
        private set
    internal var cleanupError by mutableStateOf<String?>(null)
        private set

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
        inspectCopies?.cancel()
        cancelCleanup()
        audioVersions = null
        listening = ListenTrack.BOTH
        audition.track = ListenTrack.BOTH
        selectedAudio = AudioVersion.ORIGINAL
        cleanupError = null
        player.pause()
        player.stop()
        player.clearMediaItems()
        player.playbackParameters = PlaybackParameters.DEFAULT
        playbackError = null
        if (file == null) {
            cursor = PlaybackCursor(state = PlaybackState.UNAVAILABLE, durationMs = durationHintMs)
            return
        }
        // Prepare only the preferred file. Starting the original first races the saved capture policy.
        cursor = PlaybackCursor(state = PlaybackState.READY, durationMs = durationHintMs)
        inspectCopies = scope.launch {
            val copies = try {
                withContext(Dispatchers.IO) { AudioCopies(file).versions() }
            } catch (_: java.io.IOException) {
                AudioVersions(file)
            }
            if (!isActive) return@launch
            audioVersions = copies
            selectAudio(copies.preferred)
            if ((copies.noiseSuppression || copies.personalMic) && copies.cleaned == null) {
                cleanupError = "Cleaned audio unavailable. Original retained."
            }
        }
    }

    /** Compare at the current sample time without losing playback speed or the reader’s follow choice. */
    internal fun selectAudio(version: AudioVersion) {
        val versions = audioVersions ?: return
        val file = versions.file(version) ?: return
        val next = cursor.changingSource(if (player.isPlaying) player.currentPosition else null, player.playWhenReady)
        ticker?.cancel()
        player.pause()
        playbackError = null
        cursor = next
        selectedAudio = version
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)), next.positionMs)
        player.prepare()
        if (next.isPlaying) play()
    }

    @Suppress("TooGenericExceptionCaught") // MediaCodec exceptions may contain paths or private metadata.
    internal fun cleanAudio(version: AudioVersion) {
        val versions = audioVersions ?: return
        if (cleanup?.isCompleted == false || versions.file(version) != null) return
        if (version == AudioVersion.ROOM && !versions.canRecoverRoom) return
        cleanupError = null
        processingAudio = version
        percent.value = 0
        cleanup = scope.launch {
            try {
                processAudio {
                    audioVersions = cleanSavedAudio(appContext, versions.original, version) { percent.value = it }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                val action = when (version) {
                    AudioVersion.ENHANCED -> "enhance"
                    AudioVersion.ROOM -> "recover room"
                    else -> "clean"
                }
                cleanupError = "Could not $action audio. Check free space. The original is unchanged."
            } finally {
                percent.value = null
                processingAudio = null
            }
        }
    }

    internal fun cancelCleanup() {
        cleanup?.cancel()
    }

    fun play() {
        if (cursor.state == PlaybackState.UNAVAILABLE) return
        if (audioVersions == null) {
            cursor = cursor.play()
            return
        }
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
        val target = cursor.seekTo(positionMs)
        // A seek from ENDED must not restart playback until the reader presses Play.
        if (cursor.state == PlaybackState.ENDED) player.pause()
        if (audioVersions != null) player.seekTo(target.positionMs)
        cursor = target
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
        inspectCopies?.cancel()
        cancelCleanup()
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
