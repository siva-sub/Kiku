package com.kiku.pipeline.asr

import com.kiku.core.SlotStatus
import com.kiku.core.Stream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpecialistAsrTest {
    private val probes = mutableListOf<FloatArray>()
    @Test
    fun `DiariZen runs only on disputed turns and never replaces the original voice with mixed samples`() = runTest {
        slot.prepare({}, {})
        slot.useImportLanguage(SpeechRoute.ENGLISH)
        var calls = 0
        val overlap = OverlapReplay({ if (it.first() > 0) SpeechActivity.Single else SpeechActivity.Simultaneous },
            { error("brief interruption does not need a whole-turn separator") }, { error("no replay") },
            diarizen = { calls++; IntArray(799) { if (it in 57..69) 5 else 1 } })
        val pass = LivePass("brief", Stream.THEM, slot, { true }, maxSegmentSamples = 48_000, overlap = overlap)
        pass.begin()
        val result = pass.accept(pcm(48_000, 0.1f) + pcm(48_000, -0.2f)) + pass.finish()
        assertEquals(1, calls)
        assertEquals(listOf("ENGLISH", "ENGLISH"), result.map { it.text })
        assertEquals(listOf(false, true), result.map { it.anonymousPrimary })
        assertTrue(checkNotNull(result.last().voicedAudio).size in 24000 until 48000)
        slot.close()
    }

    private val loaded = mutableListOf<SpeechRoute>()
    private val prepared = mutableListOf<SpeechRoute>()
    private val accepted = mutableListOf<Int>()
    private val forks = mutableListOf<SpeechRoute>()
    private val decoded = mutableListOf<Pair<SpeechRoute, FloatArray>>()
    private var closed = 0
    private val votes = ArrayDeque<String>()
    private val lid = object : SpokenLanguageId {
        override fun scores(samples: FloatArray): Map<String, Double> {
            probes += samples
            val code = votes.removeFirst()
            val next = if (code.startsWith("weak-")) -1.0 else -8.0
            return mapOf("en" to next, "zh" to next, code.removePrefix("weak-") to -0.1)
        }

        override fun close() { closed++ }
    }
    private val slot = SpecialistAsr({ lid }) { route ->
        loaded += route
        Decoder(route)
    }

    @Test
    fun `a warm multilingual draft precedes the first vote without consuming preroll as voice`() = runTest {
        slot.prepare({}, {})
        slot.preload(setOf(SpeechRoute.REGIONAL)) { error(it) }
        votes += "zh"
        val drafts = mutableListOf<String>()
        val pass = LivePass("warm", Stream.THEM, slot, { it.first() > 0 }, { _, _, text -> drafts += text })
        pass.begin()
        val quiet = pcm(8192, -1f)
        val voice = pcm(24576)
        pass.accept(quiet + voice.copyOf(4096))
        assertTrue(drafts.all(String::isEmpty))
        pass.accept(voice.copyOfRange(4096, 8192))
        assertEquals("REGIONAL", drafts.last())
        assertTrue(probes.isEmpty())
        pass.accept(voice.copyOfRange(8192, voice.size))
        assertEquals("MANDARIN", drafts.last())
        assertArrayEquals(voice.copyOf(24000), probes.single(), 0f)
        assertEquals("MANDARIN", pass.finish().single().text)
        assertArrayEquals(quiet + voice, decoded.single().second, 0f)
        slot.close()
    }

    @Test
    fun `suspending speculative drafts keeps audio contiguous before the first vote and during warmup`() = runTest {
        val ready = CompletableDeferred<Unit>()
        val router = delayedEnglish(ready)
        router.prepare({}, {})
        router.preload(setOf(SpeechRoute.REGIONAL)) { error(it) }
        val worker = BufferedSpeechWorker(this, StandardTestDispatcher(testScheduler))
        val onset = pcm(8192)
        val rest = pcm(20480, -1f)
        votes += "en"
        router.startStream()
        assertEquals("REGIONAL", router.accept(onset, onset.size, preview = true, worker))
        val reading = async {
            router.accept(rest.copyOf(4096), 4096, preview = false, worker)
            router.accept(rest.copyOfRange(4096, 16384), 12288, preview = true, worker)
            router.accept(rest.copyOfRange(16384, rest.size), 4096, preview = false, worker)
        }
        testScheduler.runCurrent()
        assertTrue(reading.isCompleted)
        assertEquals("REGIONAL", reading.await())
        ready.complete(Unit)
        worker.finish()
        assertEquals("ENGLISH", router.finishSegment())
        assertArrayEquals(onset + rest, decoded.single().second, 0f)
        router.close()
    }

    @Test
    fun `a confirmed language switch stops redundant probes until the next turn`() = runTest {
        slot.prepare({}, {})
        votes.addAll(listOf("en", "zh", "zh") + List(12) { "en" })
        val speech = pcm(VadSegmenter.MAX_SEGMENT_SAMPLES)
        repeat(12) { slot.accept(speech.copyOfRange(it * 16000, (it + 1) * 16000)) }
        val result = slot.finishRouted()
        assertEquals(SpeechRoute.REGIONAL, result.route)
        assertTrue(result.hint == null && !result.englishOnly && !result.mandarinOnly)
        assertArrayEquals(speech, decoded.single().second, 0f)
        assertEquals(3, probes.size)
        assertEquals("ENGLISH", slot.transcribe(pcm(24_000), null))
        assertEquals(4, probes.size)
        slot.close()
    }

    @Test
    fun `a weak regional first choice must keep checking until conflicting speech rules out refinement`() = runTest {
        slot.prepare({}, {})
        votes.addAll(listOf("weak-en", "weak-zh", "en"))
        slot.accept(pcm(56_000))
        val result = slot.finishRouted()
        assertEquals(SpeechRoute.REGIONAL, result.route)
        assertTrue(result.hint == null && !result.englishOnly && !result.mandarinOnly)
        assertEquals(2, probes.size)
        slot.close()
    }

    @Test
    fun `a slow first specialist open never stalls a warm draft and replays all samples once ready`() = runTest {
        val ready = CompletableDeferred<Unit>()
        val router = delayedEnglish(ready)
        router.prepare({}, {})
        router.preload(setOf(SpeechRoute.REGIONAL)) { error(it) }
        val worker = BufferedSpeechWorker(this, StandardTestDispatcher(testScheduler))
        val drafts = mutableListOf<String>()
        val pass = LivePass("cold", Stream.ME, router, { true }, { _, _, text -> drafts += text }, worker = worker)
        pass.begin()
        votes += "en"
        val audio = pcm(36864)
        val reading = async { pass.accept(audio.copyOf(32768)) }
        testScheduler.runCurrent()
        assertEquals(listOf(SpeechRoute.REGIONAL, SpeechRoute.ENGLISH), loaded)
        assertTrue(reading.isCompleted)
        assertEquals("REGIONAL", drafts.last())
        ready.complete(Unit)
        testScheduler.runCurrent()
        pass.accept(audio.copyOfRange(32768, audio.size))
        assertEquals("ENGLISH", drafts.last())
        assertEquals("ENGLISH", pass.finish().single().text)
        assertArrayEquals(audio, decoded.single().second, 0f)
        router.close()
    }

    @Test
    fun `the first vote during a regional prewarm does not serialize both loads on the reader`() = runTest {
        val regional = CompletableDeferred<Unit>()
        val english = CompletableDeferred<Unit>()
        val router = SpecialistAsr({ lid }) { route ->
            loaded += route
            object : StreamingAsrSlot by Decoder(route) {
                override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
                    if (route == SpeechRoute.REGIONAL) regional.await() else english.await()
                }
            }
        }
        router.prepare({}, {})
        val worker = BufferedSpeechWorker(this, StandardTestDispatcher(testScheduler))
        val drafts = mutableListOf<String>()
        val pass = LivePass("startup", Stream.ME, router, { true }, { _, _, text -> drafts += text }, worker = worker)
        pass.begin()
        votes += "en"
        launch { router.preload(setOf(SpeechRoute.REGIONAL)) { error(it) } }
        val reading = async { pass.accept(pcm(24576)) }
        testScheduler.runCurrent()
        assertTrue(reading.isCompleted)
        assertTrue(drafts.all(String::isBlank))
        regional.complete(Unit)
        testScheduler.runCurrent()
        pass.accept(pcm(4096))
        assertEquals("REGIONAL", drafts.last())
        english.complete(Unit)
        assertEquals("ENGLISH", pass.finish().single().text)
        assertEquals(listOf(SpeechRoute.REGIONAL, SpeechRoute.ENGLISH), loaded)
        assertEquals(28672, decoded.single().second.size)
        router.close()
    }

    @Test
    fun `a failed preview and a failed warmup still allow voted speech on demand`() = runTest {
        for (failPreview in listOf(false, true)) {
            var attempts = 0
            val router = SpecialistAsr({ lid }) { route ->
                if (route == SpeechRoute.ENGLISH) {
                    if (++attempts == 1 && !failPreview) error("warmup failed")
                    Decoder(route)
                } else if (failPreview) object : StreamingAsrSlot by Decoder(route) {
                    override fun fork(): StreamingAsrSlot = error("preview failed")
                } else Decoder(route)
            }
            router.prepare({}, {})
            router.preload(setOf(SpeechRoute.REGIONAL)) { error(it) }
            val worker = BufferedSpeechWorker(this, StandardTestDispatcher(testScheduler))
            val drafts = mutableListOf<String>()
            val pass = LivePass("retry", Stream.ME, router, { true }, { _, _, text -> drafts += text }, worker = worker)
            votes += "en"
            pass.begin()
            pass.accept(pcm(24576))
            testScheduler.runCurrent()
            pass.accept(pcm(4096))
            assertEquals("ENGLISH", drafts.last())
            assertEquals("ENGLISH", pass.finish().single().text)
            assertEquals(if (failPreview) 1 else 2, attempts)
            router.close()
        }
    }

    @Test
    fun `a confirmed switch supersedes an outstanding cold load and shutdown joins it`() = runTest {
        val ready = CompletableDeferred<Unit>()
        val router = delayedEnglish(ready)
        router.prepare({}, {})
        router.preload(setOf(SpeechRoute.REGIONAL)) { error(it) }
        val worker = BufferedSpeechWorker(this, StandardTestDispatcher(testScheduler))
        val drafts = mutableListOf<String>()
        val pass = LivePass("switch", Stream.THEM, router, { true }, { _, _, text -> drafts += text }, worker = worker)
        votes.addAll(listOf("en", "zh", "zh"))
        val audio = pcm(57344)
        pass.begin()
        pass.accept(audio.copyOf(24576))
        testScheduler.runCurrent()
        pass.accept(audio.copyOfRange(24576, audio.size))
        val finishing = async { pass.finish() }
        testScheduler.runCurrent()
        assertTrue(!finishing.isCompleted)
        assertEquals("REGIONAL", drafts.last())
        ready.complete(Unit)
        assertEquals("REGIONAL", finishing.await().single().text)
        assertEquals(listOf(SpeechRoute.REGIONAL), forks)
        assertEquals(3, probes.size)
        assertArrayEquals(audio, decoded.single().second, 0f)
        router.close()
    }

    @Test
    fun `cancelling during specialist preparation closes the unfinished model before shared teardown`() = runTest {
        val history = mutableListOf<String>()
        val router = delayedEnglish(CompletableDeferred()) { history += "cancelled" }
        router.prepare({}, {})
        router.preload(setOf(SpeechRoute.REGIONAL)) { error(it) }
        votes += "en"
        val recording = launch {
            try {
                coroutineScope {
                    val worker = BufferedSpeechWorker(this, StandardTestDispatcher(testScheduler))
                    val pass = LivePass("stop", Stream.ME, router, { true }, { _, _, _ -> }, worker = worker)
                    pass.begin()
                    pass.accept(pcm(24576))
                }
            } finally {
                router.close()
                history += "closed"
            }
        }
        testScheduler.runCurrent()
        assertEquals(listOf(SpeechRoute.REGIONAL, SpeechRoute.ENGLISH), loaded)
        recording.cancelAndJoin()
        assertEquals(listOf("cancelled", "closed"), history)
        assertTrue(decoded.isEmpty())
    }

    private fun delayedEnglish(ready: CompletableDeferred<Unit>, onClose: () -> Unit = {}) =
        SpecialistAsr({ lid }) { route ->
            loaded += route
            if (route == SpeechRoute.ENGLISH) object : StreamingAsrSlot by Decoder(route) {
                override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) = ready.await()
                override fun close() = onClose()
            } else Decoder(route)
        }

    @Test
    fun `a regional vote adopts the initial draft without replay and discard clears it`() = runTest {
        slot.prepare({}, {})
        slot.preload(setOf(SpeechRoute.REGIONAL)) { error(it) }
        val drafts = mutableListOf<String>()
        val pass = LivePass("regional", Stream.ME, slot, { true }, { _, _, text -> drafts += text })
        pass.begin()
        pass.accept(pcm(8192))
        assertEquals("REGIONAL", drafts.last())
        assertTrue(pass.finish().isEmpty())
        assertEquals("", drafts.last())
        assertTrue(probes.isEmpty())
        votes += "ms"
        val voice = pcm(32768, -1f)
        pass.begin()
        pass.accept(voice)
        assertEquals("REGIONAL", pass.finish().single().text)
        assertEquals(listOf(SpeechRoute.REGIONAL, SpeechRoute.REGIONAL), forks)
        assertArrayEquals(voice, decoded.single().second, 0f)
        slot.close()
    }

    @Test fun `Mandarin eligibility follows each turn and rejects competing votes`() = runTest {
        slot.prepare({}, {})
        votes.addAll(listOf("zh", "zh", "en", "zh"))
        slot.accept(pcm(24_000))
        assertTrue(slot.finishRouted().mandarinOnly)
        slot.accept(pcm(40_000))
        assertTrue(!slot.finishRouted().mandarinOnly)
        slot.accept(pcm(24_000))
        assertTrue(slot.finishRouted().mandarinOnly)
        slot.close()
    }

    @Test fun `explicit Mandarin import bypasses votes and permits a Mandarin final`() = runTest {
        slot.prepare({}, {})
        slot.useImportLanguage(SpeechRoute.MANDARIN)
        slot.accept(pcm(9_600))
        assertTrue(slot.finishRouted().mandarinOnly)
        assertTrue(probes.isEmpty())
        slot.close()
    }

    @Test fun confirmedImportLanguagePersistsAcrossCutsAndSeparatedVoicesWithoutIdVotes() = runTest {
        slot.prepare({}, {})
        slot.useImportLanguage(SpeechRoute.ENGLISH)
        val separated = slot.fork()
        assertEquals("ENGLISH", separated.transcribe(pcm(48_000), null))
        slot.accept(pcm(12_000))
        assertTrue(slot.finishRouted().englishOnly)
        assertEquals("ENGLISH", slot.transcribe(pcm(96_000), null))
        assertTrue(probes.isEmpty())
        assertEquals(listOf(SpeechRoute.ENGLISH), loaded)
        separated.close()
        slot.close()
    }

    @Test
    fun `preloading prepares shared weights before speech without a decoder or an acoustic vote`() = runTest {
        slot.prepare({}, {})
        slot.preload(emptySet()) { error(it) }
        assertTrue(loaded.isEmpty())
        val routes = setOf(SpeechRoute.MANDARIN, SpeechRoute.REGIONAL)
        slot.preload(routes) { error(it) }
        val other = slot.fork()
        other.preload(routes) { error(it) }
        assertEquals(routes.toList(), prepared)
        assertTrue(forks.isEmpty() && probes.isEmpty() && decoded.isEmpty())
        votes.addAll(listOf("zh", "ms"))
        assertEquals("MANDARIN", other.transcribe(pcm(24000), null))
        other.close()
        assertEquals("REGIONAL", slot.transcribe(pcm(24000), null))
        assertEquals(routes.toList(), loaded)
        assertEquals(routes.toList(), forks)
        slot.close()
    }

    @Test
    fun `an unexpected language can still switch mid-turn with just one final transcript`() = runTest {
        slot.prepare({}, {})
        slot.preload(setOf(SpeechRoute.MANDARIN)) { error(it) }
        votes.addAll(listOf("en", "zh", "zh"))
        val speech = pcm(56000)
        slot.accept(speech.copyOf(24000))
        slot.accept(speech.copyOfRange(24000, speech.size))
        assertEquals("REGIONAL", slot.finishSegment())
        assertEquals(listOf(SpeechRoute.MANDARIN, SpeechRoute.ENGLISH, SpeechRoute.REGIONAL), loaded)
        assertArrayEquals(speech, decoded.single().second, 0f)
        slot.close()
    }

    @Test
    fun `failed preload closes its model once and stays lazy across forks without blocking other routes`() = runTest {
        var failedClosed = 0
        val warnings = mutableListOf<String>()
        val root = SpecialistAsr({ lid }) { route ->
            loaded += route
            if (loaded.size == 1) object : StreamingAsrSlot by Decoder(route) {
                override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) =
                    error("failed warmup")
                override fun close() { failedClosed++ }
            } else Decoder(route)
        }
        val routes = setOf(SpeechRoute.ENGLISH, SpeechRoute.MANDARIN)
        root.prepare({}, {})
        root.preload(routes, warnings::add)
        val other = root.fork()
        other.preload(routes, warnings::add)
        assertEquals(1, warnings.size)
        assertEquals(1, failedClosed)
        assertEquals(routes.toList(), loaded)
        assertEquals(listOf(SpeechRoute.MANDARIN), prepared)
        votes += "en"
        assertEquals("ENGLISH", other.transcribe(pcm(24000), null))
        assertEquals(routes.toList() + SpeechRoute.ENGLISH, loaded)
        other.close()
        root.close()
    }

    @Test
    fun `only voiced audio votes but initial preroll and all buffered speech reach the selected decoder`() = runTest {
        votes += "zh"
        slot.prepare({}, {})
        val pass = LivePass("id", Stream.ME, slot, VadChunkClassifier { it.first() > 0 })
        pass.begin()
        val quiet = pcm(8192, -1f)
        val voiced = pcm(24576)
        pass.accept(quiet + voiced.take(20480).toFloatArray())
        assertTrue(loaded.isEmpty())
        pass.accept(voiced.copyOfRange(20480, voiced.size))
        assertArrayEquals(voiced.copyOf(24000), probes.single(), 0f)
        assertEquals(listOf(SpeechRoute.MANDARIN), loaded)
        val line = pass.finish().single()
        assertEquals("MANDARIN", line.text)
        assertEquals(0L, line.span.startSample)
        assertEquals(32768L, line.span.endSample)
        assertArrayEquals(quiet + voiced, decoded.single().second, 0f)
        slot.close()
        assertEquals(1, closed)
    }

    @Test
    fun `confirmed switch replays the whole bounded turn once to regional model without duplicated text`() = runTest {
        votes.addAll(listOf("en", "zh", "zh"))
        slot.prepare({}, {})
        slot.startStream()
        val audio = pcm(56000)
        audio.asList().chunked(4000).forEach { slot.accept(it.toFloatArray()) }
        assertEquals("REGIONAL", slot.finishSegment())
        assertEquals(listOf(SpeechRoute.ENGLISH, SpeechRoute.REGIONAL), loaded)
        assertArrayEquals(audio, decoded.single().second, 0f)
        assertTrue(probes.all { it.size <= 48000 })
        slot.close()
    }

    @Test
    fun `a switch in the last half stride can be confirmed before committing text`() = runTest {
        votes.addAll(listOf("en", "zh", "zh"))
        slot.prepare({}, {})
        val audio = pcm(48000)
        slot.accept(audio)
        assertEquals("REGIONAL", slot.finishSegment())
        assertEquals(3, probes.size)
        assertArrayEquals(audio.copyOfRange(16000, 48000), probes.last(), 0f)
        assertArrayEquals(audio, decoded.single().second, 0f)
        slot.close()
    }

    @Test
    fun `one noisy window cannot switch and new turn routes independently`() = runTest {
        votes.addAll(listOf("en", "zh", "en", "zh"))
        slot.prepare({}, {})
        slot.startStream()
        repeat(14) { slot.accept(pcm(4000)) }
        assertEquals("ENGLISH", slot.finishSegment())
        slot.accept(pcm(24000))
        assertEquals("MANDARIN", slot.finishSegment())
        slot.close()
    }

    @Test
    fun `unreliable short or out of pair speech uses regional not a forced English guess`() = runTest {
        votes.addAll(listOf("ms", "ta", "fr"))
        slot.prepare({}, {})
        for (duration in listOf(16000, 24000, 24000, 24000)) {
            assertEquals("REGIONAL", slot.transcribe(pcm(duration), null))
        }
        assertEquals(listOf(SpeechRoute.REGIONAL), loaded)
        assertEquals(3, probes.size)
        slot.close()
    }

    @Test
    fun `two streams share weights but never share utterance state and discard clears preroll`() = runTest {
        votes.addAll(listOf("en", "en"))
        slot.prepare({}, {})
        val fork = slot.fork()
        fork.startStream()
        slot.startStream()
        slot.accept(pcm(8000))
        slot.resetStream()
        slot.accept(pcm(24000))
        fork.accept(pcm(25000))
        slot.finishSegment()
        slot.close()
        assertEquals(0, closed)
        fork.finishSegment()
        fork.close()
        fork.close()
        assertEquals(listOf(SpeechRoute.ENGLISH), loaded)
        assertEquals(listOf(24000, 25000), decoded.map { it.second.size })
        assertEquals(1, closed)
    }

    @Test
    fun `late overlap splits buffered mixture with independent language votes and no mixed duplicate`() = runTest {
        val mixture = pcm(48000)
        val tracks = listOf(pcm(48000, -1f), FloatArray(48000) { if (it % 2 == 0) 0.2f else -0.2f })
        votes.addAll(listOf("en", "en", "en", "en", "zh", "zh"))
        slot.prepare({}, {})
        val replay = OverlapReplay(
            detect = { assertArrayEquals(mixture, it, 0f); SpeechActivity.Simultaneous },
            separate = { assertArrayEquals(mixture, it, 0f); tracks },
            voice = { VadChunkClassifier { true } }
        )
        val pass = LivePass("meeting", Stream.THEM, slot, { true }, overlap = replay)
        pass.begin()
        assertTrue(pass.accept(mixture, 4000L).isEmpty())
        val lines = pass.finish()
        assertEquals(listOf("ENGLISH", "MANDARIN"), lines.map { it.text })
        assertEquals(2, lines.map { it.span.id }.distinct().size)
        lines.forEachIndexed { i, line ->
            assertEquals(4000L, line.span.startSample)
            assertEquals(52000L, line.span.endSample)
            assertArrayEquals(tracks[i], line.voicedAudio, 0f)
            assertEquals(i, line.sourceIndex)
        }
        slot.close()
    }

    @Test
    fun `failed or collapsed separation keeps original ASR without attaching mixed voiceprint`() = runTest {
        votes.addAll(listOf("en", "zh"))
        slot.prepare({}, {})
        for (failed in listOf(true, false)) {
            val replay = OverlapReplay({ SpeechActivity.Simultaneous }, {
                if (failed) error("model failed") else listOf(it, it)
            }, { VadChunkClassifier { true } })
            val pass = LivePass("id", Stream.ME, slot, { true }, overlap = replay)
            pass.begin()
            pass.accept(pcm(24576))
            val line = pass.finish().single()
            assertTrue(line.unresolvedOverlap && line.voicedAudio == null && line.text.isNotBlank())
        }
        slot.close()
    }

    @Test
    fun `capture keeps advancing through slow startup then drains exact final samples once`() = runTest {
        val cursor = CaptureReadCursor()
        val tape = mutableListOf<Float>()
        val speech = pcm(30721)
        tape.addAll(speech.take(24576))
        votes += "en"
        val delayed = SpecialistAsr({ lid }) { route ->
            // The recorder on the other worker appends its last block during a cold decoder load.
            tape.addAll(speech.drop(24576))
            Decoder(route)
        }
        delayed.prepare({}, {})
        val pass = LivePass("slow", Stream.ME, delayed, { true })
        pass.begin()
        while (true) {
            val block = cursor.next(tape.size.toLong(), terminal = tape.size == speech.size) ?: break
            val from = block.startSample.toInt()
            pass.accept(tape.subList(from, from + block.sampleCount).toFloatArray(), block.startSample)
            cursor.advance(block)
        }
        assertEquals(30721L, pass.finish().single().span.endSample)
        assertArrayEquals(speech, decoded.single().second, 0f)
        delayed.close()
    }

    @Test
    fun `VAD classification pads end with zeros not stale samples from previous block`() {
        val seen = mutableListOf<FloatArray>()
        val vad = VadSegmenter("session", Stream.ME, { seen += it; true })
        vad.accept(FloatArray(4096) { 0.6f } + 0.8f)
        vad.finish()
        assertEquals(0.8f, seen.last().first(), 0f)
        assertTrue(seen.last().drop(1).all { it == 0f })
    }

    @Test
    fun `independent overlap job holds original samples while a later turn is already decoded`() = runTest {
        val worker = BufferedSpeechWorker(this, kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val audio = mutableListOf<FloatArray>()
        val replay = OverlapReplay({ audio += it; SpeechActivity.Single }, { error("no overlap") }, { error("no track") })
        votes.addAll(listOf("en", "zh"))
        slot.prepare({}, {})
        val pass = LivePass("bg", Stream.THEM, slot, { true }, maxSegmentSamples = 24576,
            overlap = replay, worker = worker)
        pass.begin()
        val a = pcm(24576)
        val b = pcm(24576, -1f)
        assertTrue(pass.accept(a + b).isEmpty())
        assertTrue(audio.isEmpty())
        assertEquals(2, decoded.size)
        val lines = pass.finish()
        assertEquals(listOf("ENGLISH", "MANDARIN"), lines.map { it.text })
        assertArrayEquals(a, audio.first(), 0f)
        assertArrayEquals(b, audio.last(), 0f)
        assertTrue(worker.poll().isEmpty())
        slot.close()
    }

    @Test
    fun `offload only clean regional turns and never replace with blank or failed replay`() = runTest {
        val worker = BufferedSpeechWorker(this, kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val attempts = mutableListOf<FloatArray>()
        val warnings = mutableListOf<String>()
        val finals = RegionalFinals({ samples ->
            attempts += samples
            when (attempts.size) { 1 -> "corrected"; 2 -> "  "; else -> error("native") }
        }, warnings::add)
        val overlap = OverlapReplay({ if (it.first() < 0) SpeechActivity.Simultaneous else SpeechActivity.Single },
            { emptyList() }, { error("no turns") })
        votes.addAll(listOf("en", "zh", "ta", "ta", "ms", "ms", "ms"))
        slot.prepare({}, {})
        val pass = LivePass("id", Stream.ME, slot, { true }, maxSegmentSamples = 24576,
            overlap = overlap, worker = worker, regionalFinals = finals)
        pass.begin()
        val spans = (1..7).map { pcm(24576, if (it == 4) -1f else it / 10f) }
        val lines = spans.flatMap { pass.accept(it) } + pass.finish()
        assertEquals(listOf("ENGLISH", "MANDARIN", "corrected") + List(4) { "REGIONAL" }, lines.map { it.text })
        val names = listOf("VoxNexus English", "VoxNexus Mandarin", "Scicom") + List(4) { "Regional" }
        assertEquals(names, lines.map { it.decoderName })
        assertEquals(7, lines.map { it.span.id }.distinct().size)
        assertTrue(lines[3].unresolvedOverlap && lines[3].voicedAudio == null)
        assertEquals(3, attempts.size)
        for ((index, position) in listOf(2, 4, 5).withIndex()) {
            assertArrayEquals(spans[position], attempts[index], 0f)
        }
        assertEquals(1, warnings.size)
        assertTrue(!lines[5].unresolvedOverlap)
        slot.close()
    }

    @Test
    fun `handoff splits original PCM once at absolute sample offset without running blind separator`() = runTest {
        votes.addAll(listOf("en", "zh", "zh", "en", "zh"))
        slot.prepare({}, {})
        val overlap = OverlapReplay({ SpeechActivity.Handoff(24000) }, { error("not simultaneous") },
            { VadChunkClassifier { true } })
        val pass = LivePass("ab", Stream.ME, slot, { true }, overlap = overlap)
        pass.begin()
        val speech = pcm(24000) + pcm(24000, -1f)
        pass.accept(speech, 10000L)
        val lines = pass.finish()
        assertEquals(listOf("ENGLISH", "MANDARIN"), lines.map { it.text })
        assertEquals(listOf(10000L, 34000L), lines.map { it.span.startSample })
        assertEquals(listOf(34000L, 58000L), lines.map { it.span.endSample })
        assertTrue(lines.all { it.sourceIndex == null && !it.unresolvedOverlap })
        assertArrayEquals(speech, lines.first().voicedAudio!! + lines.last().voicedAudio!!, 0f)
        slot.close()
    }

    @Test
    fun `verifier hears only uncertain voiced speech once and specialist gets full preroll and tail`() = runTest {
        votes.addAll(List(3) { "weak-zh" } + "weak-en")
        slot.prepare({}, {})
        val worker = BufferedSpeechWorker(this, kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val seen = mutableListOf<FloatArray>()
        val verifier = checkWith { seen += it; "zh" }
        val finals = RegionalFinals({ "v6" }, { error(it) }, verifier)
        val replay = OverlapReplay({ SpeechActivity.Single }, { error("single") }, { error("single") })
        val pass = LivePass("ordered", Stream.THEM, slot, { it.first() > 0 }, maxSegmentSamples = 73728,
            overlap = replay, worker = worker, regionalFinals = finals)
        val voice = pcm(65536)
        val audio = pcm(8192, -1f) + voice
        pass.begin()
        pass.accept(audio)
        pass.accept(pcm(24576))
        assertTrue(seen.isEmpty())
        val lines = pass.finish()
        assertEquals(listOf("MANDARIN", "v6"), lines.map { it.text })
        assertEquals(2, seen.size)
        assertArrayEquals(voice.copyOf(64000), seen.first(), 0f)
        assertArrayEquals(audio, decoded.last { it.first == SpeechRoute.MANDARIN }.second, 0f)
        assertArrayEquals(voice, lines.first().voicedAudio!!, 0f)
        verifier.close()
        slot.close()
    }

    @Test
    fun `ambiguous mixed audio never reaches verifier but each separated voice can get its own replay`() = runTest {
        votes.addAll(listOf("weak-zh", "weak-en", "weak-zh"))
        val seen = mutableListOf<FloatArray>()
        val verifier = checkWith { seen += it; if (it.first() < 0) "zh" else "en" }
        val tracks = listOf(pcm(24576), pcm(24576, -1f))
        val mixed = pcm(24576, .4f)
        slot.prepare({}, {})
        val replay = OverlapReplay({ SpeechActivity.Simultaneous }, { tracks }, { VadChunkClassifier { true } })
        val finals = RegionalFinals({ error("not a single voice") }, { error(it) }, verifier)
        val pass = LivePass("two", Stream.ME, slot, { true }, overlap = replay, regionalFinals = finals)
        pass.begin()
        pass.accept(mixed, 8000L)
        val lines = pass.finish()
        assertEquals(listOf("ENGLISH", "MANDARIN"), lines.map { it.text })
        assertEquals(listOf(0, 1), lines.map { it.sourceIndex })
        assertEquals(2, seen.size)
        lines.forEachIndexed { i, line ->
            assertEquals(8000L, line.span.startSample)
            assertArrayEquals(tracks[i], seen[i], 0f)
            assertArrayEquals(tracks[i], line.voicedAudio!!, 0f)
        }
        verifier.close()
        slot.close()
    }

    @Test
    fun `conflict strong regional switch short and specialist finals never cold open verifier`() = runTest {
        val verifier = SelectiveVerifier({ error("unexpected cold open") }, { error(it) })
        slot.prepare({}, {})
        val replay = OverlapReplay({ SpeechActivity.Single }, { error("single") }, { error("single") })
        for (case in listOf(listOf("weak-en", "weak-zh"), listOf("weak-en", "ms"),
            listOf("zh", "weak-zh", "weak-zh"), emptyList(), listOf("en"))) {
            votes.addAll(case)
            val pass = LivePass("gate", Stream.ME, slot, { true }, overlap = replay,
                regionalFinals = RegionalFinals({ "v6" }, { error(it) }, verifier))
            pass.begin()
            pass.accept(pcm(if (case.isEmpty()) 16000 else 8000 + case.size * 16000))
            assertEquals(if (case == listOf("en")) "ENGLISH" else "v6", pass.finish().single().text)
        }
        verifier.close()
        slot.close()
    }

    @Test
    fun `native verifier failure disables further loads but v6 still runs and unresolved overlap stays mixed`() = runTest {
        val warnings = mutableListOf<String>()
        var attempts = 0
        val verifier = SelectiveVerifier({ attempts++; error("cannot load") }, warnings::add)
        val replay = OverlapReplay({ if (it.first() > 0) SpeechActivity.Single else SpeechActivity.Simultaneous },
            { emptyList() }, { error("no tracks") })
        val finals = RegionalFinals({ "v6" }, { error(it) }, verifier)
        votes.addAll(List(3) { "weak-zh" })
        slot.prepare({}, {})
        val pass = LivePass("safe", Stream.THEM, slot, { true }, maxSegmentSamples = 24576,
            overlap = replay, regionalFinals = finals)
        pass.begin()
        val mixed = pass.accept(pcm(24576, -1f)).single()
        assertTrue(mixed.unresolvedOverlap && mixed.voicedAudio == null)
        assertEquals(0, attempts)
        val rest = pass.accept(pcm(49152)) + pass.finish()
        assertEquals(listOf("v6", "v6"), rest.map { it.text })
        assertEquals(1, attempts)
        assertEquals(1, warnings.size)
        verifier.close()
        slot.close()
    }

    private fun checkWith(predict: (FloatArray) -> String) = SelectiveVerifier({
        object : SpokenLanguageId {
            override fun scores(samples: FloatArray) = mapOf(predict(samples) to 0.0, "ms" to -4.0)
            override fun close() = Unit
        }
    }, { error(it) })

    @Test
    fun `blank native lookahead can emit one provisional prefix without finishing the live stream`() = runTest {
        val regional = SpeechRoute.REGIONAL
        val preview = SpecialistAsr({ lid }) { route ->
            val delegate = Decoder(route)
            object : StreamingAsrSlot by delegate {
                override fun fork(): StreamingAsrSlot {
                    val child = delegate.fork()
                    return object : StreamingAsrSlot by child {
                        override suspend fun accept(samples: FloatArray): String {
                            child.accept(samples)
                            return ""
                        }
                    }
                }
            }
        }
        preview.prepare({}, {})
        preview.preload(setOf(regional)) { error(it) }
        preview.startStream()
        val block = pcm(4_096)
        fun noEarlyResult() = assertTrue(decoded.isEmpty() && probes.isEmpty())
        assertEquals("", preview.accept(block, block.size, preview = true))
        noEarlyResult()
        repeat(4) { assertEquals("REGIONAL", preview.accept(block, block.size, preview = true)) }
        assertEquals(listOf(8_192), decoded.map { it.second.size })
        votes.add("en")
        preview.accept(block, block.size, preview = true)
        assertEquals("ENGLISH", preview.finishSegment())
        assertEquals(listOf(8_192, 24_576), decoded.map { it.second.size })
        assertEquals(listOf(regional, SpeechRoute.ENGLISH), decoded.map { it.first })
        preview.close()
    }

    private fun pcm(n: Int, sign: Float = 1f) = FloatArray(n) { sign * ((it % 300 + 1) / 400f) }

    @Test fun verificationYieldsBetweenBlocksAndPreservesTheTail() = runTest {
        slot.prepare({}, {})
        val pcm = FloatArray(30_073) { it.toFloat() }
        slot.decodeAs(SpeechRoute.ENGLISH, pcm)
        assertTrue(accepted.all { it <= VadSegmenter.CHUNK_SAMPLES })
        assertTrue(pcm.contentEquals(decoded.single().second))
        slot.close()
    }

    private inner class Decoder(val route: SpeechRoute) : StreamingAsrSlot {
        private var audio = floatArrayOf()
        override fun fork() = Decoder(route).also { forks += route }
        override fun startStream() = resetStream()
        override suspend fun accept(samples: FloatArray): String {
            accepted += samples.size
            audio += samples
            return route.name
        }
        override fun isEndpoint() = false
        override suspend fun finishSegment(): String {
            decoded += route to audio
            resetStream()
            return route.name
        }
        override fun resetStream() { audio = floatArrayOf() }
        override val displayName = route.name
        override val capabilities = AsrCapabilities(streaming = true)
        override fun status() = SlotStatus.Ready
        override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) { prepared += route }
        override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions) =
            error("use the streaming decoder")
        override fun close() = resetStream()
    }
}
