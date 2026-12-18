package com.kiku.app.controller

import com.kiku.core.CleanupStatus
import com.kiku.core.RawWordTiming
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource
import com.kiku.pipeline.text.GeneratedText
import com.kiku.pipeline.text.GenerationRequest
import com.kiku.pipeline.text.TextGenerator
import com.kiku.pipeline.transcript.CleanupMarkers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Test

class CleanupStageTest {

    @Test
    fun `only formatted ASR without a reader edit reaches the model`() = runTest {
        val formatted = line(1, "Okay we will meet tomorrow", "okay we will meet tomorrow")
        val manual = line(2, "Manual text.").copy(source = UtteranceSource.MANUAL)
        val corrected = line(3, "Original formatting.").copy(correctedText = "Reader text.")
        val rawOnly = line(4, null)
        val imported = line(5, "Imported transcript.").copy(source = UtteranceSource.IMPORTED)
        val lines = listOf(formatted, manual, corrected, rawOnly, imported)
        val accepted = "Okay, we will meet tomorrow."
        val model = FakeGenerator { answer(accepted) }

        assertEquals(listOf(formatted.copy(cleaned = accepted), manual, corrected, rawOnly, imported),
            stage(model).apply(lines))
        assertEquals(listOf(formatted.cleaned), model.requests.map { it.prompt })
    }

    @Test
    fun `no eligible lines leaves the model unopened including an empty reader correction`() = runTest {
        val lines = listOf(line(1, null), line(2, " ", "Raw text."), line(3, "Formatted.").copy(correctedText = ""))
        var opens = 0
        val stage = CleanupStage(openGenerator = { opens++; null }, nowMs = { 0L })

        assertSame(lines, stage.apply(lines))
        assertEquals(0, opens)
    }

    @Test
    fun `a missing model preserves the rules result`() = runTest {
        val lines = listOf(line(1, "Part of the plan: $10."))
        var opens = 0
        val stage = CleanupStage(openGenerator = { opens++; null }, nowMs = { 0L })

        assertSame(lines, stage.apply(lines))
        assertEquals(1, opens)
    }

    @Test
    fun `blank guarded incomplete and failed answers preserve formatted text and status`() = runTest {
        val formatted = line(1, "We owe a total of  $10.", "we owe a total of  $10.")
            .copy(cleanupStatus = CleanupStatus.SKIPPED)
        val models = listOf(
            FakeGenerator { answer("") },
            FakeGenerator { answer("We owe a total of $20.") },
            FakeGenerator { answer("We owe a total of $10", complete = false) },
            FakeGenerator { error("runtime unavailable") }
        )

        for (model in models) {
            assertEquals(listOf(formatted), stage(model).apply(listOf(formatted)))
            assertEquals(formatted.cleaned, model.requests.single().prompt)
            assertEquals(1, model.closes)
        }
    }

    @Test
    fun `a model cannot delete a spoken retraction`() = runTest {
        val formatted = line(1, "We will hold the release Thursday, no, Friday.")
        val model = FakeGenerator { answer("We will hold the release Friday.") }

        assertEquals(listOf(formatted), stage(model).apply(listOf(formatted)))
        assertEquals(formatted.cleaned, model.requests.single().prompt)
    }

    @Test
    fun `same script names and switches cannot be replaced or recased`() = runTest {
        val formatted = line(1, "Kavitha can send the file selepas lunch.")
        for (candidate in listOf(
            "Kavita can send the file selepas lunch.",
            "Kavitha can send the file after lunch.",
            "KAVITHA can send the file selepas lunch."
        )) {
            val model = FakeGenerator { answer(candidate) }
            assertEquals(candidate, listOf(formatted), stage(model).apply(listOf(formatted)))
            assertEquals(formatted.cleaned, model.requests.single().prompt)
        }
    }

    @Test
    fun `code switched speech keeps the particle and its repetition`() = runTest {
        val formatted = line(1, "நாளைக்கு we can send the file lah lah.")
        for (candidate in listOf(
            "நாளைக்கு we can send the file lah.",
            "நாளைக்கு we can send the file.",
            "Tomorrow we can send the file lah lah."
        )) {
            val model = FakeGenerator { answer(candidate) }
            assertEquals(candidate, listOf(formatted), stage(model).apply(listOf(formatted)))
            assertEquals(formatted.cleaned, model.requests.single().prompt)
        }
    }

    @Test
    fun `clock values and spoken edit words stay in order`() = runTest {
        val formatted = line(1, "Meet at 09:30, no, 10:30, scratch that, call Arun.")
        for (candidate in listOf(
            "Meet at 09:31, no, 10:30, scratch that, call Arun.",
            "Meet at 10:30, no, 09:30, scratch that, call Arun.",
            "Meet at 09:30, no, 10:30, call Arun."
        )) {
            val model = FakeGenerator { answer(candidate) }
            assertEquals(candidate, listOf(formatted), stage(model).apply(listOf(formatted)))
            assertEquals(formatted.cleaned, model.requests.single().prompt)
        }
    }

    @Test
    fun `valid punctuation preserves raw word timings and reader edits`() = runTest {
        val timed = line(1, "09:30 is fine").copy(
            stream = Stream.ME,
            speaker = SpeakerLabel.You,
            startMs = 5_000,
            endMs = 5_600,
            rawWordTimings = listOf(
                RawWordTiming("09:30", 80_000, 84_800),
                RawWordTiming("is", 84_800, 86_400),
                RawWordTiming("fine", 86_400, 89_600)
            )
        )
        val edited = line(2, "We can call after lunch.").copy(correctedText = "We can call at noon.")
        val accepted = "09:30 is fine."
        val model = FakeGenerator { answer(accepted) }

        assertEquals(listOf(timed.copy(cleaned = accepted), edited), stage(model).apply(listOf(timed, edited)))
        assertEquals(timed.cleaned, model.requests.single().prompt)
    }

    @Test
    fun `older formatting that lost words is kept and never sent to the model`() = runTest {
        val first = line(1, "First we should check the release notes")
        val lossy = line(2, "We will hold the release Friday.", "we will hold the release Thursday no Friday")
        val last = line(3, "Then we can tell the team")
        val model = FakeGenerator { request -> answer("${request.prompt}.") }
        var opens = 0
        val stage = CleanupStage(openGenerator = { opens++; model }, nowMs = { 0L })
        val legacyOnly = listOf(lossy)

        assertSame(legacyOnly, stage.apply(legacyOnly))
        assertEquals(0, opens)
        assertEquals(
            listOf(first.copy(cleaned = "${first.cleaned}."), lossy, last.copy(cleaned = "${last.cleaned}.")),
            stage.apply(listOf(first, lossy, last))
        )
        assertEquals(listOf(first.cleaned, last.cleaned), model.requests.map { it.prompt })
        assertEquals(1, opens)
    }

    @Test
    fun `malformed batch markers retry formatted lines separately and in order`() = runTest {
        val first = line(1, "We will hold the release Thursday, no, Friday")
        val second = line(2, "We have a budget of $10.")
        val accepted = "We will hold the release Thursday, no, Friday."
        val model = FakeGenerator { request ->
            when {
                request.prompt.startsWith("[[1]]") -> answer("[[999999999999999999999]] ${first.cleaned}")
                request.prompt == first.cleaned -> answer(accepted)
                else -> answer("We have a budget of $20.")
            }
        }

        assertEquals(listOf(first.copy(cleaned = accepted), second), stage(model).apply(listOf(first, second)))
        assertEquals(listOf(CleanupMarkers.encode(listOfNotNull(first.cleaned, second.cleaned)),
            first.cleaned, second.cleaned), model.requests.map { it.prompt })
    }

    @Test
    fun `a marked batch cannot move protected tokens between lines`() = runTest {
        val lines = listOf(line(1, "The first item costs $10."), line(2, "The second item costs $20."))
        val model = FakeGenerator {
            answer("[[1]] The first item costs $20.\n[[2]] The second item costs $10.")
        }

        assertEquals(lines, stage(model).apply(lines))
        assertEquals(1, model.requests.size)
    }

    @Test
    fun `a marked batch cannot swap unquoted names between lines`() = runTest {
        val lines = listOf(
            line(1, "We booked the studio for Kavitha."),
            line(2, "We booked the lobby for Harish.")
        )
        val model = FakeGenerator {
            answer("[[1]] We booked the studio for Harish.\n[[2]] We booked the lobby for Kavitha.")
        }

        assertEquals(lines, stage(model).apply(lines))
        assertEquals(CleanupMarkers.encode(lines.mapNotNull { it.cleaned }), model.requests.single().prompt)
    }

    @Test
    fun `a valid marked batch applies punctuation without changing order or raw text`() = runTest {
        val first = line(1, "We will hold the release Thursday, no, Friday", "we will hold the release Thursday no Friday")
        val second = line(2, "We have a budget of $10 for the launch")
        val firstAccepted = "We will hold the release Thursday, no, Friday."
        val secondAccepted = "We have a budget of $10 for the launch."
        val model = FakeGenerator { answer("[[1]] $firstAccepted\n[[2]] $secondAccepted") }

        assertEquals(
            listOf(first.copy(cleaned = firstAccepted), second.copy(cleaned = secondAccepted)),
            stage(model).apply(listOf(first, second))
        )
        assertEquals(CleanupMarkers.encode(listOfNotNull(first.cleaned, second.cleaned)), model.requests.single().prompt)
    }

    @Test
    fun `cancellation in a batch propagates without retry and closes the model`() = runTest {
        val lines = listOf(line(1, "First line."), line(2, "Second line."))
        val model = FakeGenerator { request ->
            if (request.prompt.startsWith("[[1]]")) throw CancellationException("cancel cleanup")
            answer(request.prompt)
        }

        val cancelled = try {
            stage(model).apply(lines)
            null
        } catch (failure: CancellationException) {
            failure
        }
        assertNotNull(cancelled)
        assertEquals(1, model.requests.size)
        assertEquals(1, model.closes)
    }

    @Test
    fun `the final stage budget also limits individual retries`() = runTest {
        val lines = listOf(line(1, "First line."), line(2, "Second line."))
        var now = 0L
        val model = FakeGenerator { request ->
            if (request.prompt.startsWith("[[1]]")) {
                now = 89_000L
                answer("Missing markers.")
            } else {
                now = 90_000L
                answer(request.prompt)
            }
        }

        assertEquals(lines, stage(model) { now }.apply(lines))
        assertEquals(listOf(60_000L, 1_000L), model.requests.map { it.deadlineMs })
    }

    private fun line(id: Int, cleaned: String?, raw: String = cleaned ?: "raw line $id") = Utterance(
        id = "u$id", sessionId = "meeting", stream = Stream.THEM, speaker = SpeakerLabel.Them,
        text = raw, cleaned = cleaned, cleanupStatus = CleanupStatus.COMPLETED, startMs = 0, endMs = 1000
    )

    private fun stage(model: FakeGenerator, nowMs: () -> Long = { 0L }) =
        CleanupStage(openGenerator = { model }, nowMs = nowMs)

    private class FakeGenerator(private val generateAnswer: (GenerationRequest) -> GeneratedText) : TextGenerator {
        override val providerId = "fake"
        val requests = mutableListOf<GenerationRequest>()
        var closes = 0

        override suspend fun generate(request: GenerationRequest): GeneratedText {
            requests += request
            return generateAnswer(request)
        }

        override fun close() { closes++ }
    }

    private companion object {
        fun answer(text: String, complete: Boolean = true) = GeneratedText(text, "fake", 0, 0, complete)
    }
}
