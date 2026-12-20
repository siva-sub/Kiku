package com.kiku.pipeline.asr

import com.kiku.core.SlotStatus
import com.kiku.core.Stream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MandarinFinalsTest {
    private val votes = ArrayDeque<String>()
    private val warnings = mutableListOf<String>()
    private val attempts = mutableListOf<FloatArray>()
    private var prepares = 0
    private var closes = 0
    private var checks = 0
    private var amber = "zh"
    private var result: () -> String = { " 早上好 " }
    private val root = SpecialistAsr({ lid { votes.removeFirst() } }) { Fake(it.name) }
    private val verifier = SelectiveVerifier(
        open = { lid { checks++; amber } }, warn = warnings::add,
        openEnglish = { Fake("Kroko") }, openMandarin = { Fake("SenseVoice") }
    )
    private val single = OverlapReplay({ SpeechActivity.Single }, { error("single") }, { error("single") })

    @After
    fun close() {
        verifier.close()
        root.close()
    }

    @Test
    fun `confirmed Mandarin import uses retained audio even before the first scheduled language vote`() = runTest {
        root.prepare({}, {})
        root.useImportLanguage(SpeechRoute.MANDARIN)
        val speech = pcm(16_384)
        val lines = List(2) { turn(speech).single() }
        assertEquals(listOf("早上好", "早上好"), lines.map { it.text })
        assertEquals(listOf("SenseVoice", "SenseVoice"), lines.map { it.decoderName })
        assertEquals(1, prepares)
        assertEquals(0, checks)
        assertEquals(2, attempts.size)
        attempts.forEach { assertArrayEquals(speech, it, 0f) }
        verifier.close()
        assertEquals(1, closes)
    }

    @Test
    fun `direct and verified Mandarin tracks refine independently without decoding their mixture`() = runTest {
        val tracks = listOf(pcm(), pcm(scale = .5f))
        val overlap = OverlapReplay({ SpeechActivity.Simultaneous }, { tracks }, { VadChunkClassifier { true } })
        val lines = turn(pcm(scale = .7f), "zh", "zh", "weak-zh", replay = overlap)
        assertEquals(listOf(0, 1), lines.map { it.sourceIndex })
        assertEquals(listOf("早上好", "早上好"), lines.map { it.text })
        assertEquals(listOf("SenseVoice", "SenseVoice"), lines.map { it.decoderName })
        assertEquals(1, checks)
        assertEquals(1, prepares)
        assertEquals(2, attempts.size)
        tracks.forEachIndexed { i, track -> assertArrayEquals(track, attempts[i], 0f) }
    }

    @Test
    fun `weak dissent and changes keep automatic behavior and never load SenseVoice`() = runTest {
        assertEquals("Kroko", turn(pcm(), "en").single().text)
        assertEquals("regional", turn(pcm(), "ta").single().text)
        assertEquals("regional", turn(pcm(57_344), "zh", "en", "en").single().text)
        assertEquals("MANDARIN", turn(pcm(40_960), "zh", "en").single().text)
        assertEquals("MANDARIN", turn(pcm(57_344), "zh", "weak-ms", "zh").single().text)
        assertEquals("MANDARIN", turn(pcm(40_960), "weak-zh", "weak-ms").single().text)
        amber = "en"
        assertEquals("regional", turn(pcm(), "weak-zh").single().text)
        assertEquals(0, prepares)
    }

    @Test
    fun `abstention keeps Vox and failure disables only the broken Mandarin correction`() = runTest {
        result = { if (attempts.size < 3) "  " else error("failed decoder") }
        for (code in listOf("zh", "weak-zh", "weak-zh", "zh")) {
            assertEquals("MANDARIN", turn(pcm(), code).single().text)
        }
        assertEquals(3, attempts.size)
        assertEquals(1, closes)
        assertEquals(1, prepares)
        assertTrue(warnings.single().contains("Mandarin"))
        amber = "en"
        assertEquals("Kroko", turn(pcm(), "weak-en").single().text)
        assertEquals("regional", turn(pcm(), "ms").single().text)
    }

    @Test
    fun `cancellation is not an empty Mandarin transcript or an optional model failure`() {
        result = { throw CancellationException() }
        assertThrows(CancellationException::class.java) { runTest { turn(pcm(), "weak-zh") } }
        assertTrue(warnings.isEmpty())
        verifier.close()
        assertEquals(1, closes)
    }

    @Test
    fun `opting out bypasses only the uncertain language check`() = runTest {
        val direct = SelectiveVerifier(null, warnings::add, { Fake("Kroko") }, { Fake("SenseVoice") })
        direct.use {
            assertEquals("regional", turn(pcm(), "weak-zh", verify = it).single().text)
            assertEquals("regional", turn(pcm(), "weak-en", verify = it).single().text)
            assertEquals("早上好", turn(pcm(), "zh", verify = it).single().text)
            assertEquals("Kroko", turn(pcm(), "en", verify = it).single().text)
        }
        assertTrue(warnings.isEmpty())
    }

    @Test
    fun `old trailing refinement lambda remains English only`() = runTest {
        val old = SelectiveVerifier({ error("direct route") }, warnings::add) { Fake("Kroko") }
        try {
            assertEquals("Kroko", turn(pcm(), "en", verify = old).single().text)
            assertEquals("MANDARIN", turn(pcm(), "zh", verify = old).single().text)
        } finally {
            old.close()
        }
    }

    private suspend fun turn(
        audio: FloatArray, vararg codes: String, replay: OverlapReplay = single, verify: SelectiveVerifier = verifier
    ): List<LiveSegment> {
        votes.addAll(codes.toList())
        root.prepare({}, {})
        val finals = RegionalFinals({ "regional" }, warnings::add, verify)
        val pass = LivePass("test", Stream.ME, root, { true }, overlap = replay, regionalFinals = finals)
        pass.begin()
        return pass.accept(audio) + pass.finish()
    }

    private fun pcm(n: Int = 24_576, scale: Float = 1f) = FloatArray(n) { (it % 256 + 1) * scale / 256 }

    private fun lid(predict: () -> String) = object : SpokenLanguageId {
        override fun scores(samples: FloatArray): Map<String, Double> {
            val code = predict()
            return mapOf(code.removePrefix("weak-") to 0.0, "other" to if (code.startsWith("weak-")) -1.0 else -5.0)
        }
        override fun close() = Unit
    }

    private inner class Fake(override val displayName: String) : StreamingAsrSlot {
        override val capabilities = AsrCapabilities()
        override fun status() = SlotStatus.Ready
        override fun fork() = Fake(displayName)
        override fun startStream() = Unit
        override suspend fun accept(samples: FloatArray) = displayName
        override fun isEndpoint() = false
        override suspend fun finishSegment() = displayName
        override fun resetStream() = Unit
        override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
            if (displayName == "SenseVoice") prepares++
        }
        override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions): String {
            if (displayName != "SenseVoice") return displayName
            attempts += samples
            return result()
        }
        override fun close() { if (displayName == "SenseVoice") closes++ }
    }
}
