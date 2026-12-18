package com.kiku.pipeline.chat

import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.chat.ChatScope
import com.kiku.core.chat.ChatScopeSnapshot
import com.kiku.pipeline.session.SessionTrash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Scope is explicit and only ever names live meetings; a new all-active meeting changes the grant revision. */
class ChatScopeResolverTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun fixture() = ChatFixture(tmp.newFolder())

    private fun seedOne(fixture: ChatFixture, id: String = "m1", title: String = "Roadmap", start: Long = 1_000) {
        fixture.meeting(id, title, start, listOf(fixture.line(id, "hello", 0)))
    }

    @Test
    fun `all active scope includes live meetings and excludes trash`() {
        val fixture = fixture()
        seedOne(fixture, "m1", "Roadmap", 1_000)
        seedOne(fixture, "m2", "Pricing", 2_000)
        seedOne(fixture, "m3", "Trashed", 3_000)
        assertTrue(SessionTrash(fixture.sessions).move("m3"))

        val snapshot = ChatScopeResolver(fixture.sessions).resolve(ChatScope.AllActive)

        assertEquals(listOf("m2", "m1"), snapshot.meetingIds)
        assertEquals(emptyList<String>(), snapshot.excludedMeetingIds)
        assertTrue(snapshot.revision.isNotBlank())
    }

    @Test
    fun `adding a meeting to all active changes the scope revision`() {
        val fixture = fixture()
        seedOne(fixture, "m1")
        val resolver = ChatScopeResolver(fixture.sessions)
        val before = resolver.resolve(ChatScope.AllActive)
        seedOne(fixture, "m2", "New", 2_000)

        val after = resolver.resolve(ChatScope.AllActive)

        assertEquals(listOf("m2", "m1"), after.meetingIds)
        assertNotEquals(before.revision, after.revision)
    }

    @Test
    fun `selected scope keeps only live ids and names unavailable ids`() {
        val fixture = fixture()
        seedOne(fixture, "m1")
        seedOne(fixture, "m2")
        seedOne(fixture, "m3")
        assertTrue(SessionTrash(fixture.sessions).move("m3"))

        val snapshot = ChatScopeResolver(fixture.sessions)
            .resolve(ChatScope.Selected(listOf("m1", "m3", "missing")))

        assertEquals(listOf("m1"), snapshot.meetingIds)
        assertEquals(listOf("m3", "missing"), snapshot.excludedMeetingIds)
        assertTrue(snapshot.revision.isNotBlank())
    }

    @Test
    fun `an unfinished recovery draft is not part of selected or active evidence`() {
        val fixture = fixture()
        seedOne(fixture, "m1")
        fixture.sessions.writeMeeting(SessionMeta("draft", 100, phase = SessionPhase.TRANSCRIBING),
            "Draft", null, listOf(fixture.line("draft", "Draft transcript", 1)))
        fixture.notes.saveMyNotes("draft", "Draft notes")
        val resolver = ChatScopeResolver(fixture.sessions)
        val scopes = listOf(ChatScope.AllActive, ChatScope.Selected(listOf("m1", "draft")))

        val resolved = resolver.resolveAll(scopes)

        assertTrue(resolved.values.all { it.meetingIds == listOf("m1") })
        assertEquals(listOf("draft"), resolver.resolve(scopes.last()).excludedMeetingIds)
        val stale = resolved.getValue(ChatScope.AllActive).copy(meetingIds = listOf("draft"))
        assertTrue(ChatCorpusBuilder(fixture.sessions, fixture.notes).build(stale).passages.isEmpty())
    }

    @Test
    fun `batch resolution excludes archives from all active and selected grants`() {
        val fixture = fixture()
        seedOne(fixture, "m1")
        seedOne(fixture, "m2")
        val selected = ChatScope.Selected(listOf("m1", "m2"))
        val scopes = listOf(ChatScope.AllActive, selected, selected)
        val resolver = ChatScopeResolver(fixture.sessions)
        val before = resolver.resolveAll(scopes)
        assertTrue(fixture.sessions.archive("m1"))

        val after = resolver.resolveAll(scopes)

        assertEquals(2, after.size)
        assertEquals(listOf("m1"), after.getValue(selected).excludedMeetingIds)
        for (scope in scopes) {
            assertEquals(listOf("m2"), after.getValue(scope).meetingIds)
            assertNotEquals(before.getValue(scope).revision, after.getValue(scope).revision)
            assertEquals(resolver.resolve(scope), after.getValue(scope))
        }
    }

    @Test
    fun `changing the selected set changes the revision`() {
        val fixture = fixture()
        seedOne(fixture, "m1")
        seedOne(fixture, "m2")
        val resolver = ChatScopeResolver(fixture.sessions)
        val one = resolver.resolve(ChatScope.Selected(listOf("m1")))
        val two = resolver.resolve(ChatScope.Selected(listOf("m2")))

        assertNotEquals(one.revision, two.revision)
        assertEquals(listOf("m1"), one.meetingIds)
        assertEquals(listOf("m2"), two.meetingIds)
    }

    @Test
    fun `a snapshot is immutable and carries the original requested scope`() {
        val fixture = fixture()
        seedOne(fixture, "m1")
        val scope = ChatScope.Selected(listOf("m1", "missing"))
        val snapshot: ChatScopeSnapshot = ChatScopeResolver(fixture.sessions).resolve(scope)

        assertEquals(scope, snapshot.scope)
        assertFalse(snapshot.meetingIds.contains("missing"))
    }
}
