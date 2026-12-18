package com.kiku.pipeline.notes

import com.kiku.core.BulletKind
import com.kiku.core.Citation
import com.kiku.core.CleanupStatus
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.text.ScriptedTextGenerator
import com.kiku.pipeline.text.TextFailureReport
import com.kiku.pipeline.text.TextFailureStage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR-0010/0027: chain order, chunking, citations, cancellation and transcript-only honesty. */
class NotesGeneratorTest {

    @Test
    fun `the system rung's cited notes become a version and meeting sections`() = runTest {
        val generator = ScriptedTextGenerator("system") {
            ScriptedTextGenerator.answer(
                "Summary\tFACT\tAcme wants 40 seats\tu1\t\t\n" +
                    "Action Items\tACTION\tSend the pricing deck\tu1\tAna\t2026-05-01"
            )
        }
        val result = NotesGenerator(listOf(NotesRung("mlkit", generator))).generate(
            transcript(2), NoteTemplates.generic, participants = listOf("Ana")
        )

        assertEquals(NotesOutcome.Generated("mlkit"), result.outcome)
        assertEquals("mlkit", result.version?.engine)
        assertEquals(listOf("u1"), result.version?.bullets?.first()?.citations?.map { it.utteranceId })
        assertEquals("Acme wants 40 seats", result.meetingNotes?.summary)
        assertEquals("Ana", result.meetingNotes?.actionItems?.single()?.owner)
        assertEquals("2026-05-01", result.actionItems.single().dueIsoDate)
        assertTrue(result.markdown.contains("[due:: 2026-05-01]"))
        assertEquals(1, result.stats.modelCalls)
    }

    @Test
    fun `a malformed system rung falls through to the local rung`() = runTest {
        val broken = ScriptedTextGenerator("system") { ScriptedTextGenerator.answer("not the contract") }
        val local = ScriptedTextGenerator("local") { request ->
            ScriptedTextGenerator.answer(lineFor(request, "Summary"))
        }
        val result = NotesGenerator(listOf(NotesRung("mlkit", broken), NotesRung("local:qwen", local)))
            .generate(transcript(2), NoteTemplates.generic)

        assertEquals(NotesOutcome.Generated("local:qwen"), result.outcome)
        assertEquals("local:qwen", result.version?.engine)
        assertEquals(2, result.stats.attempts.size)
        assertTrue(result.stats.attempts.first().reason.orEmpty().isNotBlank())
    }

    @Test
    fun `every rung failing is an explicit transcript-only result`() = runTest {
        val broken = ScriptedTextGenerator("system") { ScriptedTextGenerator.answer("no") }
        val result = NotesGenerator(listOf(NotesRung("mlkit", broken))).generate(
            transcript(2), NoteTemplates.generic
        )

        assertTrue(result.outcome is NotesOutcome.TranscriptOnly)
        assertNull(result.version)
        assertTrue(result.sections.isEmpty())
        assertTrue(result.markdown.isEmpty())
        assertTrue((result.outcome as NotesOutcome.TranscriptOnly).reason.contains("mlkit"))
    }

    @Test
    fun `long transcripts are chunked with visible progress`() = runTest {
        val generator = ScriptedTextGenerator("local") { request ->
            ScriptedTextGenerator.answer(lineFor(request, "Summary"))
        }
        val progress = mutableListOf<NotesProgress>()
        val result = NotesGenerator(listOf(NotesRung("local:qwen", generator)), chunkChars = 60).generate(
            transcript(12), NoteTemplates.generic, onProgress = { progress += it }
        )

        assertTrue("expected multiple chunks", result.stats.totalChunks > 1)
        assertEquals(result.stats.totalChunks, result.version?.bullets?.size)
        assertEquals(result.stats.totalChunks, result.stats.modelCalls)
        assertEquals(result.stats.totalChunks, progress.last().completedChunks)
        assertEquals(result.stats.totalChunks, progress.last().totalChunks)
    }

    @Test
    fun `cancellation stops between chunks and keeps no partial version`() = runTest {
        var cancel = false
        val generator = ScriptedTextGenerator("local") { request ->
            cancel = true
            ScriptedTextGenerator.answer(lineFor(request, "Summary"))
        }
        val result = NotesGenerator(listOf(NotesRung("local:qwen", generator)), chunkChars = 60).generate(
            transcript(12), NoteTemplates.generic, shouldCancel = { cancel }
        )

        assertEquals(NotesOutcome.Cancelled, result.outcome)
        assertNull(result.version)
        assertEquals(1, result.stats.completedChunks)
        assertEquals(1, result.stats.modelCalls)
    }

    @Test
    fun `an incomplete generation is not trusted`() = runTest {
        val generator = ScriptedTextGenerator("local") {
            ScriptedTextGenerator.answer(lineFor(it, "Summary"), complete = false)
        }
        val result = NotesGenerator(listOf(NotesRung("local:qwen", generator)))
            .generate(transcript(2), NoteTemplates.generic)

        assertTrue(result.outcome is NotesOutcome.TranscriptOnly)
        assertNull(result.version)
    }

    @Test
    fun `edited bullets survive regeneration`() = runTest {
        val previous = NoteVersion(
            templateId = "generic",
            generatedAtMs = 1,
            engine = "mlkit",
            bullets = listOf(
                NoteBullet(
                    text = "My edited line",
                    citations = listOf(Citation("u1", 1_000)),
                    kind = BulletKind.FACT,
                    edited = true
                )
            )
        )
        val generator = ScriptedTextGenerator("local") { request ->
            ScriptedTextGenerator.answer(lineFor(request, "Summary", "Model line"))
        }
        val result = NotesGenerator(listOf(NotesRung("local:qwen", generator)))
            .generate(transcript(2), NoteTemplates.generic, previous = previous)

        val texts = result.version?.bullets?.map { it.text }.orEmpty()
        assertTrue(texts.any { it.startsWith("Model line") })
        assertTrue(texts.contains("My edited line"))
        assertTrue(result.sections.first { it.heading == "Summary" }.bullets.any { it.edited })
    }

    @Test
    fun `previous action owner and due date survive an edited action bullet`() = runTest {
        val previous = NoteVersion(
            templateId = "generic",
            generatedAtMs = 1,
            engine = "mlkit",
            bullets = listOf(
                NoteBullet(
                    text = "Send the pricing deck",
                    citations = listOf(Citation("u1", 1_000)),
                    kind = BulletKind.ACTION,
                    edited = true
                )
            )
        )
        val generator = ScriptedTextGenerator("local") { request ->
            ScriptedTextGenerator.answer(lineFor(request, "Summary"))
        }
        val result = NotesGenerator(listOf(NotesRung("local:qwen", generator))).generate(
            transcript(2),
            NoteTemplates.generic,
            previous = previous,
            previousActionItems = listOf(com.kiku.core.ActionItem("Send the pricing deck", "Ana", "2026-05-01"))
        )

        val action = result.actionItems.single()
        assertEquals("Ana", action.owner)
        assertEquals("2026-05-01", action.dueIsoDate)
    }

    @Test
    fun `a generated version stores the exact visible input revision`() = runTest {
        val generator = ScriptedTextGenerator("local") { request ->
            ScriptedTextGenerator.answer(lineFor(request, "Summary"))
        }
        val visible = transcript(2)
        val hidden = visible.first().copy(id = "hidden", hiddenByUser = true)
        val result = NotesGenerator(listOf(NotesRung("local:qwen", generator))).generate(
            visible + hidden, NoteTemplates.generic, participants = listOf("Ana", "Ben")
        )

        assertEquals(TranscriptRevision.of(visible, listOf("Ana", "Ben")),
            result.version?.transcriptRevision)
    }

    @Test
    fun `My notes are preserved verbatim and passed to the model`() = runTest {
        val generator = ScriptedTextGenerator("local") { request ->
            assertTrue(request.prompt.contains("they want the 40-seat tier"))
            ScriptedTextGenerator.answer(lineFor(request, "Summary"))
        }
        val myNotes = "they want the 40-seat tier\nask about SSO"
        val result = NotesGenerator(listOf(NotesRung("local:qwen", generator)))
            .generate(transcript(2), NoteTemplates.generic, myNotes = myNotes)

        assertEquals(myNotes, result.myNotes)
        assertTrue(result.markdown.startsWith("## My notes"))
        assertEquals(true, result.version?.afterMyNotesEdit)
    }

    @Test
    fun `no configured rung is transcript-only with a named reason`() = runTest {
        val result = NotesGenerator(emptyList()).generate(transcript(2), NoteTemplates.generic)
        assertTrue(result.outcome is NotesOutcome.TranscriptOnly)
        assertTrue((result.outcome as NotesOutcome.TranscriptOnly).reason.contains("no notes engine"))
        assertNull(result.version)
    }

    @Test
    fun `an empty transcript never calls a model`() = runTest {
        val generator = ScriptedTextGenerator("local") { error("must not be called") }
        val result = NotesGenerator(listOf(NotesRung("local:qwen", generator)))
            .generate(emptyList(), NoteTemplates.generic)

        assertTrue(result.outcome is NotesOutcome.TranscriptOnly)
        assertTrue(result.stats.attempts.isEmpty())
    }

    @Test
    fun `a grammar-shaped fact owner and due line is rejected before the next rung`() = runTest {
        // The old grammar allowed this on every heading; the parser rejected it as a non-action owner/due.
        val oldGrammarLegal = ScriptedTextGenerator("qwen") {
            ScriptedTextGenerator.answer("Summary\tFACT\tNeed the 40-seat tier\tu1\tYou\t2024-01-01")
        }
        val local = ScriptedTextGenerator("local") { request ->
            ScriptedTextGenerator.answer(lineFor(request, "Summary"))
        }
        val result = NotesGenerator(
            listOf(NotesRung("local:qwen", oldGrammarLegal), NotesRung("local:qwen-next", local))
        ).generate(transcript(2), NoteTemplates.generic)

        assertEquals(NotesOutcome.Generated("local:qwen-next"), result.outcome)
        val first = result.stats.attempts.first().failure
        assertEquals(NotesFailurePhase.PARSE, first?.phase)
        assertEquals("malformed_output", first?.code)
        assertTrue(first?.reason.orEmpty().contains("only action"))
    }

    @Test
    fun `a runtime load failure keeps its stage code and safe cause`() = runTest {
        val generator = ScriptedTextGenerator("local") {
            throw RuntimeFailure(
                stage = TextFailureStage.LOAD,
                code = "MODEL_LOAD_FAILED",
                safeCause = "model_load_failed",
                message = "model_load_failed"
            )
        }
        val result = NotesGenerator(listOf(NotesRung("local:qwen", generator)))
            .generate(transcript(2), NoteTemplates.generic)

        val failure = result.stats.attempts.single().failure
        assertEquals(NotesFailurePhase.LOAD, failure?.phase)
        assertEquals("MODEL_LOAD_FAILED", failure?.code)
        assertEquals("model_load_failed", failure?.safeCause)
        assertTrue(failure?.reason.orEmpty().contains("load: MODEL_LOAD_FAILED: model_load_failed"))
    }

    @Test
    fun `a generic exception reports its type but never its message`() = runTest {
        val generator = ScriptedTextGenerator("local") {
            throw RuntimeException("SECRET transcript sentence")
        }
        val result = NotesGenerator(listOf(NotesRung("local:qwen", generator)))
            .generate(transcript(2), NoteTemplates.generic)

        val attempt = result.stats.attempts.single()
        assertEquals(NotesFailurePhase.GENERATION, attempt.failure?.phase)
        assertEquals("RuntimeException", attempt.failure?.code)
        assertNull(attempt.failure?.safeCause)
        assertFalse(attempt.reason.orEmpty().contains("SECRET"))
    }

    @Test
    fun `every runtime stage maps to its notes failure phase`() = runTest {
        val stages = mapOf(
            TextFailureStage.LOAD to NotesFailurePhase.LOAD,
            TextFailureStage.GRAMMAR to NotesFailurePhase.GRAMMAR,
            TextFailureStage.CONTEXT to NotesFailurePhase.CONTEXT,
            TextFailureStage.GENERATION to NotesFailurePhase.GENERATION
        )
        stages.forEach { (stage, phase) ->
            val generator = ScriptedTextGenerator("local") {
                throw RuntimeFailure(stage = stage, code = stage.name, safeCause = null, message = stage.name)
            }
            val result = NotesGenerator(listOf(NotesRung("local:qwen", generator)))
                .generate(transcript(2), NoteTemplates.generic)

            assertEquals(phase, result.stats.attempts.single().failure?.phase)
        }
    }

    @Test
    fun `an incomplete output is a generation failure rather than a parse failure`() = runTest {
        val generator = ScriptedTextGenerator("local") {
            ScriptedTextGenerator.answer(lineFor(it, "Summary"), complete = false)
        }
        val result = NotesGenerator(listOf(NotesRung("local:qwen", generator)))
            .generate(transcript(2), NoteTemplates.generic)

        val failure = result.stats.attempts.single().failure
        assertEquals(NotesFailurePhase.GENERATION, failure?.phase)
        assertEquals("incomplete_output", failure?.code)
    }

    @Test
    fun `empty output is named as an empty output rather than a parse failure`() = runTest {
        val generator = ScriptedTextGenerator("local") { ScriptedTextGenerator.answer("   ") }
        val result = NotesGenerator(listOf(NotesRung("local:qwen", generator)))
            .generate(transcript(2), NoteTemplates.generic)

        val failure = result.stats.attempts.single().failure
        assertEquals(NotesFailurePhase.EMPTY_OUTPUT, failure?.phase)
        assertEquals("empty_output", failure?.code)
    }

    @Test
    fun `a malformed answer's reason does not repeat its text`() = runTest {
        val generator = ScriptedTextGenerator("local") {
            ScriptedTextGenerator.answer("Summary\tFACT\tSECRET salary band\t\t\t")
        }
        val result = NotesGenerator(listOf(NotesRung("local:qwen", generator)))
            .generate(transcript(2), NoteTemplates.generic)

        val failure = result.stats.attempts.single().failure
        assertEquals(NotesFailurePhase.PARSE, failure?.phase)
        assertFalse(failure?.reason.orEmpty().contains("SECRET"))
    }

    private fun lineFor(
        request: com.kiku.pipeline.text.GenerationRequest,
        heading: String,
        text: String = "Point"
    ): String {
        val id = Regex("\\[(u\\d+)]").find(request.prompt)?.groupValues?.get(1) ?: "u1"
        return "$heading\tFACT\t$text $id\t$id\t\t"
    }

    private fun transcript(count: Int): List<Utterance> = (1..count).map { index ->
        Utterance(
            id = "u$index",
            sessionId = "s1",
            stream = if (index % 2 == 0) Stream.THEM else Stream.ME,
            speaker = if (index % 2 == 0) SpeakerLabel.Them else SpeakerLabel.You,
            text = "utterance number $index",
            cleanupStatus = CleanupStatus.PENDING,
            startMs = index * 1_000L,
            endMs = index * 1_000L + 800
        )
    }

    private class RuntimeFailure(
        override val stage: TextFailureStage,
        override val code: String,
        override val safeCause: String?,
        message: String
    ) : RuntimeException(message), TextFailureReport
}
