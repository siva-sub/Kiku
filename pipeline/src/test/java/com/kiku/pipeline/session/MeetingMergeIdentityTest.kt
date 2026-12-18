package com.kiku.pipeline.session

import com.kiku.core.BulletKind
import com.kiku.core.Citation
import com.kiku.core.CleanupStatus
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerCorrectionScope
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZoneId

/** Merge/new-assignment are one audit operation, and a display name is never a speaker identity. */
class MeetingMergeIdentityTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val zone = ZoneId.of("Asia/Singapore")
    private val meta = SessionMeta("s1", 1_761_000_000_000, 1_761_003_600_000, phase = SessionPhase.DONE)

    private fun store() = SessionStore(tmp.newFolder(), zone)

    private fun line(
        id: String,
        speaker: SpeakerLabel = SpeakerLabel.Them,
        startMs: Long = 1_000,
        sessionId: String = "s1"
    ) = Utterance(
        id = id,
        sessionId = sessionId,
        stream = if (speaker == SpeakerLabel.You) Stream.ME else Stream.THEM,
        speaker = speaker,
        text = "text $id",
        cleaned = "cleaned $id",
        cleanupStatus = CleanupStatus.COMPLETED,
        startMs = startMs,
        endMs = startMs + 500
    )

    private fun seeded(vararg lines: Utterance): Pair<SessionStore, MeetingEditor> {
        val store = store()
        store.writeMeeting(meta, "Meeting", null, lines.toList())
        lines.forEach { store.append(SessionEvent.Heard(it)) }
        return store to MeetingEditor(store)
    }

    private fun appendLegacy(store: SessionStore, id: String, speakerKey: String, display: String,
                             person: String?, startMs: Long) {
        val trail = store.jsonl("s1")
        trail.parentFile.mkdirs()
        trail.appendText(Json.encodeFlat(mapOf(
            "type" to "heard",
            "session" to "s1",
            "at" to startMs + 500,
            "id" to id,
            "stream" to "THEM",
            "speaker" to speakerKey,
            "speaker_display" to display,
            "speaker_person" to person,
            "text" to "text $id",
            "cleaned" to "cleaned $id",
            "cleanup" to "COMPLETED",
            "start" to startMs,
            "end" to startMs + 500
        )) + "\n")
    }

    @Test
    fun `two named people with the same display name are not collapsed by speaker scope`() {
        val (store, editor) = seeded(
            line("u1", SpeakerLabel.Named(SpeakerId("person-1"), "Alex")),
            line("u2", SpeakerLabel.Named(SpeakerId("person-2"), "Alex"), 2_000)
        )
        val sam = editor.addParticipant("s1", "Sam")

        assertTrue(editor.reassignSpeaker("s1", SpeakerCorrectionScope.Speaker("person:person-1"), sam.id))
        val transcript = store.transcript("s1")
        assertEquals(SpeakerLabel.LocalParticipant(sam), transcript.first { it.id == "u1" }.speaker)
        assertEquals(SpeakerLabel.Named(SpeakerId("person-2"), "Alex"),
            transcript.first { it.id == "u2" }.speaker)
    }

    @Test
    fun `a named person's key survives a display rename and only targets that person`() {
        val alex = SpeakerLabel.Named(SpeakerId("person-1"), "Alex")
        val alexandra = SpeakerLabel.Named(SpeakerId("person-1"), "Alexandra")
        assertEquals(alex.storageKey, alexandra.storageKey)
        assertNotEquals(alex.storageKey, SpeakerLabel.Named(SpeakerId("person-2"), "Alex").storageKey)

        val (store, editor) = seeded(line("u1", alex), line("u2", alexandra, 2_000))
        val sam = editor.addParticipant("s1", "Sam")
        assertTrue(editor.reassignSpeaker("s1", SpeakerCorrectionScope.Speaker(alex.storageKey), sam.id))
        assertTrue(store.transcript("s1").all { it.speaker == SpeakerLabel.LocalParticipant(sam) })
    }

    @Test
    fun `legacy name-keyed jsonl replays by person identity`() {
        val store = store()
        store.writeMeeting(meta, "Meeting", null, emptyList())
        appendLegacy(store, "u1", "Alex", "Alex", "person-1", 1_000)
        appendLegacy(store, "u2", "Alex", "Alex", "person-2", 2_000)
        assertTrue(store.append(SessionEvent.Named("s1", 9_000, "Alex", "Renamed Alex", "person-1")))

        val transcript = store.transcript("s1")
        assertEquals(SpeakerLabel.Named(SpeakerId("person-1"), "Renamed Alex"),
            transcript.first { it.id == "u1" }.speaker)
        assertEquals(SpeakerLabel.Named(SpeakerId("person-2"), "Alex"),
            transcript.first { it.id == "u2" }.speaker)
    }

    @Test
    fun `old name-keyed heard without a person id replays a unique legacy rename`() {
        val store = store()
        store.writeMeeting(meta, "Meeting", null, emptyList())
        appendLegacy(store, "u1", "Alex", "Alex", null, 1_000)
        assertTrue(store.append(SessionEvent.Named("s1", 9_000, "Alex", "Renamed", "person-1")))

        assertEquals(SpeakerLabel.Named(SpeakerId("person-1"), "Renamed"),
            store.transcript("s1").single().speaker)
    }

    @Test
    fun `old jsonl without a person id replays only an unambiguous legacy name`() {
        val store = store()
        store.writeMeeting(meta, "Meeting", null, emptyList())
        appendLegacy(store, "u1", "Alex", "Alex", null, 1_000)
        appendLegacy(store, "u2", "Alex", "Alex", null, 2_000)
        assertTrue(store.append(SessionEvent.Named("s1", 9_000, "Alex", "One", "person-1")))
        assertTrue(store.append(SessionEvent.Named("s1", 9_001, "Alex", "Two", "person-2")))

        assertTrue(store.transcript("s1").all { it.speaker.display == "Alex" })
    }

    @Test
    fun `merging participants is one undoable operation`() {
        val (store, editor) = seeded(line("u1"), line("u2", startMs = 2_000))
        val ana = editor.addParticipant("s1", "Ana")
        val ben = editor.addParticipant("s1", "Ben")
        editor.reassignSpeaker("s1", SpeakerCorrectionScope.Utterances(setOf("u1")), ana.id)
        editor.reassignSpeaker("s1", SpeakerCorrectionScope.Utterances(setOf("u2")), ben.id)
        NotesStore(store).append("s1", NoteVersion("generic", 1, "test", listOf(
            NoteBullet("kept citation", listOf(Citation("u1", 1_000)), BulletKind.FACT)
        )))

        assertTrue(editor.mergeParticipants("s1", ana.id, ben.id))
        assertEquals(listOf("Ben"), editor.participants("s1").map { it.displayName })
        assertTrue(store.transcript("s1").all { it.speaker == SpeakerLabel.LocalParticipant(ben) })
        assertEquals(listOf("text u1", "text u2"), store.transcript("s1").map { it.text })
        assertEquals(listOf(Citation("u1", 1_000)),
            NotesStore(store).read("s1").current?.bullets?.single()?.citations)

        assertTrue(editor.undo("s1"))
        assertEquals(listOf("Ana", "Ben"), editor.participants("s1").map { it.displayName })
        val restored = store.transcript("s1")
        assertEquals(SpeakerLabel.LocalParticipant(ana), restored.first { it.id == "u1" }.speaker)
        assertEquals(SpeakerLabel.LocalParticipant(ben), restored.first { it.id == "u2" }.speaker)

        assertTrue(editor.redo("s1"))
        assertTrue(store.transcript("s1").all { it.speaker == SpeakerLabel.LocalParticipant(ben) })
    }

    @Test
    fun `linking an existing participant profile is one undoable meeting-local operation`() {
        val (store, editor) = seeded(line("u1"))
        val ana = editor.addParticipant("s1", "Ana", SpeakerId("profile-a"))
        assertTrue(editor.reassignSpeaker("s1", SpeakerCorrectionScope.Utterances(setOf("u1")), ana.id))
        NotesStore(store).append("s1", NoteVersion("generic", 1, "test", listOf(
            NoteBullet("kept citation", listOf(Citation("u1", 1_000)), BulletKind.FACT)
        )))

        store.writeMeeting(meta.copy(id = "s2"), "Other", null, emptyList())
        val other = editor.addParticipant("s2", "Other", SpeakerId("profile-b"))
        val before = store.events("s1").size

        assertTrue(editor.linkParticipantProfile("s1", ana.id, SpeakerId("profile-b")))
        assertEquals(before + 1, store.events("s1").size)
        val linked = editor.participants("s1").single()
        assertEquals("Ana", linked.displayName)
        assertEquals(SpeakerId("profile-b"), linked.profileId)
        assertTrue(store.transcript("s1").single().speaker == SpeakerLabel.LocalParticipant(linked))
        assertEquals("text u1", store.transcript("s1").single().text)
        val raw = store.events("s1").filterIsInstance<SessionEvent.Heard>().first().utterance
        assertEquals("text u1", raw.text)
        assertEquals(SpeakerLabel.Them, raw.speaker)
        assertEquals(listOf(Citation("u1", 1_000)),
            NotesStore(store).read("s1").current?.bullets?.single()?.citations)
        assertEquals(SpeakerId("profile-b"), editor.participants("s2").single().profileId)
        assertEquals("Other", editor.participants("s2").single().displayName)
        assertEquals(other.id, editor.participants("s2").single().id)

        assertTrue(editor.undo("s1"))
        assertEquals(SpeakerId("profile-a"), editor.participants("s1").single().profileId)
        assertEquals(SpeakerId("profile-b"), editor.participants("s2").single().profileId)

        assertTrue(editor.redo("s1"))
        assertEquals(SpeakerId("profile-b"), editor.participants("s1").single().profileId)

        assertTrue(editor.linkParticipantProfile("s1", ana.id, null))
        assertNull(editor.participants("s1").single().profileId)
        assertTrue(editor.undo("s1"))
        assertEquals(SpeakerId("profile-b"), editor.participants("s1").single().profileId)
        assertTrue(editor.redo("s1"))
        assertNull(editor.participants("s1").single().profileId)
        assertEquals(SpeakerId("profile-b"), editor.participants("s2").single().profileId)

        val after = store.events("s1").size
        assertFalse(editor.linkParticipantProfile("s1", "missing", SpeakerId("profile-b")))
        assertEquals(after, store.events("s1").size)
    }

    @Test
    fun `merging a removed target or another meeting's participant is refused`() {
        val (_, editor) = seeded(line("u1"))
        val ana = editor.addParticipant("s1", "Ana")
        val ben = editor.addParticipant("s1", "Ben")
        editor.removeParticipant("s1", ben.id)

        assertFalse(editor.mergeParticipants("s1", ana.id, ben.id))
        assertFalse(editor.mergeParticipants("s1", ana.id, ana.id))
        assertEquals(listOf("Ana"), editor.participants("s1").map { it.displayName })

        val otherStore = store()
        otherStore.writeMeeting(meta.copy(id = "s2"), "Other", null, emptyList())
        val other = MeetingEditor(otherStore).addParticipant("s2", "Other")
        assertFalse(editor.mergeParticipants("s1", ana.id, other.id))
    }

    @Test
    fun `assign new participant is one undoable operation for a speaker scope`() {
        val (store, editor) = seeded(line("u1"), line("u2", startMs = 2_000))
        val sam = editor.assignNewParticipant(
            "s1", "Sam", SpeakerCorrectionScope.Speaker("them"), SpeakerId("profile-sam")
        )

        assertEquals(SpeakerId("profile-sam"), sam.profileId)
        assertTrue(store.transcript("s1").all { it.speaker == SpeakerLabel.LocalParticipant(sam) })
        assertEquals(listOf("Sam"), editor.participants("s1").map { it.displayName })

        assertTrue(editor.undo("s1"))
        assertTrue(editor.participants("s1").isEmpty())
        assertTrue(store.transcript("s1").all { it.speaker == SpeakerLabel.Them })

        assertTrue(editor.redo("s1"))
        assertTrue(store.transcript("s1").all { it.speaker == SpeakerLabel.LocalParticipant(sam) })
    }

    @Test
    fun `assign new participant validates every id and name before writing`() {
        val (store, editor) = seeded(line("u1"))
        val before = store.events("s1").size

        assertTrue(runCatching {
            editor.assignNewParticipant("s1", "Sam",
                SpeakerCorrectionScope.Utterances(setOf("u-other")))
        }.isFailure)
        assertEquals(before, store.events("s1").size)
        assertTrue(editor.participants("s1").isEmpty())

        editor.addParticipant("s1", "Ana")
        val afterAdd = store.events("s1").size
        assertTrue(runCatching {
            editor.assignNewParticipant("s1", "ana",
                SpeakerCorrectionScope.Utterances(setOf("u1")))
        }.isFailure)
        assertEquals(afterAdd, store.events("s1").size)

        assertTrue(runCatching {
            editor.assignNewParticipant("s1", "Sam",
                SpeakerCorrectionScope.Speaker("missing"))
        }.isFailure)
        assertEquals(afterAdd, store.events("s1").size)
    }
}
