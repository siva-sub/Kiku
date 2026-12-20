package com.kiku.app.controller

import com.kiku.core.CleanupStatus
import com.kiku.core.NameSource
import com.kiku.core.RawWordTiming
import com.kiku.core.SessionMeta
import com.kiku.core.SpeakerCorrectionScope
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.SpeakerProfile
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource
import com.kiku.core.Voiceprint
import com.kiku.pipeline.session.MeetingEditor
import com.kiku.pipeline.session.MeetingFile
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.speaker.KnownSpeaker
import com.kiku.pipeline.speaker.RoutedVoices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LiveSpeakerIdentityTest {
    @get:Rule val folder = TemporaryFolder()
    private val session = SessionMeta("meeting", 1000)
    private val person = SpeakerId("person")
    private val named = SpeakerLabel.Named(person, "Kim")
    private val first = Utterance("first", session.id, Stream.THEM, SpeakerLabel.Remote(1),
        "hello", "Hello.", CleanupStatus.COMPLETED, 0, 2000,
        rawWordTimings = listOf(RawWordTiming("hello", 3200, 12800)))
    private val last = first.copy(id = "last", speaker = named, startMs = 4000, endMs = 6000,
        text = "later", cleaned = "Later.", rawWordTimings = emptyList())

    @Test
    fun `replay promotes owner votes only on the matching input and never a parallel stream`() {
        val local = first.copy(id = "local", stream = Stream.ME, speaker = SpeakerLabel.Local(1))
        val owner = last.copy(stream = Stream.ME, speaker = SpeakerLabel.You)
        val rows = linkedMapOf(first.id to first, local.id to local)
        val vote = RoutedVoices.Decision(owner.speaker, rows.mapValues { it.value.speaker })
        rows.promoteReplayVotes(owner, vote)
        assertEquals(first, rows[first.id])
        assertEquals(local.copy(speaker = SpeakerLabel.You), rows[local.id])
    }

    @Test
    fun `promotion keeps exact text IDs and clocks through live display durable replay and save`() {
        val store = SessionStore(folder.root)
        val maybe = first.copy(id = "maybe", speaker = SpeakerLabel.Maybe(person, "Kim"),
            startMs = 2000, endMs = 4000, text = "yes", cleaned = "Yes.", rawWordTimings = emptyList())
        val unrelated = first.copy(id = "unrelated")
        val lines = listOf(first, unrelated, maybe, last)
        val heard = lines.associateByTo(linkedMapOf()) { it.id }
        for (line in lines) assertTrue(store.append(SessionEvent.Heard(line)))
        assertTrue(store.append(SessionEvent.Heard(first.copy(sessionId = "other"))))

        val voice = floatArrayOf(1f, 0f)
        val known = KnownSpeaker(SpeakerProfile(person, named.name, NameSource.TYPED, enrolledSegments = 3,
            createdAtMs = 0), Voiceprint(person, voice, 0.0, 3, "cam", 0))
        val tracks = RoutedVoices("cam")
        val decisions = listOf(first, maybe, last).map {
            tracks.route(it.id, it.stream, voice, 2000, it.startMs, it.endMs, listOf(known))
        }
        assertEquals(listOf(first.speaker, maybe.speaker, named), decisions.map { it.label })
        reidentifyEarlier(store, heard, last, decisions.last())
        val expected = listOf(first.copy(speaker = named), unrelated, maybe.copy(speaker = named), last)
        assertEquals(expected, heard.values.toList())
        val reopened = SessionStore(folder.root)
        assertEquals(expected, reopened.transcript(session.id))
        assertEquals(first.copy(sessionId = "other"), reopened.transcript("other").single())
        val saved = reopened.writeMeeting(session, "Meeting", null, reopened.transcript(session.id))
        val transcript = MeetingFile.parse(saved.readText()).transcript
        assertEquals(expected.map { it.displayText }, transcript.map { it.text })
        assertEquals(expected.map { it.speaker.display }, transcript.map { it.speaker })
    }

    @Test
    fun `never overwrite user assignments or write identities onto untrusted turns`() {
        val store = SessionStore(folder.root)
        val lines = listOf(
            first, last, first.copy(id = "unassigned"), first.copy(id = "hidden"),
            first.copy(id = "echo", droppedReason = "echo"), first.copy(id = "raw", speaker = SpeakerLabel.Unknown),
            first.copy(id = "mixed", speaker = SpeakerLabel.Overlap), first.copy(id = "other", stream = Stream.ME),
            first.copy(id = "intersects", endMs = 4001), first.copy(id = "typed", source = UtteranceSource.MANUAL)
        )
        val heard = lines.associateByTo(linkedMapOf()) { it.id }
        for (line in lines) assertTrue(store.append(SessionEvent.Heard(line)))
        store.writeMeeting(session, "Meeting", null, lines)
        val editor = MeetingEditor(store)
        val scope = SpeakerCorrectionScope.Utterances(setOf(first.id))
        val manual = editor.assignNewParticipant(session.id, "Reader", scope)
        assertTrue(editor.reassignSpeaker(session.id, SpeakerCorrectionScope.Utterances(setOf("unassigned")), null))
        assertTrue(editor.hideUtterance(session.id, "hidden"))
        val before = store.events(session.id).size
        reidentifyEarlier(store, heard, last, RoutedVoices.Decision(named, lines.associate { it.id to it.speaker }))
        assertEquals(before, store.events(session.id).size)
        val saved = store.transcript(session.id).associateBy { it.id }
        assertEquals(SpeakerLabel.LocalParticipant(manual), saved.getValue(first.id).speaker)
        assertEquals(SpeakerLabel.Unassigned, saved.getValue("unassigned").speaker)
        assertEquals(false, saved.containsKey("hidden"))
    }
}
