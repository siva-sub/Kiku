package com.kiku.pipeline.meeting

import com.kiku.core.DerivedTitle
import com.kiku.core.SessionMeta
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.TitleSource
import com.kiku.core.Utterance
import com.kiku.pipeline.notes.NotesGenerator
import com.kiku.pipeline.session.MeetingEditor
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.session.SessionStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AutomaticTitleTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun `a transcript-only result has the specific repeated subject even with no notes model`() = runTest {
        val result = MeetingIntelligence(NotesGenerator(emptyList())).generate(
            transcript = lines("Ana, can we review the SSO rollout?", "Ana, the SSO rollout is ready."),
            participants = listOf("Ana Li"),
            currentTopic = "Sync",
            myNotes = "Private plan. Private plan."
        )
        assertEquals(0, result.notes.stats.modelCalls)
        assertEquals(TitleSource.TOPIC, result.title.source)
        assertEquals("SSO rollout — Ana Li", result.title.text)
    }

    @Test
    fun `filler numbers and first names are not a topic`() {
        val transcript = lines("Hi Ana! Thanks. 42.", "Thanks Ana, 42.")
        assertNull(TitleTopicExtractor.from(transcript, exclude = setOf("Ana Li")))
    }

    @Test
    fun `separate statements cannot be stitched into a new phrase`() {
        val transcript = lines("Pricing. Discuss hiring.", "Pricing and hiring.")
        assertEquals("Pricing", TitleTopicExtractor.from(transcript))
    }

    @Test
    fun `short subject markers retain context without promoting arbitrary numbers`() {
        val transcript = lines("Q4 budget was approved.", "Please send the Q4 budget.")
        assertEquals("Q4 budget", TitleTopicExtractor.from(transcript))
    }

    @Test
    fun `a thin live keyword keeps its more specific transcript context`() = runTest {
        val result = MeetingIntelligence(NotesGenerator(emptyList())).generate(
            transcript = lines("The Q4 marketing budget is due.", "Please share the Q4 marketing budget."),
            currentTopic = "Budget",
            participants = listOf("Ana")
        )
        assertEquals("Q4 marketing budget — Ana", result.title.text)
        assertTrue(result.title.rejected.any { it.text == "Budget" })
        assertEquals(0, result.notes.stats.modelCalls)
    }

    @Test
    fun `short conversations can name a specific paired subject without a live tracker`() {
        assertEquals("Q3 budget", TitleTopicExtractor.from(lines("Please review the Q3 budget.")))
        assertEquals("Flight booking", TitleTopicExtractor.from(lines("How is the flight booking?")))
        assertEquals("旅行预算", TitleTopicExtractor.from(lines("今天我们讨论旅行预算。")))
        assertNull(TitleTopicExtractor.from(lines("The flight. Booking?")))
    }

    @Test
    fun `repeated conversational filler and format labels yield to the subject`() {
        val topic = TitleTopicExtractor.from(lines(
            "Good morning everyone, can you hear me?", "Good morning everyone, can you hear me?",
            "Selamat pagi semua.", "Selamat pagi semua.", "வணக்கம் எல்லாருக்கும்.", "வணக்கம் எல்லாருக்கும்.",
            "我们今天讨论预算。", "我们今天讨论预算。"
        ))
        val title = TitleDeriver.derive(TitleDeriver.Inputs(currentTopic = "Weekly team sync", transcriptTopic = topic))
        assertEquals("预算", title.text)
    }

    @Test
    fun `correcting and hiding turns updates only derived titles and tags`() {
        val store = SessionStore(tmp.root)
        val editor = MeetingEditor(store)
        val title = DerivedTitle("Q4 budget", TitleSource.TOPIC)
        val turns = lines("Q4 budget. Q4 budget.", "Thank you.")
        store.writeMeeting(SessionMeta("s1", 1000, title = title), title.text, null, turns)
        turns.forEach { assertTrue(store.append(SessionEvent.Heard(it))) }
        assertTrue(editor.hideUtterance("s1", "u0"))
        assertEquals("Meeting", store.list().single().title)
        assertTrue(store.list().single().tags.isEmpty())
        assertTrue(editor.editTranscript("s1", "u1", "Flight booking. Flight booking."))
        val after = store.list().single()
        assertEquals("Flight booking", after.title)
        assertEquals(listOf("Flight booking"), after.tags)
        assertTrue(after.fileName.endsWith("-flight-booking.md"))
        store.rename("s1", "My title")
        assertTrue(editor.undo("s1"))
        assertEquals(DerivedTitle("My title", TitleSource.USER), store.metadata("s1")?.title)
    }

    @Test
    fun `an unrelated correction does not discard a still visible live keyword`() {
        val store = SessionStore(tmp.root)
        val title = DerivedTitle("Budget", TitleSource.TOPIC)
        val turns = lines("Our budget is due.", "Thanks.")
        store.writeMeeting(SessionMeta("s1", 1000, title = title), title.text, null, turns)
        turns.forEach { assertTrue(store.append(SessionEvent.Heard(it))) }
        assertTrue(MeetingEditor(store).editTranscript("s1", "u1", "Thank you."))
        assertEquals(title, store.metadata("s1")?.title)
    }

    @Test
    fun `calendar and then reader titles survive subsequent automatic saves`() {
        val store = SessionStore(tmp.root)
        val calendar = DerivedTitle("Board briefing", TitleSource.CALENDAR)
        val meta = SessionMeta("s1", 1000, title = calendar)
        store.writeMeeting(meta, calendar.text, null, emptyList())
        val automatic = meta.copy(title = DerivedTitle("Roadmap", TitleSource.TOPIC))
        store.writeMeeting(automatic, "Roadmap", null, lines("Roadmap roadmap"))
        assertEquals(calendar, store.metadata("s1")?.title)
        store.rename("s1", "Custom title")
        store.writeMeeting(meta, calendar.text, null, lines("Roadmap roadmap"))
        assertEquals(DerivedTitle("Custom title", TitleSource.USER), store.metadata("s1")?.title)
    }

    private fun lines(vararg texts: String) = texts.mapIndexed { i, text ->
        Utterance("u$i", "s1", Stream.ME, SpeakerLabel.You, text, startMs = 0, endMs = 1)
    }
}
