package com.kiku.pipeline.notes

import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Test

/** Synthetic corrected action, with an explicitly rejected date; visible API output only. */
class ProviderReplyTest {
    @Test fun revisedDeadlineSurvivesAllThreeProviders() {
        val transcript = listOf(
            Utterance("u1", "s", Stream.THEM, SpeakerLabel.Them, "The first proposal was to send a report by 2026-05-01. It was not approved.", startMs = 0, endMs = 5000),
            Utterance("u2", "s", Stream.THEM, SpeakerLabel.Them, "Approved: we will run the Singapore pilot. No decision on Malaysia yet.", startMs = 5000, endMs = 10000),
            Utterance("u3", "s", Stream.THEM, SpeakerLabel.Them, "Mei will send the Singapore pilot report by 2026-05-12 instead. I confirm the assignment.", startMs = 10000, endMs = 15000),
        )
        val responses = listOf(
            """{"notes":[{"section":"Summary","text":"The first proposal to send a report by 2026-05-01 was not approved. The Singapore pilot is approved; no decision on Malaysia yet.","cites":["u1","u2"],"owner":null,"due":null},{"section":"Action Items","text":"Mei will send the Singapore pilot report by 2026-05-12.","cites":["u3"],"owner":"Mei","due":"2026-05-12"},{"section":"Decisions","text":"Approved: run the Singapore pilot. No decision on Malaysia yet.","cites":["u2"],"owner":null,"due":null}]}""",
            """{"notes":[{"section":"Summary","text":"First proposal to send a report by 2026-05-01 was not approved. Singapore pilot approved; no decision on Malaysia yet.","cites":["u1","u2"]},{"section":"Action Items","text":"Mei will send the Singapore pilot report by 2026-05-12.","cites":["u3"],"owner":"Mei","due":"2026-05-12"},{"section":"Decisions","text":"Approved: run the Singapore pilot. No decision on Malaysia yet.","cites":["u2"]}]}""",
            """{"notes":[{"section":"Summary","text":"The first proposal to send a report by 2026-05-01 was not approved. The Singapore pilot is approved; no decision on Malaysia yet.","cites":["u1","u2"]},{"section":"Decisions","text":"Run the Singapore pilot.","cites":["u2"]},{"section":"Action Items","text":"Mei will send the Singapore pilot report by 2026-05-12.","cites":["u3"],"owner":"Mei","due":"2026-05-12"}]}""",
            """{"notes":[{"section":"Summary","text":"No decision on Malaysia yet.","cites":["u2"],"owner":null,"due":null},{"section":"Action Items","text":"Mei will send the Singapore pilot report by 2026-05-12 instead.","cites":["u3"],"owner":"Mei","due":"2026-05-12"},{"section":"Decisions","text":"The first proposal to send a report by 2026-05-01 was not approved.","cites":["u1"],"owner":null,"due":null},{"section":"Decisions","text":"The Singapore pilot was approved.","cites":["u2"],"owner":null,"due":null}]}""",
            """{"notes":[{"section":"Summary","text":"The Singapore pilot is approved; Malaysia remains undecided. The first proposal (report by 2026-05-01) was not approved.","cites":["u1","u2"],"owner":null,"due":null},{"section":"Decisions","text":"We will run the Singapore pilot. No decision on Malaysia yet.","cites":["u2"],"owner":null,"due":null},{"section":"Action Items","text":"Mei will send the Singapore pilot report by 2026-05-12 (replacing the unapproved 2026-05-01 proposal).","cites":["u1","u3"],"owner":"Mei","due":"2026-05-12"}]}""",
            """{"notes":[{"section":"Summary","text":"Singapore pilot approved; Malaysia undecided. Original 2026-05-01 report proposal not approved.","cites":["u1","u2"],"owner":null,"due":null},{"section":"Decisions","text":"Run the Singapore pilot. No decision on Malaysia yet.","cites":["u2"],"owner":null,"due":null},{"section":"Action Items","text":"Mei will send the Singapore pilot report by 2026-05-12.","cites":["u3"],"owner":"Mei","due":"2026-05-12"}]}""",
            """{"notes":[{"section":"Summary","text":"Proposal to send a report by 2026-05-01 was not approved.","cites":["u1"],"owner":null,"due":null},{"section":"Summary","text":"Singapore pilot was approved; no decision was made on Malaysia yet.","cites":["u2"],"owner":null,"due":null},{"section":"Decisions","text":"Approved: we will run the Singapore pilot.","cites":["u2"],"owner":null,"due":null},{"section":"Action Items","text":"Mei will send the Singapore pilot report by 2026-05-12.","cites":["u3"],"owner":"Mei","due":"2026-05-12"}]}""",
        )
        for (text in responses) {
            val result = ExternalNotes.parse(text, NoteTemplates.generic, transcript, listOf("Mei", "Leon"))
            check(result is ParsedNotes.Ok) { "Reply ${responses.indexOf(text)} was rejected: $result" }
            val action = result.actionItems.single()
            assertEquals("Mei", action.owner)
            assertEquals("2026-05-12", action.dueIsoDate)
        }
    }
}
