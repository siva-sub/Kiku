package com.kiku.app.controller

import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.session.SessionTrash
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotesVisibilityTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `notes check durable visibility even when the screen still lists an archived or trashed meeting`() {
        val store = SessionStore(tmp.newFolder())
        store.writeMeeting(SessionMeta("m1", 10, 20, phase = SessionPhase.DONE), "Plan", null, emptyList())
        val stale = AppSnapshot(sessions = store.list())
        assertTrue(store.canGenerateNotes("m1", stale))
        assertFalse(store.canGenerateNotes("m1", stale.copy(liveSessionId = "m1")))
        assertFalse(store.canGenerateNotes("m1", stale.copy(aiEnabled = false)))
        assertTrue(store.archive("m1"))
        assertFalse(store.canGenerateNotes("m1", stale))
        assertTrue(store.unarchive("m1"))
        assertTrue(store.canGenerateNotes("m1", stale))
        assertTrue(SessionTrash(store).move("m1"))
        assertFalse(store.canGenerateNotes("m1", stale))
    }
}
