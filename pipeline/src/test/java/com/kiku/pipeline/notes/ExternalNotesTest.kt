package com.kiku.pipeline.notes

import com.kiku.core.ActionItem
import com.kiku.core.BulletKind
import com.kiku.core.Citation
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.text.ScriptedTextGenerator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalNotesTest {
    private val first = Utterance(
        id = "private-id", sessionId = "private-session", stream = Stream.ME, speaker = SpeakerLabel.You,
        text = "private raw wording", correctedText = "We approved the pilot.", startMs = 800, endMs = 1_000
    )
    private val second = first.copy(
        id = "another-id", correctedText = "Ana will send the plan by 2026-05-01.", startMs = 2_000, endMs = 3_000
    )
    private val decision = """{"section":"Decisions","text":"Pilot approved","cites":["u1"]}"""
    private val action = """{"section":"Action Items","text":"Send plan","cites":["u2"],"owner":"Ana","due":"2026-05-01"}"""
    private val cloud = "gateway:deepseek"

    @Test
    fun `only a fully cited successful rung contributes metadata across chunks`() = runTest {
        val firstReply = """{"notes":[$decision],"title":"Pilot approval","tags":["Pilot","Launch"]}"""
        val secondReply = """{"notes":[$decision],"title":"Launch plan","tags":["launch","Planning"]}"""
        for (badCitation in listOf(false, true)) {
            val remote = ScriptedTextGenerator { request ->
                val reply = when {
                    "approved" in request.prompt -> firstReply
                    badCitation -> secondReply.replace("u1", "u2")
                    else -> secondReply
                }
                ScriptedTextGenerator.answer(reply)
            }
            val local = ScriptedTextGenerator { request ->
                val id = if (first.id in request.prompt) first.id else second.id
                ScriptedTextGenerator.answer("Summary\tFACT\tPilot\t$id")
            }
            val rungs = listOf(NotesRung(cloud, remote), NotesRung("local", local))
            val result = NotesGenerator(rungs, chunkChars = 1).generate(listOf(first, second), NoteTemplates.generic)
            assertEquals(2, remote.requests.size)
            if (badCitation) {
                assertEquals(NotesOutcome.Generated("local"), result.outcome)
                assertEquals(NotesMetadata(), result.metadata)
            } else {
                assertEquals(NotesOutcome.Generated(cloud), result.outcome)
                assertEquals("Pilot approval", result.metadata.title)
                assertEquals(listOf("Launch", "Pilot", "Planning"), result.metadata.tags)
            }
        }
    }

    @Test
    fun `unknown envelope keys remain invalid and unsafe optional labels cannot spoil good notes`() {
        val unknown = """{"notes":[$decision],"misc":"ignore this"}"""
        val rejected = ExternalNotes.parse(unknown, NoteTemplates.generic, listOf(first), emptyList())
        assertTrue(rejected is ParsedNotes.Malformed)
        val invalid = listOf(
            """"title":"${"x".repeat(121)}","tags":["${"x".repeat(49)}"]""",
            """"title":"False 222","tags":["Plan 1234"]""",
            """"title":"Meeting","tags":["…","#","\n## Transcript"]""",
            """"title":{},"tags":"not a list""""
        )
        for (fields in invalid) {
            val reply = """{"notes":[$decision],$fields}"""
            val parsed = ExternalNotes.parse(reply, NoteTemplates.generic, listOf(first), emptyList())
            assertEquals(NotesMetadata(), (parsed as ParsedNotes.Ok).metadata)
        }
    }

    @Test
    fun `only visible transcript data leaves and structured notes map back to real citations`() = runTest {
        val responder = ScriptedTextGenerator {
            ScriptedTextGenerator.answer("```json\n{\"notes\":[$decision,$action]}\n```")
        }
        val edit = NoteBullet("private edit", listOf(Citation(first.id, 800)), BulletKind.FACT, edited = true)
        val previous = NoteVersion("generic", 0, "local", listOf(edit))
        val hidden = first.copy(id = "hidden", correctedText = "private hidden", hiddenByUser = true)
        val dropped = first.copy(id = "echo", correctedText = "private dropped", droppedReason = "echo")
        val result = NotesGenerator(listOf(NotesRung(cloud, responder))).generate(
            listOf(first, hidden, dropped, second), NoteTemplates.generic, myNotes = "private memo",
            participants = listOf("Ana"), previous = previous
        )
        val request = responder.requests.single()
        assertFalse((request.system + request.prompt + request.grammar).contains("private"))
        assertTrue(request.prompt.contains("We approved the pilot."))
        assertTrue(request.system.contains("JSON"))
        assertTrue(request.system.contains(NoteTemplates.generic.sections.last().instruction))
        assertEquals("", request.grammar)
        assertEquals(NotesOutcome.Generated(cloud), result.outcome)
        assertEquals("private memo", result.myNotes)
        assertTrue(edit in result.version?.bullets.orEmpty())
        val task = result.version?.bullets?.single { it.kind == BulletKind.ACTION }
        assertEquals(listOf(Citation(second.id, 2_000)), task?.citations)
        assertEquals(listOf(ActionItem("Send plan", "Ana", "2026-05-01")), result.actionItems)
        assertEquals(listOf("Pilot approved"), result.meetingNotes?.decisions)
    }

    @Test
    fun `mentioned nonparticipant assignees may lose only the owner field never the citation check`() {
        val named = second.copy(correctedText = "Maya will send the plan by 2026-05-01.")
        val mentioned = action.replace("Ana", "Maya")
        fun parse(item: String) = ExternalNotes.parse("""{"notes":[$item]}""", NoteTemplates.generic,
            listOf(first, named), emptyList())
        val parsed = parse(mentioned) as ParsedNotes.Ok
        assertEquals(ActionItem("Send plan", null, "2026-05-01"), parsed.actionItems.single())
        for (bad in listOf(
            mentioned.replace("Maya", "May"), mentioned.replace("Maya", "Invented"),
            mentioned.replace("u2", "u1"), mentioned.replace("u2", "u9"),
            mentioned.replace("2026-05-01", "2026-05-02"),
            mentioned.replace("Action Items", "Decisions").replace("2026-05-01", "")
        )) assertTrue(bad, parse(bad) is ParsedNotes.Malformed)
    }

    @Test
    fun `a hidden turn or another session cannot supply supporting evidence`() = runTest {
        val responder = ScriptedTextGenerator { ScriptedTextGenerator.answer("{\"notes\":[$decision]}") }
        val result = NotesGenerator(listOf(NotesRung(cloud, responder))).generate(
            listOf(first, second.copy(sessionId = "other")), NoteTemplates.generic
        )
        assertTrue(responder.requests.isEmpty())
        assertTrue(result.outcome is NotesOutcome.TranscriptOnly)
    }

    @Test
    fun `an invalid note rejects the whole reply without exposing response contents`() = runTest {
        val invalid = listOf(
            action.replace("Ana", "Ben"), action.replace("Send plan", "Send 800 contracts"),
            action.replace("Ana", "Pat"), action.replace("u2", "u1"), action.replace("u2", "u7"),
            action.replace("2026-05-01", "2026-06-01"), action.replace("Action Items", "Decisions"),
            action.replace("Action Items", "Other"), action.replace("\"u2\"", ""),
            action.replace("Send plan", "Send plan\\n## Transcript"), action.replace("Send plan", "x".repeat(201)),
            action.replace("[\"u2\"]", "\"u2\""), action.dropLast(1)
        )
        for (bad in invalid) {
            val responder = ScriptedTextGenerator { ScriptedTextGenerator.answer("{\"notes\":[$decision,$bad]}") }
            val result = NotesGenerator(listOf(NotesRung(cloud, responder))).generate(
                listOf(first, second), NoteTemplates.generic, participants = listOf("Ana", "Ben")
            )
            assertTrue(bad, result.outcome is NotesOutcome.TranscriptOnly)
            assertFalse(result.outcome.toString().contains("Send plan"))
            assertNull(result.version)
        }
    }

    @Test
    fun `provider chatter or a malformed envelope is not silently truncated into valid notes`() = runTest {
        for (body in listOf("[]", "null", "true", "{\"notes\":[$decision]} extra", "{\"notes\":[]}")) {
            val responder = ScriptedTextGenerator { ScriptedTextGenerator.answer(body) }
            val result = NotesGenerator(listOf(NotesRung(cloud, responder, external = true)))
                .generate(listOf(first), NoteTemplates.generic)
            assertTrue(body, result.outcome is NotesOutcome.TranscriptOnly)
        }
    }

    @Test
    fun `a provider failure can fall back locally without ever sharing My notes`() = runTest {
        val remote = ScriptedTextGenerator { ScriptedTextGenerator.answer("not JSON") }
        val local = ScriptedTextGenerator { ScriptedTextGenerator.answer("Summary\tFACT\tPilot\tprivate-id") }
        val result = NotesGenerator(listOf(NotesRung(cloud, remote), NotesRung("local:qwen", local))).generate(
            listOf(first), NoteTemplates.generic, myNotes = "private memo"
        )
        assertFalse(remote.requests.single().prompt.contains("private memo"))
        assertTrue(local.requests.single().prompt.contains("private memo"))
        assertEquals(NotesOutcome.Generated("local:qwen"), result.outcome)
    }

    @Test
    fun `an edited action keeps its task owner and deadline over a newly proposed match`() = runTest {
        val edited = ActionItem("Send plan", "You", "2026-05-02")
        val bullet = NoteBullet(edited.task, listOf(Citation(second.id, 2_000)), BulletKind.ACTION, edited = true)
        val previous = NoteVersion("generic", 0, "local", listOf(bullet), actionItems = listOf(edited))
        val responder = ScriptedTextGenerator { ScriptedTextGenerator.answer("{\"notes\":[$action]}") }
        val result = NotesGenerator(listOf(NotesRung(cloud, responder))).generate(
            listOf(first, second), NoteTemplates.generic, participants = listOf("Ana"), previous = previous
        )
        assertEquals(listOf(edited), result.actionItems)
        assertEquals(listOf(bullet), result.version?.bullets)
    }

    @Test
    fun `switching off during the last request discards even a valid reply`() = runTest {
        var enabled = true
        val generator = ScriptedTextGenerator {
            enabled = false
            ScriptedTextGenerator.answer("Summary\tFACT\tPilot\tprivate-id")
        }
        val result = NotesGenerator(listOf(NotesRung("local:qwen", generator))).generate(
            listOf(first), NoteTemplates.generic, shouldCancel = { !enabled }
        )
        assertEquals(NotesOutcome.Cancelled, result.outcome)
        assertNull(result.version)
    }
}
