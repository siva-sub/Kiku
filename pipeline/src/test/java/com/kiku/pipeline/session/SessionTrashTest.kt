package com.kiku.pipeline.session

import com.kiku.core.Citation
import com.kiku.core.BulletKind
import com.kiku.core.MeetingNotes
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerCorrectionScope
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A trashed meeting is the whole meeting: file, audit trail, audio, notes, citations and manual edits. */
class SessionTrashTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val zone = ZoneId.of("Asia/Singapore")
    private val startMs = 1_761_000_000_000

    private fun store() = SessionStore(tmp.newFolder(), zone)

    private fun line(id: String, sessionId: String = "s1", speaker: SpeakerLabel = SpeakerLabel.Them,
                     start: Long = 1_000) = Utterance(
        id = id,
        sessionId = sessionId,
        stream = if (speaker == SpeakerLabel.You) Stream.ME else Stream.THEM,
        speaker = speaker,
        text = "text $id",
        cleaned = "cleaned $id",
        startMs = start,
        endMs = start + 500
    )

    private fun seed(
        store: SessionStore,
        id: String = "s1",
        title: String = "One",
        notes: MeetingNotes? = null,
        lines: List<Utterance> = listOf(line("u1", id))
    ): File {
        val meta = SessionMeta(id, startMs, startMs + 3_600_000, phase = SessionPhase.DONE)
        val file = store.writeMeeting(meta, title, notes, lines)
        lines.forEach { store.append(SessionEvent.Heard(it)) }
        val audio = store.audioDirectory(id)
        assertTrue(audio.mkdirs() || audio.isDirectory)
        File(audio, "recording.m4a").writeBytes(byteArrayOf(1, 2, 3, 4))
        return file
    }

    private fun trashRoot(store: SessionStore) = File(store.rootDirectory, SessionStore.TRASH_DIR)

    @Test
    fun `a move takes the meeting file trail and audio out of live storage`() {
        val store = store()
        seed(store, notes = MeetingNotes("kept summary"))
        val trash = SessionTrash(store)

        assertTrue(trash.move("s1", atMs = 42))

        assertNull(store.fileFor("s1"))
        assertFalse(store.jsonl("s1").exists())
        assertFalse(store.audioDirectory("s1").exists())
        val listed = trash.list().single()
        assertEquals("s1", listed.sessionId)
        assertEquals("One", listed.title)
        assertEquals(startMs, listed.startedAtMs)
        assertEquals(42L, listed.trashedAtMs)
        assertEquals(1, listed.utteranceCount)
        assertTrue(listed.participants.contains("Them"))
        val dir = File(trashRoot(store), "s1")
        assertTrue(dir.isDirectory)
        assertTrue(dir.listFiles().orEmpty().any { it.name.endsWith(".md") })
        assertTrue(File(dir, "session.jsonl").exists())
        assertTrue(File(dir, "audio/recording.m4a").exists())
    }

    @Test
    fun `move and restore are idempotent and preserve notes citations edits and audio`() {
        val store = store()
        seed(store, notes = MeetingNotes("kept summary"), lines = listOf(line("u1"), line("u2", start = 2_000)))
        NotesStore(store).saveMyNotes("s1", "reader note")
        NotesStore(store).append("s1", NoteVersion(
            templateId = "generic", generatedAtMs = 7, engine = "test",
            bullets = listOf(
                NoteBullet("a fact", listOf(Citation("u1", 1_000)), BulletKind.FACT),
                NoteBullet("send deck", listOf(Citation("u1", 1_000)), BulletKind.ACTION)
            ),
            actionItems = listOf(com.kiku.core.ActionItem("send deck", "Ana", "2026-11-01"))
        ))
        val editor = MeetingEditor(store)
        val ana = editor.addParticipant("s1", "Ana")
        assertTrue(editor.reassignSpeaker("s1", SpeakerCorrectionScope.Utterances(setOf("u1")), ana.id))
        assertTrue(editor.editTranscript("s1", "u1", "corrected one"))
        assertTrue(editor.hideUtterance("s1", "u2"))
        val manual = editor.appendManualUtterance("s1", "manual turn", 4_000, 5_000, ana.id)
        val trash = SessionTrash(store)

        assertTrue(trash.move("s1"))
        assertTrue(trash.move("s1"))
        assertTrue(trash.restore("s1"))
        assertTrue(trash.restore("s1"))

        assertNotNull(store.fileFor("s1"))
        assertTrue(store.jsonl("s1").exists())
        assertTrue(File(store.audioDirectory("s1"), "recording.m4a").exists())
        val notes = NotesStore(store).read("s1")
        assertEquals("reader note", notes.myNotes)
        assertEquals(listOf(Citation("u1", 1_000)), notes.current?.bullets?.first()?.citations)
        assertEquals(listOf(com.kiku.core.ActionItem("send deck", "Ana", "2026-11-01")),
            notes.current?.actionItems)
        val transcript = store.transcript("s1")
        assertEquals(listOf("corrected one", "manual turn"), transcript.map { it.displayText })
        assertEquals(SpeakerLabel.LocalParticipant(ana), transcript.first { it.id == "u1" }.speaker)
        assertEquals(manual.id, transcript.first { it.id == manual.id }.id)
        assertTrue(store.transcript("s1", includeHidden = true).any { it.id == "u2" && it.hiddenByUser })
        assertTrue(trash.list().isEmpty())
    }

    @Test
    fun `restore keeps the original id and uses a suffix when the filename is occupied`() {
        val store = store()
        seed(store, id = "s1", title = "Same")
        val trash = SessionTrash(store)
        assertTrue(trash.move("s1"))
        val second = seed(store, id = "s2", title = "Same")
        assertTrue(trash.restore("s1"))

        val restored = store.fileFor("s1")
        assertNotNull(restored)
        assertEquals("s1", MeetingFile.parse(restored?.readText().orEmpty()).frontmatter["x_kiku_session_id"])
        assertEquals("s2", MeetingFile.parse(second.readText()).frontmatter["x_kiku_session_id"])
        assertTrue(store.list().map { it.sessionId }.containsAll(listOf("s1", "s2")))
    }

    @Test
    fun `permanent deletion only reaches the trash directory`() {
        val store = store()
        seed(store, id = "s1")
        seed(store, id = "s2")
        val security = File(store.rootDirectory, "security/voiceprints")
        assertTrue(security.mkdirs())
        val biometric = File(security, "owner.bin")
        biometric.writeBytes(byteArrayOf(9))
        val trash = SessionTrash(store)
        assertTrue(trash.move("s1"))

        assertFalse(trash.deletePermanently("s2"))
        assertNotNull(store.fileFor("s2"))
        assertTrue(trash.deletePermanently("s1"))
        assertFalse(File(trashRoot(store), "s1").exists())
        assertTrue(biometric.exists())
        assertFalse(trash.deletePermanently("s1"))
        assertTrue(trash.list().isEmpty())
    }

    @Test
    fun `path traversal and malformed ids are refused`() {
        val store = store()
        seed(store)
        val trash = SessionTrash(store)
        val outside = File(store.rootDirectory.parentFile, "outside")

        assertTrue(runCatching { trash.move("../outside") }.isFailure)
        assertTrue(runCatching { trash.restore("/tmp/x") }.isFailure)
        assertTrue(runCatching { trash.deletePermanently("..") }.isFailure)
        assertTrue(runCatching { trash.move("a/b") }.isFailure)
        assertFalse(outside.exists())
        assertNotNull(store.fileFor("s1"))
    }

    @Test
    fun `two meetings are trashed and restored independently`() {
        val store = store()
        seed(store, id = "s1")
        seed(store, id = "s2", title = "Two")
        val trash = SessionTrash(store)

        assertTrue(trash.move("s1"))
        assertNotNull(store.fileFor("s2"))
        assertEquals("text u1", store.transcript("s2").single().text)
        assertEquals(listOf("s1"), trash.list().map { it.sessionId })

        assertTrue(trash.restore("s1"))
        assertNotNull(store.fileFor("s1"))
        assertNotNull(store.fileFor("s2"))
    }

    @Test
    fun `background writes cannot resurrect a trashed session`() {
        val store = store()
        seed(store)
        val trash = SessionTrash(store)
        assertTrue(trash.move("s1"))

        assertFalse(store.append(SessionEvent.Heard(line("late", start = 9_000))))
        assertTrue(store.events("s1").isEmpty())
        assertNull(store.fileFor("s1"))
        assertTrue(store.transcript("s1").isEmpty())
        assertTrue(runCatching { NotesStore(store).saveMyNotes("s1", "late note") }.isFailure)
        assertTrue(runCatching {
            store.writeMeeting(SessionMeta("s1", startMs), "Late", null, emptyList())
        }.isFailure)
        assertFalse(store.jsonl("s1").exists())
        assertFalse(store.audioDirectory("s1").exists())
        assertEquals("s1", trash.list().single().sessionId)
    }

    @Test
    fun `an interrupted move is completed from its journal`() {
        val store = store()
        val file = seed(store)
        val trash = SessionTrash(store)
        assertTrue(trash.move("s1"))
        val dir = File(trashRoot(store), "s1")
        val record = requireNotNull(TrashJournal.read(dir))
        assertTrue(TrashJournal.write(dir, record.copy(state = TrashState.MOVING)))
        val name = dir.listFiles().orEmpty().first { it.name.endsWith(".md") }.name
        val movedBack = File(store.sessionsDirectory, name)
        assertTrue(File(dir, name).renameTo(movedBack))
        assertTrue(movedBack.exists())
        assertTrue(file.exists())

        val recovered = SessionTrash(store).list().single()
        assertEquals("s1", recovered.sessionId)
        assertNull(store.fileFor("s1"))
        assertFalse(movedBack.exists())
        assertTrue(File(dir, name).exists())
    }

    @Test
    fun `a pending move is hidden from the reader list while fileFor stays raw`() {
        val store = store()
        val file = seed(store)
        val dir = File(trashRoot(store), "s1")
        assertTrue(dir.mkdirs())
        val record = TrashRecord("s1", "One", startMs, 42, 1, listOf("Them"), file.name, TrashState.MOVING)
        assertTrue(TrashJournal.write(dir, record))

        assertTrue(store.list().isEmpty())
        assertNotNull(store.fileFor("s1"))
        assertNull(store.updateContent("s1") { it + "\nlate" })
        assertFalse(file.readText().contains("late"))

        assertEquals("s1", SessionTrash(store).list().single().sessionId)
        assertNull(store.fileFor("s1"))
    }

    @Test
    fun `a move and updateContent cannot resurrect the live file`() {
        val store = store()
        seed(store)
        val trash = SessionTrash(store)

        val results = race(
            { trash.move("s1") },
            { store.updateContent("s1") { it + "\nlate" } }
        )

        assertTrue("the move must still succeed", results.any { it.getOrNull() == true })
        assertNull(store.fileFor("s1"))
        assertEquals("s1", trash.list().single().sessionId)
    }

    @Test
    fun `a symlinked trash entry outside the root is never read or deleted`() {
        val store = store()
        val live = seed(store)
        val outside = tmp.newFolder("outside")
        val secret = File(outside, "secret.md")
        secret.writeText("secret")
        val dir = File(trashRoot(store), "s1")
        assertTrue(dir.parentFile.mkdirs() || dir.parentFile.isDirectory)
        try {
            Files.createSymbolicLink(dir.toPath(), outside.toPath())
        } catch (failure: Exception) {
            Assume.assumeTrue("symbolic links are unavailable: ${failure.message}", false)
        }
        val trash = SessionTrash(store)

        assertTrue(trash.list().isEmpty())
        assertFalse(trash.restore("s1"))
        assertFalse(trash.deletePermanently("s1"))
        assertFalse(trash.move("s1"))
        assertEquals("secret", secret.readText())
        assertTrue(live.exists())
    }

    @Test
    fun `a symlinked trash root cannot escape the private root`() {
        val store = store()
        seed(store)
        val outside = tmp.newFolder("outside-root")
        val trashDir = File(store.rootDirectory, SessionStore.TRASH_DIR)
        try {
            Files.createSymbolicLink(trashDir.toPath(), outside.toPath())
        } catch (failure: Exception) {
            Assume.assumeTrue("symbolic links are unavailable: ${failure.message}", false)
        }
        val trash = SessionTrash(store)

        assertTrue(trash.list().isEmpty())
        assertFalse(trash.move("s1"))
        assertFalse(trash.restore("s1"))
        assertFalse(trash.deletePermanently("s1"))
        assertTrue(outside.listFiles().orEmpty().isEmpty())
        assertNotNull(store.fileFor("s1"))
    }

    @Test
    fun `an empty collision directory does not block a later move`() {
        val store = store()
        seed(store)
        val empty = File(trashRoot(store), "s1")
        assertTrue(empty.mkdirs())
        assertTrue(SessionTrash(store).move("s1"))
        assertNull(store.fileFor("s1"))
    }

    private fun race(first: () -> Any?, second: () -> Any?): List<Result<Any?>> {
        val gate = CountDownLatch(1)
        val done = CountDownLatch(2)
        val results = Collections.synchronizedList(mutableListOf<Result<Any?>>())
        listOf(first, second).forEach { operation ->
            Thread {
                gate.await()
                results += runCatching(operation)
                done.countDown()
            }.apply {
                isDaemon = true
                start()
            }
        }
        gate.countDown()
        assertTrue("concurrent operations timed out", done.await(5, TimeUnit.SECONDS))
        return results.toList()
    }

    @Test
    fun `unknown sessions are refused without creating anything`() {
        val store = store()
        val trash = SessionTrash(store)
        assertFalse(trash.move("missing"))
        assertFalse(trash.restore("missing"))
        assertFalse(trash.deletePermanently("missing"))
        assertTrue(trash.list().isEmpty())
        assertFalse(File(trashRoot(store), "missing").exists())
    }
}
