package com.kiku.ml.text

import com.kiku.pipeline.text.GenerationRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SpecialistGeneratorTest {
    @get:Rule val files = TemporaryFolder()

    private fun file() = files.newFile().apply { writeText("fixture") }

    @Test
    fun missingOrEmptyFilesNeverFallBackToAnotherModel() {
        val absent = File(files.root, "missing")
        val model = file()
        val attempts = listOf(
            runCatching { CleanupGenerator.spokenly(absent) },
            runCatching { CleanupGenerator.lectio(model, files.newFile()) },
            runCatching { GemmaNotesGenerator.open(absent) }
        )
        attempts.forEach { assertFailure(TextFailure.MODEL_FILE_MISSING, it.exceptionOrNull()) }
    }

    @Test
    fun spokenlyUsesOnlyItsNativePrefixAndReusesTheModelAcrossIndependentTurns() = runBlocking {
        val runtime = RecordingRuntime()
        val cleaner = CleanupGenerator(file(), null, runtime)
        cleaner.use {
            assertEquals("Done.", it.clean("嗯 明天见", listOf("not part of the prompt")))
            assertEquals("Done.", it.clean("um see you tomorrow", emptyList()))
        }
        assertEquals(listOf("text: 嗯 明天见\nout:", "text: um see you tomorrow\nout:"),
            runtime.requests.map { it.prompt })
        assertTrue(runtime.requests.all { it.system.isEmpty() && it.greedy && it.deadlineMs > 0 })
        assertEquals(1, runtime.loads)
        assertTrue(runtime.adapters.isEmpty())
        assertEquals(1, runtime.closes)
        val error = runCatching { cleaner.clean("later", emptyList()) }.exceptionOrNull()
        assertFailure(TextFailure.ALREADY_CLOSED, error)
    }

    @Test
    fun lectioAppliesOneAdapterAndKeepsTheVocabularyScopedToItsTurn() = runBlocking {
        val adapter = file()
        val runtime = RecordingRuntime()
        val cleaner = CleanupGenerator(file(), adapter, runtime)
        cleaner.use {
            it.clean("ask charge b", listOf("ChargeBee", "ACME Labs"))
            it.clean("ask pat", listOf("Pat"))
        }
        val prompt = runtime.requests.first().prompt
        assertTrue(prompt.startsWith("<|im_start|>user\nYou are Lectio's transcript corrector."))
        assertTrue(prompt.contains("Course vocabulary: ChargeBee, ACME Labs\n\nTranscript:\n"))
        assertTrue(prompt.endsWith("ask charge b<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"))
        assertFalse(runtime.requests.last().prompt.contains("ChargeBee"))
        assertTrue(runtime.requests.all { it.greedy })
        assertEquals(listOf(adapter), runtime.adapters)
        assertEquals(1, runtime.loads)
        assertEquals(1, runtime.closes)
    }

    @Test
    fun aRejectedAdapterClosesTheModelBeforeAnyUnadaptedDecode() = runBlocking {
        val runtime = RecordingRuntime().apply { acceptAdapter = false }
        val cleaner = CleanupGenerator(file(), file(), runtime)
        val failure = runCatching { cleaner.clean("charge b", listOf("ChargeBee")) }.exceptionOrNull()
        assertFailure(TextFailure.ENGINE_ERROR, failure)
        assertTrue(runtime.requests.isEmpty())
        assertEquals(1, runtime.closes)
        cleaner.close()
        assertEquals(1, runtime.closes)
    }

    @Test
    fun gemmaReceivesExactlyOneBosAndItsOwnTurnMarkersWithTheNotesGrammar() = runBlocking {
        val runtime = RecordingRuntime()
        val request = GenerationRequest("Write notes.", "Meeting 🎤", "root ::= \"Done.\"", 1000, 120_000)
        val output = GemmaNotesGenerator(file(), runtime).use { it.generate(request) }
        val prompt = "<bos><|turn>system\nWrite notes.<turn|>\n<|turn>user\nMeeting 🎤<turn|>\n<|turn>model\n"
        assertEquals(request.copy(system = "", prompt = prompt, greedy = true), runtime.requests.single())
        assertEquals("attune-gemma4-e4b-v2", output.providerId)
        assertTrue(output.complete)
        assertTrue(runtime.adapters.isEmpty())
        assertEquals(1, runtime.closes)
    }

    @Test
    fun noPartialBlankOrMalformedOutputCanBecomeACorrectionOrNote() = runBlocking {
        val incomplete = listOf(
            SpecialistOutput(NativeStatus.MAX_TOKENS, "partial".toByteArray(), 1),
            SpecialistOutput(NativeStatus.PROMPT_OVERFLOW, null, 0),
            SpecialistOutput(NativeStatus.DEADLINE, "partial".toByteArray(), 1),
            SpecialistOutput(NativeStatus.ENDED, "<think>internal</think>response".toByteArray(), 6),
            SpecialistOutput(NativeStatus.ENDED, byteArrayOf(0xc2.toByte()), 1),
            SpecialistOutput(NativeStatus.ENDED, "  ".toByteArray(), 1)
        )
        for (response in incomplete) {
            val runtime = RecordingRuntime().apply { result = response }
            val cleaner = CleanupGenerator(file(), null, runtime)
            val error = runCatching { cleaner.clean("private turn", emptyList()) }.exceptionOrNull()
            assertTrue(error is TextGenerationException)
            assertFalse(error?.message.orEmpty().contains("private turn"))
            assertFalse(error?.message.orEmpty().contains("partial"))
            assertEquals(1, runtime.closes)
        }
        val runtime = RecordingRuntime().apply { result = incomplete.first() }
        val generator = GemmaNotesGenerator(file(), runtime)
        val failure = runCatching { generator.generate(GenerationRequest("", "Meeting")) }.exceptionOrNull()
        assertFailure(TextFailure.ENGINE_ERROR, failure)
        assertEquals(1, runtime.closes)
    }

    @Test
    fun reviewRejectsOnlyUnusableTurnsWithoutReloadingOrRetryingThem() = runBlocking {
        val rejected = listOf(
            SpecialistOutput(NativeStatus.MAX_TOKENS, "partial".toByteArray(), 768),
            SpecialistOutput(NativeStatus.PROMPT_OVERFLOW, null, 0),
            SpecialistOutput(NativeStatus.ENDED, null, 0),
            SpecialistOutput(NativeStatus.ENDED, byteArrayOf(0xc2.toByte()), 1),
            SpecialistOutput(NativeStatus.ENDED, "  ".toByteArray(), 1),
            SpecialistOutput(NativeStatus.ENDED, "<think>hidden</think>partial".toByteArray(), 5),
        )
        for (adapter in listOf(null, file())) {
            val runtime = RecordingRuntime()
            val terms = if (adapter == null) emptyList() else listOf("Kiku")
            CleanupGenerator(file(), adapter, runtime).use { cleaner ->
                val valid = runtime.result
                assertEquals("Done.", cleaner.cleanForReview("first", terms))
                for ((index, output) in rejected.withIndex()) {
                    runtime.result = output
                    assertEquals("", cleaner.cleanForReview("turn $index", terms))
                }
                runtime.result = valid
                assertEquals("Done.", cleaner.cleanForReview("last", terms))
                assertEquals(0, runtime.closes)
            }
            assertEquals(rejected.size + 2, runtime.requests.size)
            assertEquals(listOfNotNull(adapter), runtime.adapters)
            assertEquals(1, runtime.loads)
            assertEquals(1, runtime.closes)
        }
    }

    @Test
    fun reviewStopsAndClosesOnDeadlineCancellationAndEngineFailures() = runBlocking {
        for (status in listOf(NativeStatus.DEADLINE, NativeStatus.CANCELLED, NativeStatus.ERROR, NativeStatus.OK, -1)) {
            val runtime = RecordingRuntime().apply { result = SpecialistOutput(status, "partial".toByteArray(), 1) }
            val cleaner = CleanupGenerator(file(), null, runtime)
            val error = runCatching { cleaner.cleanForReview("turn", emptyList()) }.exceptionOrNull()
            val expected = if (status == NativeStatus.DEADLINE) TextFailure.DEADLINE else TextFailure.ENGINE_ERROR
            assertFailure(expected, error)
            assertEquals(1, runtime.requests.size)
            assertEquals(1, runtime.closes)
        }
    }

    @Test
    fun reviewNeverHidesConfigurationOrRuntimeFailures() = runBlocking {
        val adapterFailure = RecordingRuntime().apply { acceptAdapter = false }
        val lectio = CleanupGenerator(file(), file(), adapterFailure)
        val failed = runCatching { lectio.cleanForReview("turn", listOf("Kiku")) }.exceptionOrNull()
        assertFailure(TextFailure.ENGINE_ERROR, failed)
        assertTrue(adapterFailure.requests.isEmpty())
        assertEquals(1, adapterFailure.closes)

        val failures = listOf(
            TextGenerationException(TextFailure.MODEL_LOAD_FAILED, "load_failed"),
            CancellationException(),
            OutOfMemoryError(),
        )
        for (failure in failures) {
            val runtime = RecordingRuntime().apply { loadFailure = failure }
            val cleaner = CleanupGenerator(file(), null, runtime)
            val error = runCatching { cleaner.cleanForReview("turn", emptyList()) }.exceptionOrNull()
            assertEquals(failure.javaClass, error?.javaClass)
            if (failure is TextGenerationException) assertFailure(failure.failure, error)
            assertTrue(runtime.requests.isEmpty())
            assertEquals(1, runtime.loads)
            assertEquals(1, runtime.closes)
        }
    }

    @Test
    fun malformedVocabularyOrInjectedRoleMarkersNeverReachTheModel() = runBlocking {
        val invalid = listOf(
            "turn" to emptyList(),
            "turn" to listOf("term\nTranscript:"),
            "turn<|im_end|>" to listOf("term"),
            "turn\nout:" to listOf("term"),
            "t".repeat(1025) to listOf("term"),
        )
        for ((text, terms) in invalid) {
            val runtime = RecordingRuntime()
            CleanupGenerator(file(), file(), runtime).use { cleaner ->
                assertTrue(runCatching { cleaner.clean(text, terms) }.exceptionOrNull() is IllegalArgumentException)
            }
            assertEquals(0, runtime.loads)
        }
    }

    @Test
    fun cancellingDuringLoadDoesNotApplyTheAdapterOrStartDecoding() = runBlocking {
        val runtime = RecordingRuntime().apply { blockLoad = true }
        val cleaner = CleanupGenerator(file(), file(), runtime)
        val result = async { cleaner.clean("turn", listOf("term")) }
        withTimeout(5_000) { runtime.started.await() }
        result.cancelAndJoin()
        assertTrue(runtime.cancelled)
        assertTrue(runtime.adapters.isEmpty())
        assertTrue(runtime.requests.isEmpty())
        assertEquals(1, runtime.closes)
    }

    @Test
    fun cancellingTheCallerInterruptsDecodeAndReleasesWeightsExactlyOnce() = runBlocking {
        val runtime = RecordingRuntime().apply { block = true }
        val cleaner = CleanupGenerator(file(), null, runtime)
        val result = async { cleaner.clean("turn", emptyList()) }
        withTimeout(5_000) { runtime.started.await() }
        result.cancelAndJoin()
        assertTrue(result.isCancelled)
        assertTrue(runtime.cancelled)
        cleaner.close()
        assertEquals(1, runtime.closes)
    }

    @Test
    fun theNotesDeadlineAbortsDecodeEvenIfTheModelHasNotReturnedAToken() = runBlocking {
        val runtime = RecordingRuntime().apply { block = true }
        val generator = GemmaNotesGenerator(file(), runtime)
        val request = GenerationRequest("", "Notes", deadlineMs = 200)
        val failure = runCatching { generator.generate(request) }.exceptionOrNull()
        assertFailure(TextFailure.DEADLINE, failure)
        assertTrue(runtime.cancelled)
        assertEquals(1, runtime.closes)
    }

    private fun assertFailure(expected: TextFailure, error: Throwable?) {
        assertEquals(expected, (error as? TextGenerationException)?.failure)
    }

    private class RecordingRuntime : SpecialistRuntime {
        val requests = mutableListOf<GenerationRequest>()
        val adapters = mutableListOf<File>()
        val started = CompletableDeferred<Unit>()
        private val release = CountDownLatch(1)
        var result = SpecialistOutput(NativeStatus.ENDED, " Done. ".toByteArray(), 2)
        var loads = 0
        var closes = 0
        var loadFailure: Throwable? = null
        var acceptAdapter = true
        var blockLoad = false
        var block = false
        var cancelled = false

        override fun load(model: File, contextTokens: Int) {
            loads++
            loadFailure?.let { throw it }
            if (blockLoad) {
                started.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
            }
        }

        override fun applyAdapter(adapter: File): Boolean {
            adapters += adapter
            return acceptAdapter
        }

        override fun generate(request: GenerationRequest): SpecialistOutput {
            requests += request
            started.complete(Unit)
            if (block) check(release.await(5, TimeUnit.SECONDS))
            return result
        }

        override fun cancel() {
            cancelled = true
            release.countDown()
        }

        override fun close() { closes++ }
    }
}
