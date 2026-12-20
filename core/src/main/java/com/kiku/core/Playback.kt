package com.kiku.core

/**
 * Session playback (docs/design/notes-ux.md): a reader reopens a meeting to hear what was actually said, so
 * playback is not a media player bolted on — it is the transcript's other half. Every line is a seek target and
 * one line is highlighted at a time.
 */
enum class PlaybackState {
    /** No audio for this session: an imported transcript, or a session recorded before audio was kept. */
    UNAVAILABLE,
    READY,
    PLAYING,
    PAUSED,
    ENDED
}

/**
 * Where playback is and what the transcript should do about it.
 *
 * [following] is the reader's intent, not the app's: it is true until they scroll away, and it goes back to
 * true only when they tap the jump-to-live pill. Auto-scroll that always wins is the single most complained
 * about behaviour in transcript readers, so the decision lives in the contract rather than in a scroll
 * callback somewhere in the UI.
 */
data class PlaybackCursor(
    val state: PlaybackState = PlaybackState.UNAVAILABLE,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val speed: Float = 1f,
    val following: Boolean = true
) {
    init {
        require(positionMs >= 0) { "position must not be negative" }
        require(durationMs >= 0) { "duration must not be negative" }
        require(speed > 0f) { "playback speed must be positive" }
    }

    val progress: Float
        get() = if (durationMs <= 0) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)

    val isPlaying: Boolean get() = state == PlaybackState.PLAYING
    val hasAudio: Boolean get() = state != PlaybackState.UNAVAILABLE

    /** Clamped: a seek past the end lands on the end rather than throwing at a controller boundary. */
    fun seekTo(ms: Long): PlaybackCursor {
        val position = ms.coerceIn(0, durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
        val leftEnd = state == PlaybackState.ENDED && position < durationMs
        return copy(positionMs = position, state = if (leftEnd) PlaybackState.PAUSED else state)
    }

    fun tick(positionMs: Long): PlaybackCursor = copy(positionMs = positionMs.coerceIn(0, durationMs))

    fun play(): PlaybackCursor = when (state) {
        PlaybackState.UNAVAILABLE -> this
        PlaybackState.ENDED -> copy(state = PlaybackState.PLAYING, positionMs = 0)
        else -> copy(state = PlaybackState.PLAYING)
    }

    fun pause(): PlaybackCursor =
        if (state == PlaybackState.PLAYING) copy(state = PlaybackState.PAUSED) else this

    /** The reader scrolled: stop moving the view under their finger, but keep playing. */
    fun readerScrolled(): PlaybackCursor = copy(following = false)

    /** The jump-to-live pill: follow again from here. */
    fun resumeFollowing(): PlaybackCursor = copy(following = true)

    fun atSpeed(speed: Float): PlaybackCursor = copy(speed = speed)
}

/** How one transcript line is drawn at a given playback position. */
enum class LineHighlight {
    /** The line being spoken right now. Exactly one line has this at any position. */
    ACTIVE,

    /** The line the reader tapped, or a citation they opened, while playback is elsewhere. */
    SELECTED,

    /** Behind the playhead: read, and quieter, so the eye finds the live edge. */
    READ,

    /** Ahead of the playhead. */
    UPCOMING
}
