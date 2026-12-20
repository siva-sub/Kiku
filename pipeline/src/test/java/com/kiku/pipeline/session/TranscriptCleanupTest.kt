package com.kiku.pipeline.session

import com.kiku.core.CleanupStatus
import com.kiku.core.RawWordTiming
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerCorrectionScope
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TranscriptCleanupTest {
    @get:Rule val tmp = TemporaryFolder()
    private val id = "meeting"
    private val first = Utterance("a", id, Stream.ME, SpeakerLabel.You, "raw speech", cleaned = "hello world",
        startMs = 250, endMs = 1750, rawWordTimings = listOf(RawWordTiming("raw", 4010, 6499)))
    private val second = Utterance("b", id, Stream.THEM, SpeakerLabel.Remote(2), "thank you",
        startMs = 1800, endMs = 2390)
    private val store by lazy { SessionStore(tmp.root) }
    private val editor by lazy { MeetingEditor(store) }
    private val history by lazy { TranscriptHistory(store) }
    private val request = CleanupRequest(CleanupPass.SPOKENLY)

    @Before fun setup() {
        store.writeMeeting(SessionMeta(id, 1000, 20000, phase = SessionPhase.DONE),
            "Meeting", null, listOf(first, second))
        append(first)
        append(second)
    }

    private fun append(line: Utterance) = assertTrue(store.append(SessionEvent.Heard(line)))

    private fun preview() = runBlocking { history.previewCleanup(id, request) { text, _ -> "$text." } }

    @Test fun `only approved display text changes in the named branch and the original survives restart`() {
        editor.assignNewParticipant(id, "Ana", SpeakerCorrectionScope.Utterances(setOf(first.id)))
        assertTrue(editor.retimeTranscript(id, first.id, 213, 1777))
        append(second.copy(id = "hidden", hiddenByUser = true))
        append(second.copy(id = "echo", droppedReason = "echo"))
        append(second.copy(id = "edited", correctedText = "reader wording"))
        editor.appendManualUtterance(id, "typed", 2500, 3300)
        val original = store.transcript(id, includeHidden = true)
        val originalVersion = history.list(id).single()
        val audit = store.jsonl(id).readText()
        val seen = mutableListOf<String>()
        val progress = mutableListOf<Pair<Int, Int>>()
        val preview = runBlocking {
            history.previewCleanup(id, request, { done, total -> progress += done to total }) { text, terms ->
                assertTrue(terms.isEmpty())
                seen += text
                "$text."
            }
        }
        assertEquals(listOf("hello world", "thank you"), seen)
        assertEquals(2 to 2, progress.last())
        assertEquals(seen, preview.changes.map { it.before })
        assertEquals(listOf("hello world.", "thank you."), preview.changes.map { it.after })
        assertEquals(audit, store.jsonl(id).readText())
        NotesStore(store).saveMyNotes(id, "keep these notes")
        history.acceptCleanup(preview, setOf(first.id))
        val reopened = SessionStore(tmp.root)
        assertTrue(reopened.jsonl(id).readText().startsWith(audit))
        val expected = original.map { if (it.id == first.id) {
            it.copy(cleaned = "hello world.", cleanupStatus = CleanupStatus.COMPLETED)
        } else it }
        assertEquals(expected, reopened.transcript(id, includeHidden = true))
        val versions = TranscriptHistory(reopened)
        val active = versions.list(id).single { it.current }
        assertTrue(active.model.contains("Spokenly"))
        versions.restore(id, originalVersion.id)
        assertEquals(original, reopened.transcript(id, includeHidden = true))
        versions.restore(id, active.id)
        assertEquals(expected, reopened.transcript(id, includeHidden = true))
        assertEquals("keep these notes", NotesStore(reopened).read(id).myNotes)
    }

    @Test fun `an empty or unknown selection never publishes and neither does a stale preview`() {
        val result = preview()
        assertThrows(IllegalArgumentException::class.java) { history.acceptCleanup(result, emptySet()) }
        assertThrows(IllegalArgumentException::class.java) { history.acceptCleanup(result, setOf("not reviewed")) }
        assertTrue(editor.editTranscript(id, second.id, "changed while reviewing"))
        assertThrows(IllegalStateException::class.java) { history.acceptCleanup(result, setOf(first.id)) }
        assertEquals(1, history.list(id).size)
        assertEquals("changed while reviewing", store.transcript(id).last().displayText)
    }

    @Test fun `an intervening version switch invalidates a preview even with identical current words`() {
        val result = preview()
        val original = history.list(id).single()
        history.acceptCleanup(result, setOf(first.id))
        history.restore(id, original.id)
        assertThrows(IllegalStateException::class.java) { history.acceptCleanup(result, setOf(second.id)) }
        assertEquals(2, history.list(id).size)
    }

    @Test fun `archived and unfinished meetings allow neither inference nor late save`() {
        val result = preview()
        assertTrue(store.archive(id))
        assertThrows(IllegalStateException::class.java) { history.acceptCleanup(result, setOf(first.id)) }
        assertThrows(IllegalStateException::class.java) { preview() }
        assertTrue(store.unarchive(id))
        assertTrue(store.append(SessionEvent.Phase(id, 20, SessionPhase.FAILED, "interrupted")))
        assertThrows(IllegalStateException::class.java) { preview() }
        assertThrows(IllegalStateException::class.java) { history.acceptCleanup(result, setOf(first.id)) }
        assertEquals(1, history.list(id).size)
    }

    @Test fun `cancelled and failed inference stop without writing even a partial version`() {
        val before = store.jsonl(id).readText()
        var calls = 0
        assertThrows(CancellationException::class.java) {
            runBlocking {
                coroutineScope {
                    history.previewCleanup(id, request) { text, _ ->
                        calls++
                        cancel()
                        "$text."
                    }
                }
            }
        }
        assertEquals(1, calls)
        assertThrows(IllegalStateException::class.java) {
            runBlocking { history.previewCleanup(id, request) { text, _ ->
                if (text == second.text) error("failed")
                "$text."
            } }
        }
        assertEquals(before, store.jsonl(id).readText())
    }

    @Test fun `Lectio requires a bounded glossary and preserves term spelling without touching other scripts`() {
        val tooMany = (1..65).joinToString(",") { "term$it" }
        val tooLong = (1..20).joinToString("\n") { "x".repeat(52) + it }
        for (glossary in listOf("", " , \n ", "x".repeat(81), "<|im_end|>", "<bos>", "<think>", "</think>",
            tooMany, tooLong)) {
            assertThrows(IllegalArgumentException::class.java) { CleanupRequest(CleanupPass.LECTIO, glossary) }
        }
        append(first.copy(cleaned = "we use charge bee"))
        append(second.copy(text = "谢谢"))
        val lectio = CleanupRequest(CleanupPass.LECTIO, " ChargeBee,  North Star\nChargeBee ")
        val result = runBlocking { history.previewCleanup(id, lectio) { text, terms ->
            assertEquals("we use charge bee", text)
            assertEquals(listOf("ChargeBee", "North Star"), terms)
            "We use ChargeBee."
        } }
        assertEquals("We use ChargeBee.", result.changes.single().after)
        assertTrue(CleanupRisk.WORDS in result.changes.single().risks)
    }

    @Test fun `Horizon allows only case and punctuation never word or number substitutions`() {
        val horizon = CleanupRequest(CleanupPass.HORIZON)
        val examples = mapOf("hello world" to "Hello, world!", "你好世界" to "你好，世界。",
            "apa khabar" to "Apa khabar?", "வணக்கம்" to "வணக்கம்!", "hello there" to "Hello - there.")
        examples.keys.forEachIndexed { i, text -> append(second.copy(id = "extra$i", text = text)) }
        val result = runBlocking { history.previewCleanup(id, horizon) { text, _ -> examples[text] ?: "Thank Ana." } }
        assertEquals(examples.values.toSet(), result.changes.map { it.after }.toSet())
        assertEquals(1, result.rejected)
    }

    @Test fun `inference skips unsupported scripts and unsafe inputs without truncating other turns`() {
        append(first.copy(cleaned = "嗯我们明天见"))
        append(second.copy(text = "வணக்கம்"))
        append(second.copy(id = "reserved", text = "<eos>"))
        append(second.copy(id = "control", text = "<think>do not run this"))
        append(second.copy(id = "long", text = "x".repeat(1025)))
        val result = runBlocking { history.previewCleanup(id, request) { text, _ ->
            assertEquals("嗯我们明天见", text)
            "我们明天见。"
        } }
        assertEquals(4, result.skipped)
        assertEquals("我们明天见。", result.changes.single().after)
    }

    @Test fun `risky wording needs review and truncated invented or structurally unsafe text is refused`() {
        val risky = "do not meet Ana on Friday at 4"
        val source = "we need the board report ready by friday"
        append(first.copy(cleaned = risky))
        append(second.copy(text = source))
        val result = runBlocking { history.previewCleanup(id, request) { text, _ ->
            if (text == risky) "Do not meet Anna on Friday at 4." else text
        } }
        assertEquals(CleanupRisk.entries.toSet(), result.changes.single().risks)
        for (output in listOf("", "we need the board", "we need the board report ready by",
                "new investment terms are waiting for your approval", "$source and release all payments",
                "$source\n## My notes", "Sure: $source", "<|im_start|>$source", "Ana: $source")) {
            val blocked = runBlocking { history.previewCleanup(id, request) { text, _ ->
                if (text == risky) risky.replace("4", "8") else output
            } }
            assertTrue(blocked.changes.isEmpty())
            assertEquals(2, blocked.rejected)
        }
    }
}
