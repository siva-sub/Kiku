package com.kiku.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackCursorTest {

    private val ready = PlaybackCursor(state = PlaybackState.READY, positionMs = 1_000, durationMs = 10_000)

    @Test
    fun `seeking after playback ends preserves the chosen turn on the next play`() {
        val ended = ready.copy(state = PlaybackState.ENDED, positionMs = 10_000)
        val selected = ended.seekTo(4_250)
        assertEquals(PlaybackState.PAUSED, selected.state)
        assertEquals(4_250L, selected.play().positionMs)
    }

    @Test
    fun `the decoder may still be preparing when the first seek arrives`() {
        val loading = ready.copy(durationMs = 0L)
        assertEquals(1_200L, loading.seekTo(1_200).positionMs)
        assertEquals(0L, loading.seekTo(-1).positionMs)
    }

    @Test
    fun `a seek is clamped to the session`() {
        assertEquals(0L, ready.seekTo(-500).positionMs)
        assertEquals(10_000L, ready.seekTo(99_000).positionMs)
        assertEquals(4_000L, ready.seekTo(4_000).positionMs)
    }

    @Test
    fun `a tick cannot run past the end`() {
        assertEquals(10_000L, ready.tick(10_001).positionMs)
    }

    @Test
    fun `playing after the end restarts from zero`() {
        val ended = ready.copy(state = PlaybackState.ENDED, positionMs = 10_000)
        val replayed = ended.play()
        assertEquals(PlaybackState.PLAYING, replayed.state)
        assertEquals(0L, replayed.positionMs)
    }

    @Test
    fun `no audio means play does nothing`() {
        val unavailable = PlaybackCursor(state = PlaybackState.UNAVAILABLE)
        assertFalse(unavailable.hasAudio)
        assertEquals(PlaybackState.UNAVAILABLE, unavailable.play().state)
        assertTrue(ready.hasAudio)
    }

    @Test
    fun `pausing only applies while playing`() {
        assertEquals(PlaybackState.PAUSED, ready.play().pause().state)
        assertEquals(PlaybackState.READY, ready.pause().state)
    }

    @Test
    fun `scrolling away stops the follow but keeps playing`() {
        val scrolled = ready.play().readerScrolled()
        assertTrue(scrolled.isPlaying)
        assertFalse(scrolled.following)
        assertTrue(scrolled.resumeFollowing().following)
    }

    @Test
    fun `progress is a safe fraction even with no duration`() {
        assertEquals(0f, PlaybackCursor(state = PlaybackState.READY).progress, 0.0001f)
        assertEquals(0.1f, ready.progress, 0.0001f) // 1 000 of 10 000
        assertEquals(1f, ready.seekTo(20_000).progress, 0.0001f)
    }

    @Test
    fun `a nonsensical cursor is rejected at construction`() {
        val bad = listOf(
            runCatching { PlaybackCursor(positionMs = -1) }.exceptionOrNull(),
            runCatching { PlaybackCursor(speed = 0f) }.exceptionOrNull(),
            runCatching { PlaybackCursor(durationMs = -1) }.exceptionOrNull()
        )
        assertTrue(bad.all { it is IllegalArgumentException })
    }
}
