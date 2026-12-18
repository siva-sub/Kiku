package com.kiku.app.controller

import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.chat.ChatCitation
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.session.SessionTrash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MeetingLinkTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `links and citation playback require an active meeting that still owns the document`() {
        val store = SessionStore(tmp.newFolder())
        store.writeMeeting(SessionMeta("m1", 10, 20, phase = SessionPhase.DONE), "Plan", null, emptyList())
        val chat = ChatUiState(meetings = listOf(ChatMeetingChoice("m1", "Plan", hasAudio = true)))
        val state = AppSnapshot(document = SessionDocument("m1", "Plan", emptyList(), null), chat = chat)
        val source = ChatCitation.Transcript("t", "m1", "Plan", "Excerpt", "hash", "u1", 123, "You")
        val active = state.withMeetingLink(store, "m1", 1, source, seek = true)
        assertEquals("u1", active.navigation?.utteranceId)
        assertEquals(123L, active.audioSeek?.atMs)
        assertNull(state.copy(document = null).withMeetingLink(store, "m1", 2).navigation)
        assertTrue(store.archive("m1"))
        assertEquals(state, state.withMeetingLink(store, "m1", 3, source, seek = true))
        assertTrue(store.unarchive("m1"))
        assertTrue(SessionTrash(store).move("m1"))
        assertEquals(state, state.withMeetingLink(store, "m1", 4))
    }
}
