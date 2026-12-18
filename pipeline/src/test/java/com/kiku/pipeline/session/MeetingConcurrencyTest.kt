package com.kiku.pipeline.session

import com.kiku.core.CleanupStatus
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZoneId
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Two environment workers must not read the same projection and then both append a conflicting edit. */
class MeetingConcurrencyTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val zone = ZoneId.of("Asia/Singapore")
    private val meta = SessionMeta("s1", 1_761_000_000_000, 1_761_003_600_000, phase = SessionPhase.DONE)

    private fun seeded(): Pair<SessionStore, MeetingEditor> {
        val store = SessionStore(tmp.newFolder(), zone)
        val line = Utterance(
            id = "u1",
            sessionId = "s1",
            stream = Stream.THEM,
            speaker = SpeakerLabel.Them,
            text = "raw",
            cleaned = "raw cleaned",
            cleanupStatus = CleanupStatus.COMPLETED,
            startMs = 1_000,
            endMs = 1_500
        )
        store.writeMeeting(meta, "Meeting", null, listOf(line))
        assertTrue(store.append(SessionEvent.Heard(line)))
        return store to MeetingEditor(store)
    }

    @Test
    fun `two concurrent adds of the same name leave exactly one participant`() {
        val (_, editor) = seeded()
        val results = race(
            { editor.addParticipant("s1", "Racer") },
            { editor.addParticipant("s1", "Racer") }
        )

        assertEquals(1, results.count { it.isSuccess })
        assertEquals(1, results.count { it.isFailure })
        assertEquals(1, editor.participants("s1").size)
    }

    @Test
    fun `two concurrent undos reverse two operations rather than the same one twice`() {
        val (store, editor) = seeded()
        editor.addParticipant("s1", "Ana")
        assertTrue(editor.editTranscript("s1", "u1", "corrected"))
        assertTrue(editor.canUndo("s1"))

        val results = race({ editor.undo("s1") }, { editor.undo("s1") })

        assertTrue(results.all { it.getOrDefault(false) })
        assertFalse(editor.canUndo("s1"))
        assertTrue(editor.participants("s1").isEmpty())
        assertEquals("raw cleaned", store.transcript("s1").single().displayText)
    }

    private fun <T> race(first: () -> T, second: () -> T): List<Result<T>> {
        val gate = CountDownLatch(1)
        val done = CountDownLatch(2)
        val results = Collections.synchronizedList(mutableListOf<Result<T>>())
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
}
