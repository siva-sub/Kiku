package com.kiku.app.controller

import com.kiku.app.capture.CaptureState
import com.kiku.core.Evidence
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Suggestion
import com.kiku.core.SuggestionDecision
import com.kiku.core.SuggestionKind
import com.kiku.core.TriggerKind
import com.kiku.core.Utterance
import com.kiku.pipeline.asr.SpeechProgress
import com.kiku.pipeline.asr.SpeechStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveOverlayProjectionTest {
    @Test fun approvalNoticeHasNoMeetingContentAndYieldsToCaptureWarnings() {
        val pending = AppSnapshot(liveSessionId = "s", aiEnabled = true,
            pendingEgressRole = com.kiku.pipeline.gateway.Role.SUGGESTIONS, egressDescription = "secret")
        fun projection(s: AppSnapshot, warn: Boolean = false) = LiveOverlayProjection.project(
            s, CaptureState(), LiveOverlayPreferences(true, false), appVisible = false,
            overlayAccess = SurfaceAccess.GRANTED, notificationAvailable = true,
            notice = controlsUnavailableNotice.takeIf { warn }
        )
        assertEquals("Open Kiku to approve live prompts", projection(pending).notice?.text)
        assertEquals(controlsUnavailableNotice, projection(pending, true).notice)
        assertEquals(null, projection(pending.copy(aiEnabled = false)).notice)
        assertEquals(null, projection(pending.copy(importingAudio = true)).notice)
    }

    @Test fun pendingAudioRespectsPreviewPrivacyAndYieldsToNewSpeech() {
        val step = SpeechProgress("s/1", 0, "Earlier words", SpeechStage.SEPARATING)
        val state = AppSnapshot(liveSessionId = "s", pendingSpeech = listOf(step))
        fun preview(snapshot: AppSnapshot, enabled: Boolean = true) = LiveOverlayProjection.project(
            snapshot, CaptureState(), LiveOverlayPreferences(true, enabled), appVisible = false,
            overlayAccess = SurfaceAccess.GRANTED, notificationAvailable = false
        ).transcriptLines
        assertTrue(preview(state, false).isEmpty())
        assertTrue(preview(state.copy(importingAudio = true)).isEmpty())
        assertTrue(preview(state.copy(pendingSpeech = listOf(step.copy(text = "")))).isEmpty())
        assertEquals("Overlap · Separating voices", preview(state).single().speaker)
        val active = state.previewSpeech(Stream.ME, "s/2", "New speech")
            .previewSpeech(Stream.THEM, "s/3", "System speech")
        assertTrue(preview(active, false).isEmpty())
        assertEquals("Earlier words\nNew speech\nSystem speech", preview(active).single().text)
        assertEquals("Earlier words\nNew speech", preview(active.commitSpeech(emptyList(), "s/3")).single().text)
    }

    private fun utterance(id: String, text: String) = Utterance(
        id = id,
        sessionId = "session-a",
        stream = Stream.THEM,
        speaker = SpeakerLabel.Them,
        text = text,
        startMs = 0,
        endMs = 100
    )

    private fun suggestion() = Suggestion(
        id = "suggestion-a",
        kind = SuggestionKind.SURFACE,
        angle = "angle",
        text = "first line\nsecond line",
        evidence = listOf(Evidence("notes.md", "header", "evidence", 0.9)),
        decision = SuggestionDecision(true, 0.9, 0.8, 0.7, 0.6, "reason", TriggerKind.QUESTION),
        shownAtMs = 1_000
    )

    @Test
    fun `the projection reads only live snapshot fields and keeps both preferences off by default`() {
        val snapshot = AppSnapshot(
            liveSessionId = "session-a",
            phase = SessionPhase.RECORDING,
            elapsedMs = 2_000,
            micLevel = 1.4f,
            remoteLevel = -0.5f,
            transcript = listOf(utterance("u1", "hello")),
            suggestions = listOf(suggestion())
        )

        val state = LiveOverlayProjection.project(
            snapshot = snapshot,
            capture = CaptureState(sessionId = "session-a", micSilent = true, remoteSilent = true),
            preferences = LiveOverlayPreferences(),
            appVisible = true,
            overlayAccess = SurfaceAccess.GRANTED,
            notificationAvailable = true
        )

        assertEquals("session-a", state.sessionId)
        assertEquals(2_000L, state.elapsedMs)
        assertEquals(1f, state.micLevel, 0f)
        assertEquals(0f, state.systemLevel, 0f)
        assertTrue(state.micSilent)
        assertTrue(state.systemSilent)
        assertFalse(state.floatingControlsEnabled)
        assertFalse(state.previewEnabled)
        assertNull(state.suggestion?.previewLine)
        assertTrue(state.appVisible)
        assertTrue(state.notificationAvailable)
        assertEquals(SurfaceAccess.GRANTED, state.overlayAccess)
        assertEquals(SurfaceModelHealth.NOT_CHECKED, state.modelHealth)
        assertTrue(state.transcriptLines.isEmpty())
    }

    @Test
    fun `AI off removes even a stale suggestion but keeps opted in transcript previews`() {
        val state = LiveOverlayProjection.project(
            snapshot = AppSnapshot(
                liveSessionId = "session-a", phase = SessionPhase.RECORDING, aiEnabled = false,
                transcript = listOf(utterance("u1", "hello")), suggestions = listOf(suggestion())
            ),
            capture = CaptureState(),
            preferences = LiveOverlayPreferences(floatingControlsEnabled = true, previewEnabled = true),
            appVisible = false, overlayAccess = SurfaceAccess.GRANTED, notificationAvailable = true
        )
        assertNull(state.suggestion)
        assertEquals(listOf("u1"), state.transcriptLines.map { it.id })
        assertFalse(state.accepts(LiveSurfaceAction.OpenAsk("session-a")))
        assertFalse(state.accepts(LiveSurfaceAction.AskQuick("session-a", QuickAsk.RISKS)))
        assertFalse(state.accepts(LiveSurfaceAction.OpenCitations("session-a", "old")))
        assertTrue(state.accepts(LiveSurfaceAction.TogglePause("session-a")))
        assertTrue(state.accepts(LiveSurfaceAction.Stop("session-a")))
    }

    @Test
    fun `bridge rechecks AI policy after the panel was drawn`() {
        val snapshot = AppSnapshot(liveSessionId = "session-a", phase = SessionPhase.RECORDING, aiEnabled = false)
        assertFalse(bridgeAccepts(LiveSurfaceAction.AskQuick("session-a", QuickAsk.SUMMARY), snapshot))
        assertTrue(bridgeAccepts(LiveSurfaceAction.Stop("session-a"), snapshot))
    }

    @Test
    fun `importing a file exposes neither a recorder nor prompt data even with previews on`() {
        val importing = AppSnapshot(
            liveSessionId = "session-a", phase = SessionPhase.RECORDING, importingAudio = true,
            transcript = listOf(utterance("u1", "file content")), provisional = "in progress",
            suggestions = listOf(suggestion())
        )
        val state = LiveOverlayProjection.project(
            importing, CaptureState(), LiveOverlayPreferences(true, true),
            appVisible = false, overlayAccess = SurfaceAccess.GRANTED, notificationAvailable = false
        )

        assertFalse(state.isCaptureActive)
        assertFalse(controlsFallback(state, overlayWindowVisible = false).pauseCapture)
        assertEquals(FloatingHostAction.DETACH, floatingHostAction(state, false, true, false))
        assertNull(state.suggestion)
        assertTrue(state.transcriptLines.isEmpty())
        listOf(
            LiveSurfaceAction.ToggleMute("session-a"), LiveSurfaceAction.TogglePause("session-a"),
            LiveSurfaceAction.Stop("session-a"), LiveSurfaceAction.OpenAsk("session-a"),
            LiveSurfaceAction.AskQuick("session-a", QuickAsk.DECISIONS)
        ).forEach { action ->
            assertFalse(state.accepts(action))
            assertFalse(bridgeAccepts(action, importing))
        }
    }

    @Test
    fun `only the latest card is projected with metadata but no content by default`() {
        val newest = suggestion().copy(id = "new", isAskResult = true)
        val bubble = requireNotNull(projectCards(listOf(newest, suggestion())).suggestion)
        assertEquals(2, bubble.unreadCount)
        assertEquals(TriggerKind.QUESTION, bubble.trigger)
        assertTrue(bubble.isAskResult)
        assertNull(bubble.previewLine)
        assertFalse(bubble.toString().contains("reason"))
        assertFalse(bubble.toString().contains("notes.md"))
    }

    @Test
    fun `read counts change only for viewed cards and reset on session or AI changes`() {
        val s1 = suggestion()
        val s2 = s1.copy(id = "new")
        val s3 = s1.copy(id = "newer")
        val snapshot = AppSnapshot(liveSessionId = "session-a", phase = SessionPhase.RECORDING,
            suggestions = listOf(s2, s1))
        val read = LiveOverlayReads()
        assertEquals(2, read.unreadCount(snapshot))
        assertFalse(read.open(snapshot, s1.id, all = true))
        assertEquals(2, read.unreadCount(snapshot))
        assertTrue(read.open(snapshot, s2.id, all = false))
        assertEquals(1, read.unreadCount(snapshot))
        assertTrue(read.latestSeen(snapshot))
        assertFalse(read.latestSeen(snapshot.copy(suggestions = listOf(s3, s2, s1))))
        assertEquals(1, read.unreadCount(snapshot.copy(suggestions = listOf(s1))))
        assertTrue(read.open(snapshot, s2.id, all = true))
        assertFalse(read.open(snapshot, s2.id, all = true))
        assertEquals(0, read.unreadCount(snapshot))
        assertEquals(1, read.unreadCount(snapshot.copy(suggestions = listOf(s3, s2, s1))))
        assertEquals(2, read.unreadCount(snapshot.copy(liveSessionId = "session-b")))
        read.open(snapshot, s2.id, all = true)
        assertEquals(0, read.unreadCount(snapshot.copy(aiEnabled = false)))
        assertEquals(2, read.unreadCount(snapshot))
    }

    @Test
    fun `preview and dismiss are local commands bound to the current AI card and active recording`() {
        val current = suggestion()
        val snapshot = AppSnapshot(liveSessionId = "session-a", phase = SessionPhase.RECORDING,
            suggestions = listOf(current))
        val read = LiveSurfaceAction.ReadPrompt("session-a", current.id)
        val dismiss = LiveSurfaceAction.DismissPrompt("session-a", current.id)
        assertFalse(projectCards(listOf(current)).accepts(read))
        assertTrue(projectCards(listOf(current)).accepts(dismiss))
        listOf(read, dismiss).forEach { action ->
            assertNull(navigationFor(action, "session-a"))
            assertTrue(projectCards(listOf(current), preview = true).accepts(action))
            assertTrue(bridgeAccepts(action, snapshot))
            assertFalse(bridgeAccepts(action, snapshot.copy(liveSessionId = "another")))
            assertFalse(bridgeAccepts(action, snapshot.copy(phase = SessionPhase.STOPPING)))
            assertFalse(bridgeAccepts(action, snapshot.copy(suggestions = listOf(current.copy(id = "new")))))
            assertFalse(bridgeAccepts(action, snapshot.copy(aiEnabled = false)))
            assertFalse(bridgeAccepts(action, snapshot.copy(importingAudio = true)))
        }
    }

    @Test
    fun `the bubble targets the newest live card rather than the oldest retained card`() {
        val newest = suggestion().copy(id = "newest", text = "latest card")
        val state = projectCards(listOf(newest, suggestion()), preview = true)

        assertEquals("newest", state.suggestion?.id)
        assertEquals("latest card", state.suggestion?.previewLine)
    }

    @Test
    fun `the preview is bounded even when the entire answer fits one source line`() {
        val long = suggestion().copy(text = "a".repeat(4_000))
        val preview = requireNotNull(projectCards(listOf(long), preview = true).suggestion?.previewLine)
        assertTrue(preview.length <= 320)
        assertTrue(preview.endsWith("…"))
    }

    private fun projectCards(cards: List<Suggestion>, preview: Boolean = false) = LiveOverlayProjection.project(
        snapshot = AppSnapshot(liveSessionId = "session-a", phase = SessionPhase.RECORDING, suggestions = cards),
        capture = CaptureState(sessionId = "session-a"),
        preferences = LiveOverlayPreferences(floatingControlsEnabled = true, previewEnabled = preview),
        appVisible = false, overlayAccess = SurfaceAccess.GRANTED, notificationAvailable = true
    )

    @Test
    fun `an enabled preview carries only the first suggestion line`() {
        val state = LiveOverlayProjection.project(
            snapshot = AppSnapshot(liveSessionId = "session-a", suggestions = listOf(suggestion())),
            capture = CaptureState(),
            preferences = LiveOverlayPreferences(floatingControlsEnabled = true, previewEnabled = true),
            appVisible = false,
            overlayAccess = SurfaceAccess.GRANTED,
            notificationAvailable = false
        )

        assertEquals("first line", state.suggestion?.previewLine)
        assertEquals(1, state.suggestion?.evidenceCount)
    }

    @Test
    fun `a long pending preview cannot push the next speaker off the surface`() {
        val row = LiveOverlayProjection.project(
            snapshot = AppSnapshot(liveSessionId = "session-a", speechDrafts = mapOf(
                com.kiku.core.Stream.ME to SpeechDraft("a", "old words ".repeat(50) + "finish"),
                com.kiku.core.Stream.THEM to SpeechDraft("b", "then we agreed"))),
            capture = CaptureState(),
            preferences = LiveOverlayPreferences(floatingControlsEnabled = true, previewEnabled = true),
            appVisible = false, overlayAccess = SurfaceAccess.GRANTED, notificationAvailable = false
        ).transcriptLines.single()
        assertTrue(row.text.length <= 120)
        assertTrue(row.text.endsWith("finish\nthen we agreed"))
    }

    @Test
    fun `the transcript is bounded and may carry one provisional line`() {
        val state = LiveOverlayProjection.project(
            snapshot = AppSnapshot(
                liveSessionId = "session-a",
                transcript = listOf(
                    utterance("u1", "one"),
                    utterance("u2", "two"),
                    utterance("u3", "three"),
                    utterance("u4", "four")
                ),
                provisional = "five"
            ),
            capture = CaptureState(),
            preferences = LiveOverlayPreferences(floatingControlsEnabled = true, previewEnabled = true),
            appVisible = false,
            overlayAccess = SurfaceAccess.GRANTED,
            notificationAvailable = false
        )

        assertEquals(listOf("u3", "u4", "provisional:session-a"), state.transcriptLines.map { it.id })
        assertEquals(1, state.transcriptLines.count { it.provisional })
        assertEquals("Draft", state.transcriptLines.last().speaker)
    }

    @Test
    fun `opted in previews ignore dropped or unrelated turns from a stale snapshot`() {
        val state = LiveOverlayProjection.project(
            AppSnapshot(liveSessionId = "session-a", phase = SessionPhase.RECORDING, transcript = listOf(
                utterance("current", "current"),
                utterance("stale", "wrong meeting").copy(sessionId = "previous"),
                utterance("dropped", "removed").copy(droppedReason = "noise")
            )),
            CaptureState(), LiveOverlayPreferences(true, true),
            appVisible = false, overlayAccess = SurfaceAccess.GRANTED, notificationAvailable = true
        )
        assertEquals(listOf("current"), state.transcriptLines.map { it.id })
    }

    @Test
    fun `stream silence belongs only to the matching capture session`() {
        val stale = LiveOverlayProjection.project(
            snapshot = AppSnapshot(liveSessionId = "session-a"),
            capture = CaptureState(sessionId = "session-b", micSilent = true, remoteSilent = true),
            preferences = LiveOverlayPreferences(),
            appVisible = false,
            overlayAccess = SurfaceAccess.GRANTED,
            notificationAvailable = false
        )

        assertFalse(stale.micSilent)
        assertFalse(stale.systemSilent)
    }

    @Test
    fun `an injected model health is the only way the surface claims readiness`() {
        val state = LiveOverlayProjection.project(
            snapshot = AppSnapshot(liveSessionId = "session-a"),
            capture = CaptureState(),
            preferences = LiveOverlayPreferences(),
            appVisible = false,
            overlayAccess = SurfaceAccess.GRANTED,
            notificationAvailable = false,
            modelHealth = SurfaceModelHealth.READY
        )

        assertEquals(SurfaceModelHealth.READY, state.modelHealth)
    }
}
