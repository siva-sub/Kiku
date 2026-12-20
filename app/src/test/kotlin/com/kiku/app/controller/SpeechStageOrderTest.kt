package com.kiku.app.controller

import com.kiku.core.CleanupStatus
import com.kiku.core.SlotName
import com.kiku.core.SlotStatus
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.asr.AsrCapabilities
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.asr.AsrSlot
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.model.ModelRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class SpeechStageOrderTest {
    private val events = mutableListOf<String>()
    private val pack = ModelPack("final", "Final", SlotName.FINAL_ASR,
        ModelRuntime.SHERPA_OFFLINE_TRANSDUCER, emptyList())
    private val cleanup = CleanupStage(openGenerator = { events += "open cleanup"; null }, nowMs = { 0L })

    @Test fun `cleanup opens only after final speech files and budget return without losing coverage`() = runBlocking {
        val line = Utterance("turn", "session", Stream.ME, SpeakerLabel.You, "A test", "A test.",
            CleanupStatus.COMPLETED, 0, 1000)
        val batch = LiveFinalCoverage146.Batch(listOf(line), mapOf(line.id to LiveFinalCoverage146.Evidence.TIMED))

        val result = finalRuntime().decodeAndClean(cleanup) {
            events += "decode"
            batch
        }

        assertEquals(listOf("decode", "close ASR", "return files", "release memory", "open cleanup"), events)
        assertEquals(batch, result)
    }

    @Test fun `a cancelled final decode releases every handle without starting cleanup`() = runBlocking {
        val cancel = CancellationException("cancel import")
        val failure = runCatching { finalRuntime().decodeAndClean(cleanup) { throw cancel } }.exceptionOrNull()

        assertSame(cancel, failure)
        assertEquals(listOf("close ASR", "return files", "release memory"), events)
    }

    @Test fun `cancelled live worker drains assistance after verifier and voice release`() = runBlocking {
        val stage = liveStage()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            stage.use {
                stage.transcribe(::input, { events += "stop" }) {
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        try { awaitCancellation() } finally {
                            withContext(NonCancellable) { yield(); events += "replay finished" }
                        }
                    }
                    awaitCancellation()
                }
            }
        }
        job.cancelAndJoin()

        assertEquals(listOf("open", "replay finished", "stop", "close input", "voices", "verifier",
            "live memory", "assistance"), events)
    }

    @Test fun `only the flushed work tape survives live teardown for final transcription`() = runBlocking {
        liveStage().use { stage ->
            val pack = stage.transcribe(::input, { error("unexpected stop") }) {
                events += "flush"
                "live pack"
            }
            assertEquals("live pack", pack)
            events += "final"
        }

        assertEquals(listOf("open", "flush", "voices", "verifier", "live memory", "assistance", "final", "close input"),
            events)
    }

    @Test fun `a failing recognizer close cannot strand its pack or resident bytes`() {
        val failure = IllegalStateException("bad native close")
        val slot = object : AsrSlot by finalRuntime().slot {
            override fun close() { throw failure }
        }
        val model = ModelPackLease(pack, emptyMap()) { events += "files" }
        val budget = ModelReservation(ModelOwner.LIVE, emptyList()) { events += "memory" }
        val stage = LiveRuntimes(emptyMap(), listOf(slot), emptyList(), listOf(model), budget)
        assertSame(failure, runCatching { stage.close() }.exceptionOrNull())
        assertEquals(listOf("files", "memory"), events)
    }

    @Test fun `cancellation inside pack verification cannot leak admission`() = runBlocking {
        val budget = ModelReservation(ModelOwner.QUERY, emptyList()) { events += "released" }
        val cancelled = CancellationException("cancelled before open")
        val failure = runCatching { budget.verifiedLease { throw cancelled } }.exceptionOrNull()
        assertSame(cancelled, failure)
        assertEquals(listOf("released"), events)
    }

    private fun input(): AutoCloseable {
        events += "open"
        return AutoCloseable { events += "close input" }
    }

    private fun liveStage() = LiveSpeechStage {
        yield()
        events += "assistance"
    }.also { stage ->
        val reservation = ModelReservation(ModelOwner.LIVE, emptyList()) { events += "live memory" }
        stage.live = LiveRuntimes(emptyMap(), emptyList(), emptyList(), emptyList(), reservation,
            engines = listOf(AutoCloseable { events += "verifier" }))
        val lease = ModelPackLease(pack, emptyMap()) { events += "voices" }
        stage.voices = VoiceAttribution(null, lease) { emptyList() }
    }

    private fun finalRuntime(): FinalRuntime {
        val slot = object : AsrSlot {
            override val displayName = "Final"
            override val capabilities = AsrCapabilities()
            override fun status() = SlotStatus.Ready
            override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) = Unit
            override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions) =
                error("No audio required")
            override fun close() { events += "close ASR" }
        }
        val lease = ModelPackLease(pack, emptyMap()) { events += "return files" }
        val reservation = ModelReservation(ModelOwner.FINAL, listOf(pack)) { events += "release memory" }
        return FinalRuntime(slot, lease, reservation)
    }
}
