package com.kiku.pipeline.session

import com.kiku.core.ActionItem
import com.kiku.core.CaptureTier
import com.kiku.core.MeetingNotes
import com.kiku.core.SessionMeta
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** `openoats/v1` is a contract with another app, so every rule is asserted rather than assumed (ADR-0007). */
class MeetingFileTest {

    private val zone = ZoneId.of("Asia/Singapore")
    private val meta = SessionMeta(
        id = "01j-session",
        startedAtMs = 1_761_000_000_000, // 2025-10-21 06:40 Asia/Singapore (checked, not guessed)
        endedAtMs = 1_761_003_600_000,
        captureTier = CaptureTier.PLAYBACK,
        liveModelId = "parakeet-tdt-0.6b-v3-int8",
        participants = listOf("Ana", "Ben")
    )

    private fun utterance(
        text: String,
        speaker: SpeakerLabel = SpeakerLabel.You,
        startMs: Long = 65_000,
        dropped: String? = null
    ) = Utterance(
        id = "u1",
        sessionId = meta.id,
        stream = if (speaker == SpeakerLabel.You) Stream.ME else Stream.THEM,
        speaker = speaker,
        text = text,
        startMs = startMs,
        endMs = startMs + 2_000,
        droppedReason = dropped
    )

    @Test
    fun `file name sorts lexically like it sorts chronologically`() {
        val early = MeetingFile.fileName(meta.copy(startedAtMs = 1_761_000_000_000), "Standup", zone)
        val later = MeetingFile.fileName(meta.copy(startedAtMs = 1_761_003_600_000), "Standup", zone)
        assertTrue("$early must sort before $later", early < later)
        assertTrue(early.endsWith("-standup.md"))
    }

    @Test
    fun `kebab keeps letters and digits and collapses everything else`() {
        assertEquals("roadmap-review-q4", MeetingFile.kebab("Roadmap review: Q4 ✅"))
        assertEquals("a-b", MeetingFile.kebab("  --A   B--  "))
        assertEquals("meeting", MeetingFile.kebab("!!!"))
    }

    @Test
    fun `a title with quotes and a colon survives a round trip`() {
        val tricky = """Q4 "roadmap": what changed?"""
        val rendered = MeetingFile.render(meta, tricky, null, listOf(utterance("hello")), zone)
        val parsed = MeetingFile.parse(rendered)
        assertEquals(tricky, parsed.title)
        assertEquals(tricky, parsed.frontmatter["title"])
    }

    @Test
    fun `every transcript line matches the format regex`() {
        val transcript = listOf(
            utterance("hi there"),
            utterance("and back", SpeakerLabel.Them),
            utterance("named", SpeakerLabel.Named(SpeakerId("p1"), "Ana"))
        )
        val lines = MeetingFile.render(meta, "T", null, transcript, zone).lines()
        val rendered = lines.filter { it.startsWith("[") }
        assertEquals(3, rendered.size)
        rendered.forEach { line ->
            assertNotNull("does not match openoats/v1: $line", MeetingFile.TRANSCRIPT_LINE.matchEntire(line))
        }
        assertEquals("You", MeetingFile.parseTranscriptLine(rendered[0])?.speaker)
        assertEquals("Them", MeetingFile.parseTranscriptLine(rendered[1])?.speaker)
        assertEquals("Ana", MeetingFile.parseTranscriptLine(rendered[2])?.speaker)
    }

    @Test
    fun `a multi-line utterance is written as one line`() {
        val rendered = MeetingFile.render(meta, "T", null, listOf(utterance("first\nsecond\tthird")), zone)
        val line = rendered.lines().first { it.startsWith("[") }
        assertNotNull("newlines must not survive into a transcript line", MeetingFile.TRANSCRIPT_LINE.matchEntire(line))
        assertTrue(line.endsWith("first second third"))
    }

    @Test
    fun `a speaker name cannot break the line`() {
        val hostile = SpeakerLabel.Named(SpeakerId("p1"), "Ana** [x]: y")
        val line = MeetingFile.render(meta, "T", null, listOf(utterance("hi", hostile)), zone)
            .lines().first { it.startsWith("[") }
        assertNotNull(MeetingFile.TRANSCRIPT_LINE.matchEntire(line))
        assertTrue(line.contains("**Ana x y:**"))
    }

    @Test
    fun `the transcript is the last section and the model sections come first`() {
        val rendered = MeetingFile.render(meta, "T", MeetingNotes("sum"), listOf(utterance("hi")), zone)
        val summary = rendered.indexOf("## Summary")
        val actions = rendered.indexOf("## Action Items")
        val decisions = rendered.indexOf("## Decisions")
        val transcript = rendered.indexOf("## Transcript")
        assertTrue(summary in 1 until actions)
        assertTrue(actions < decisions)
        assertTrue(decisions < transcript)
    }

    @Test
    fun `action items are task then owner then due, one line each`() {
        val line = MeetingFile.renderActionItem(ActionItem("Send the deck", "Ana", "2026-11-01"))
        assertEquals("- [ ] Send the deck [owner:: Ana] [due:: 2026-11-01]", line)
        assertEquals("- [ ] Just a task", MeetingFile.renderActionItem(ActionItem("Just a task")))
    }

    @Test
    fun `an action item rejects a malformed due date`() {
        val thrown = runCatching { ActionItem("x", dueIsoDate = "1 Nov 2026") }.exceptionOrNull()
        assertTrue("a bad due date must fail loudly", thrown is IllegalArgumentException)
    }

    @Test
    fun `frontmatter stays inside the forty line limit with many participants`() {
        val big = meta.copy(participants = (1..12).map { "Person $it" })
        val rendered = MeetingFile.render(big, "T", null, listOf(utterance("hi")), zone)
        val frontmatter = rendered.lines().takeWhile { it != "---" || rendered.lines().indexOf(it) == 0 }
        val close = rendered.lines().drop(1).indexOfFirst { it == "---" } + 2
        assertTrue("frontmatter is $close lines", close <= 40)
        assertEquals(13, MeetingFile.parse(rendered).participants.size) // all declared speakers plus the spoken You
        assertNotNull(frontmatter)
    }

    @Test
    fun `transcript-only stage omits generated sections as upstream specifies`() {
        val rendered = MeetingFile.render(meta, "T", null, listOf(utterance("hi")), zone)
        assertTrue(!rendered.contains("## Summary"))
        assertTrue(!rendered.contains("## Decisions"))
        assertTrue(rendered.contains("## Transcript"))
    }

    @Test
    fun `a dropped echo never reaches the transcript`() {
        val transcript = listOf(utterance("kept"), utterance("echo", dropped = "echo of You 0.91"))
        val rendered = MeetingFile.render(meta, "T", null, transcript, zone)
        assertTrue(rendered.contains("kept"))
        assertTrue(!rendered.contains("echo"))
    }

    @Test
    fun `kiku extras ride in x_ fields that a plain parser ignores`() {
        val parsed = MeetingFile.parse(MeetingFile.render(meta, "T", null, emptyList(), zone))
        assertEquals("openoats/v1", parsed.frontmatter["schema"])
        assertEquals("PLAYBACK", parsed.frontmatter["x_kiku_capture_tier"])
        assertEquals("01j-session", parsed.frontmatter["x_kiku_session_id"])
        assertEquals("parakeet-tdt-0.6b-v3-int8", parsed.frontmatter["x_kiku_live_model"])
        assertNull(parsed.frontmatter["x_kiku_final_model"])
    }

    @Test
    fun `a file without frontmatter still yields its heading`() {
        val parsed = MeetingFile.parse("# Plain meeting\n\n[00:00:05] **You:** hi\n")
        assertEquals("Plain meeting", parsed.title)
        assertEquals(1, parsed.transcript.size)
        assertEquals(5_000L, parsed.transcript.first().startMs)
    }
}
