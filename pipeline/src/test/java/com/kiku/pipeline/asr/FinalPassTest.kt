package com.kiku.pipeline.asr

import com.kiku.core.SlotStatus
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.pipeline.diarize.SpeakerSpan
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Final-only decode over saved spans: no live model, no VAD, same ids and spans as capture produced. */
class FinalPassTest {

    private val spans = listOf(
        SpeechSpan("s1/them/0", Stream.THEM, 0, 16_000, 16_000),
        SpeechSpan("s1/them/16_000", Stream.THEM, 16_000, 32_000, 16_000)
    )

    private fun audio(): FloatArray = FloatArray(32_000) { 0.1f }

    @Test
    fun `decodes every saved span and prepares and closes the final model`() = runTest {
        val final = RecordingFinal()
        val result = FinalPass(final).decode(
            listOf(StreamAudio(Stream.THEM, FloatArrayAudioSource(audio()))),
            spans
        )

        assertEquals(2, result.size)
        assertEquals(spans, result.map { it.span })
        assertEquals(listOf(16_000, 16_000), final.sampleSizes)
        assertEquals(listOf("final.prepare", "final.close"), final.calls)
    }


    @Test
    fun `reports progress after every span`() = runTest {
        val final = RecordingFinal()
        val progress = mutableListOf<Double>()
        FinalPass(final, onProgress = { progress += it }).decode(
            listOf(StreamAudio(Stream.THEM, FloatArrayAudioSource(audio()))),
            spans
        )

        assertEquals(listOf(0.5, 1.0), progress)
    }

    @Test
    fun `carries five words of context between saved spans`() = runTest {
        val final = RecordingFinal()
        val result = FinalPass(final).decode(
            listOf(StreamAudio(Stream.THEM, FloatArrayAudioSource(audio()))),
            spans
        )

        assertNull(final.contexts[0])
        assertEquals("two three four five six", final.contexts[1])
        assertEquals("one two three four five six", result.first().text)
    }

    @Test
    fun `applies diarization to remote spans and leaves mic spans You`() = runTest {
        val final = RecordingFinal()
        val mic = listOf(SpeechSpan("s1/me/0", Stream.ME, 0, 16_000, 16_000))
        val result = FinalPass(final).decode(
            listOf(
                StreamAudio(Stream.THEM, FloatArrayAudioSource(audio())),
                StreamAudio(Stream.ME, FloatArrayAudioSource(audio()))
            ),
            spans + mic,
            listOf(SpeakerSpan(0, 1_000, SpeakerLabel.Them), SpeakerSpan(1_000, 2_000, SpeakerLabel.Remote(2)))
        )

        assertEquals(SpeakerLabel.Them, result[0].speaker)
        assertEquals(SpeakerLabel.Remote(2), result[1].speaker)
        assertEquals(SpeakerLabel.You, result[2].speaker)
    }

    @Test
    fun `a span whose stream has no audio is rejected instead of silently skipped`() = runTest {
        val final = RecordingFinal()
        val error = runCatching {
            FinalPass(final).decode(
                listOf(StreamAudio(Stream.ME, FloatArrayAudioSource(audio()))),
                spans
            )
        }.exceptionOrNull()
        assertTrue("expected an IllegalArgumentException, got $error", error is IllegalArgumentException)
        assertTrue("the final model must not load", final.calls.isEmpty())
    }
}

private class RecordingFinal : AsrSlot {
    val calls = mutableListOf<String>()
    val contexts = mutableListOf<String?>()
    val sampleSizes = mutableListOf<Int>()
    private var prepared = false

    override val displayName = "fake-final"
    override val capabilities = AsrCapabilities()
    override fun status(): SlotStatus = if (prepared) SlotStatus.Ready else SlotStatus.Error("no", "X")
    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        calls += "final.prepare"
        prepared = true
    }

    override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions): String {
        sampleSizes += samples.size
        contexts += previousContext
        return "one two three four five six"
    }

    override fun close() {
        calls += "final.close"
        prepared = false
    }
}
