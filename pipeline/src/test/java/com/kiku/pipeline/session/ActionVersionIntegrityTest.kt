package com.kiku.pipeline.session

import com.kiku.core.ActionItem
import com.kiku.core.BulletKind
import com.kiku.core.Citation
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion
import com.kiku.core.SessionMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ActionVersionIntegrityTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun `editing and restoring a note keep that versions action owner and due date`() {
        val sessions = SessionStore(temp.root)
        sessions.writeMeeting(SessionMeta("action-meeting", 1000), "Meeting", null, emptyList())
        val notes = NotesStore(sessions)
        val action = ActionItem("Send the proposal", "Ana", "2026-11-02")
        val first = NoteVersion("generic", 1001, "local", listOf(
            NoteBullet(action.task, listOf(Citation("u1", 0)), BulletKind.ACTION)
        ), actionItems = listOf(action))
        notes.append("action-meeting", first)
        notes.editBullet("action-meeting", 0, "Send the revised proposal")
        val edited = notes.read("action-meeting").current
        assertEquals(listOf(action.copy(task = "Send the revised proposal")), edited?.actionItems)
        val editedBody = sessions.fileFor("action-meeting")!!.readText()
        assertTrue(editedBody.contains("[owner:: Ana] [due:: 2026-11-02]"))
        notes.append("action-meeting", first.copy(generatedAtMs = 1002))
        notes.restore("action-meeting", 0)
        val body = sessions.fileFor("action-meeting")!!.readText()
        assertTrue(body.contains("- [ ] Send the revised proposal [owner:: Ana] [due:: 2026-11-02]"))
        assertEquals("Ana", notes.read("action-meeting").current?.actionItems?.single()?.owner)
    }
}
