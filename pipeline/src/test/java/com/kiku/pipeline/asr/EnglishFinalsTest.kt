package com.kiku.pipeline.asr

import com.kiku.core.SlotStatus
import com.kiku.core.Stream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EnglishFinalsTest {
    private val votes = ArrayDeque<String>()
    private val decoded = mutableListOf<SpeechRoute>()
    private val warnings = mutableListOf<String>()
    private val english = mutableListOf<FloatArray>()
    private val verified = mutableListOf<FloatArray>()
    private var opens = 0
    private var prepares = 0
    private var closes = 0
    private var prepare: () -> Unit = {}
    private var recognize: () -> String = { " refined " }
    private val root = SpecialistAsr({ lid { votes.removeFirst() } }) { Vox(it) }
    private val verifier = SelectiveVerifier(
        open = { lid { verified += it; if (it.first() < 0) "zh" else "en" } },
        warn = warnings::add,
        openEnglish = { opens++; English() }
    )
    private val finals = RegionalFinals({ "regional" }, warnings::add, verifier)
    private val single = OverlapReplay({ SpeechActivity.Single }, { error("single") }, { error("single") })

    @Test
    fun `both readers keep streaming Vox while one lazy offline model refines only retained PCM`() = runTest {
        val worker = BufferedSpeechWorker(this, StandardTestDispatcher(testScheduler))
        val partials = mutableListOf<String>()
        val preroll = pcm(4096, -1f)
        val voice = pcm()
        val audio = preroll + voice + preroll
        votes.addAll(listOf("en", "en"))
        root.prepare({}, {})
        val other = root.fork()
        for ((stream, slot) in listOf(Stream.ME to root, Stream.THEM to other)) {
            val pass = LivePass("session", stream, slot, { it.first() > 0 }, { _, _, text -> partials += text },
                maxSegmentSamples = audio.size, overlap = single, worker = worker, regionalFinals = finals)
            pass.begin()
            assertTrue(pass.accept(audio).isEmpty())
            assertEquals("ENGLISH", partials.last())
            assertEquals(0, opens)
        }
        val turns = worker.finish()
        assertEquals(listOf(Stream.ME, Stream.THEM), turns.map { it.span.stream })
        assertEquals(listOf("refined", "refined"), turns.map { it.text })
        assertEquals(2, english.size)
        english.forEach { assertArrayEquals(preroll + voice, it, 0f) }
        turns.forEach { assertArrayEquals(voice, it.voicedAudio, 0f) }
        assertTrue(verified.isEmpty())
        assertEquals(1, opens)
        assertEquals(1, prepares)
        verifier.close()
        assertEquals(1, closes)
        other.close()
        root.close()
    }

    @Test
    fun `only separated English tracks including verified promotions reach the offline model`() = runTest {
        val tracks = listOf(pcm(), pcm(scale = .5f))
        val replay = OverlapReplay({ SpeechActivity.Simultaneous }, { tracks }, { VadChunkClassifier { true } })
        val lines = runTurn(pcm(scale = .75f), replay, "en", "en", "weak-en")
        assertEquals(listOf(0, 1), lines.map { it.sourceIndex })
        assertEquals(listOf("refined", "refined"), lines.map { it.text })
        assertEquals(2, english.size)
        tracks.forEachIndexed { i, track -> assertArrayEquals(track, english[i], 0f) }
        assertArrayEquals(tracks.last(), verified.single(), 0f)
        // A successful promotion needs no third decode via a Vox English fork.
        assertEquals(listOf(SpeechRoute.ENGLISH, SpeechRoute.ENGLISH, SpeechRoute.REGIONAL), decoded)
        close()
    }

    @Test
    fun `confirmed simultaneous speech vetoes a rough handoff and refines only isolated tracks`() = runTest {
        val mixed = pcm(49_152, .8f)
        val tracks = listOf(pcm(mixed.size, .4f), pcm(mixed.size, -.4f))
        var scans = 0
        var splits = 0
        val replay = OverlapReplay({ SpeechActivity.Handoff(mixed.size / 2) }, { error("no fallback") },
            { VadChunkClassifier { true } },
            fastSeparate = { splits++; assertArrayEquals(mixed, it, 0f); tracks },
            diarizen = { scans++; IntArray(799) { 5 } })
        val lines = runTurn(mixed, replay, "en", "en", "weak-en", "weak-en", "weak-zh", "weak-zh")
        assertEquals(1, scans)
        assertEquals(1, splits)
        assertEquals(listOf(0, 1), lines.map { it.sourceIndex })
        assertEquals(listOf("refined", "MANDARIN"), lines.map { it.text })
        assertEquals(listOf("Kroko XL", "VoxNexus Mandarin"), lines.map { it.decoderName })
        assertArrayEquals(tracks.first(), english.single(), 0f)
        lines.forEachIndexed { i, line ->
            assertEquals(0L, line.span.startSample)
            assertEquals(mixed.size.toLong(), line.span.endSample)
            assertArrayEquals(tracks[i], line.voicedAudio, 0f)
            assertArrayEquals(tracks[i], verified[i], 0f)
        }
        close()
    }

    @Test
    fun `brief interruption keeps streaming words without a second decode of the mixture`() = runTest {
        val mixed = pcm(40_960).also { it.fill(-.6f, 53 * 320, 65 * 320) }
        val replay = OverlapReplay({ SpeechActivity.Simultaneous }, { error("short interruption") },
            { error("no split") }, diarizen = { IntArray(799) { if (it in 53..64) 5 else 1 } })
        val direct = runTurn(mixed, replay, "en", "en").single()
        val uncertain = runTurn(mixed, replay, "weak-en", "weak-en").single()
        assertEquals(listOf("ENGLISH", "REGIONAL"), listOf(direct.text, uncertain.text))
        assertTrue(verified.isEmpty() && english.isEmpty())
        for (turn in listOf(direct, uncertain)) {
            assertTrue(turn.anonymousPrimary)
            assertTrue(checkNotNull(turn.voicedAudio).all { it > 0f })
        }
        close()
    }

    @Test
    fun `single voice confirmed by timing still gets one eligible specialist retry`() = runTest {
        val speech = pcm(40_960)
        val replay = OverlapReplay({ SpeechActivity.Simultaneous }, { error("single speaker") },
            { error("no split") }, diarizen = { IntArray(799) { 1 } })
        val line = runTurn(speech, replay, "weak-en", "weak-en").single()
        assertTrue(line.anonymousPrimary)
        assertEquals("refined", line.text)
        assertArrayEquals(checkNotNull(line.voicedAudio), verified.single(), 0f)
        assertArrayEquals(speech, english.single(), 0f)
        close()
    }

    @Test
    fun `missing first fast track skips decoding its partner before retrying the untouched mix`() = runTest {
        val mixed = pcm(scale = .75f)
        val fast = listOf(pcm(scale = -.3f), pcm(scale = .3f))
        val fallback = listOf(pcm(scale = .5f), pcm(scale = .8f))
        val replay = OverlapReplay({ SpeechActivity.Simultaneous }, { assertArrayEquals(mixed, it, 0f); fallback },
            { VadChunkClassifier { it.first() > 0f } }, fastSeparate = { fast })
        val lines = runTurn(mixed, replay, "en", "en", "en", "en")
        assertEquals(listOf(0, 1), lines.map { it.sourceIndex })
        assertEquals(2, english.size)
        fallback.forEachIndexed { i, track -> assertArrayEquals(track, english[i], 0f) }
        close()
    }

    @Test
    fun `handoff votes independently and never refines Mandarin or the original span`() = runTest {
        val first = pcm()
        val replay = OverlapReplay({ SpeechActivity.Handoff(first.size) }, { error("handoff") },
            { VadChunkClassifier { true } })
        val lines = runTurn(first + pcm(scale = -1f), replay, "en", "en", "weak-en", "weak-zh")
        assertEquals(listOf("refined", "MANDARIN"), lines.map { it.text })
        assertEquals(listOf("Kroko XL", "VoxNexus Mandarin"), lines.map { it.decoderName })
        assertArrayEquals(first, english.single(), 0f)
        assertEquals(listOf(0L, first.size.toLong()), lines.map { it.span.startSample })
        close()
    }

    @Test
    fun `unresolved overlap short regional Mandarin and disputed English never open the decoder`() = runTest {
        val failed = OverlapReplay({ SpeechActivity.Simultaneous }, { emptyList() }, { error("failed") })
        val mixed = runTurn(pcm(), failed, "en").single()
        assertTrue(mixed.unresolvedOverlap)
        assertEquals("ENGLISH", mixed.text)
        assertEquals("regional", runTurn(pcm(16_384), single).single().text)
        assertEquals("regional", runTurn(pcm(), single, "ms").single().text)
        assertEquals("MANDARIN", runTurn(pcm(), single, "zh").single().text)
        assertEquals("ENGLISH", runTurn(pcm(40_960), single, "en", "zh").single().text)
        assertEquals("ENGLISH", runTurn(pcm(57_344), single, "en", "zh", "en").single().text)
        assertEquals("ENGLISH", runTurn(pcm(57_344), single, "en", "weak-ms", "en").single().text)
        assertEquals("ENGLISH", runTurn(pcm(40_960), single, "weak-en", "weak-ms").single().text)
        assertEquals("regional", runTurn(pcm(57_344), single, "en", "zh", "zh").single().text)
        assertEquals("regional", runTurn(pcm(scale = -1f), single, "weak-en").single().text)
        assertEquals(0, opens)
        close()
        assertEquals(0, closes)
    }

    @Test
    fun `unclassified and disputed turns keep live speech but the next clean turn recovers`() = runTest {
        root.prepare({}, {})
        votes += "en"
        val raw = LivePass("id", Stream.ME, root, { true }, regionalFinals = finals)
        raw.begin()
        raw.accept(pcm())
        assertEquals("ENGLISH", raw.finish().single().text)
        assertEquals("ENGLISH", runTurn(pcm(40_960), single, "en", "zh").single().text)
        assertEquals(0, opens)
        assertEquals("refined", runTurn(pcm(), single, "en").single().text)
        assertEquals(1, english.size)
        close()
    }

    @Test
    fun `blank or broken offline decode preserves Vox and leaves other retries working`() = runTest {
        recognize = { if (english.size < 3) " " else error("native error") }
        for (code in listOf("en", "weak-en", "weak-en", "en")) {
            val line = runTurn(pcm(), single, code).single()
            assertEquals("ENGLISH", line.text)
            assertEquals("VoxNexus English", line.decoderName)
            assertFalse(line.unresolvedOverlap)
        }
        assertEquals("MANDARIN", runTurn(pcm(scale = -1f), single, "weak-zh").single().text)
        assertEquals("regional", runTurn(pcm(), single, "ta").single().text)
        assertEquals(3, english.size)
        assertEquals(1, warnings.size)
        assertEquals(1, closes)
        close()
        assertEquals(1, closes)
    }

    @Test
    fun `failed cold prepare gets one attempt and releases its slot`() = runTest {
        prepare = { error("load failed") }
        repeat(2) { assertEquals("ENGLISH", runTurn(pcm(), single, "en").single().text) }
        assertEquals(1, closes)
        close()
        assertEquals(1, opens)
        assertEquals(1, closes)
        assertEquals(1, warnings.size)
    }

    @Test
    fun `cancelled promotion never retries a different decoder`() {
        recognize = { throw CancellationException() }
        assertThrows(CancellationException::class.java) { runTest { runTurn(pcm(), single, "weak-en") } }
        assertEquals(listOf(SpeechRoute.REGIONAL), decoded)
        assertTrue(warnings.isEmpty())
        close()
    }

    @Test fun `buffered worker signals actual separation and fallback without leaking lane drafts`() = runTest {
        val stages = mutableListOf<SpeechProgress>()
        val worker = BufferedSpeechWorker(this, onProgress = stages::add)
        val replay = OverlapReplay({ SpeechActivity.Simultaneous }, { emptyList() },
            { VadChunkClassifier { true } }, fastSeparate = { emptyList() })
        votes.add("en")
        root.prepare({}, {})
        val pass = LivePass("id", Stream.ME, root, { true }, overlap = replay, worker = worker)
        pass.begin()
        val line = (pass.accept(pcm()) + pass.finish()).single()
        assertTrue(line.unresolvedOverlap)
        assertEquals(listOf(SpeechStage.FINALIZING, SpeechStage.CHECKING, SpeechStage.SEPARATING,
            SpeechStage.RETRYING), stages.map { it.stage })
        assertTrue(stages.all { it.id == line.span.id && it.text == line.text && it.startMs == line.span.startMs })
        close()
    }

    private suspend fun runTurn(audio: FloatArray, replay: OverlapReplay, vararg codes: String): List<LiveSegment> {
        votes.addAll(codes.toList())
        root.prepare({}, {})
        val pass = LivePass("id", Stream.ME, root, { true }, overlap = replay, regionalFinals = finals)
        pass.begin()
        return pass.accept(audio) + pass.finish()
    }

    private fun close() {
        verifier.close()
        root.close()
    }

    private fun pcm(size: Int = 24_576, scale: Float = 1f) = FloatArray(size) { scale * ((it % 300 + 1) / 400f) }

    private fun lid(predict: (FloatArray) -> String) = object : SpokenLanguageId {
        override fun scores(samples: FloatArray): Map<String, Double> {
            val code = predict(samples)
            return mapOf(code.removePrefix("weak-") to 0.0, "other" to if (code.startsWith("weak-")) -1.0 else -5.0)
        }
        override fun close() = Unit
    }

    private inner class Vox(private val route: SpeechRoute) : StreamingAsrSlot {
        override val displayName = route.name
        override val capabilities = AsrCapabilities(streaming = true)
        override fun status() = SlotStatus.Ready
        override fun fork() = Vox(route)
        override fun startStream() = Unit
        override suspend fun accept(samples: FloatArray) = route.name
        override fun isEndpoint() = false
        override suspend fun finishSegment() = route.name.also { decoded += route }
        override fun resetStream() = Unit
        override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) = Unit
        override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions) =
            error("streaming only")
        override fun close() = Unit
    }

    private inner class English : AsrSlot {
        override val displayName = "English offline"
        override val capabilities = AsrCapabilities()
        override fun status() = SlotStatus.Ready
        override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
            prepares++
            this@EnglishFinalsTest.prepare()
        }
        override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions): String {
            english += samples
            return recognize()
        }
        override fun close() { closes++ }
    }
}
