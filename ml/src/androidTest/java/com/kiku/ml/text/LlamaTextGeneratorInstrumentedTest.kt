package com.kiku.ml.text

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.pipeline.text.GenerationRequest
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.AfterClass
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Real generation against a provisioned Qwen3.5 0.8B Q4_K_M GGUF on the device/emulator. There is no stub:
 * a missing fixture is the only skip, and every assertion is about text the native runtime actually produced.
 */
@RunWith(AndroidJUnit4::class)
class LlamaTextGeneratorInstrumentedTest {
    companion object {
        private lateinit var generator: LlamaTextGenerator
        private lateinit var modelFile: File
        private var fixturePresent = false

        @JvmStatic
        @BeforeClass
        fun loadModel() {
            val arguments = InstrumentationRegistry.getArguments()
            val path =
                arguments.getString("kikuTextModel")
                    ?: "/data/local/tmp/kiku-text-models/Qwen3.5-0.8B-Q4_K_M.gguf"
            modelFile = File(path)
            fixturePresent = modelFile.isFile && modelFile.length() > 0
            if (!fixturePresent) return
            runBlocking {
                generator =
                    LlamaTextGenerator.open(
                        TestModelPacks.textModelLease(modelFile),
                        LlamaTextOptions(nCtx = 4096, maxOutputTokens = 1024),
                    )
            }
        }

        @JvmStatic
        @AfterClass
        fun releaseModel() {
            if (fixturePresent) generator.close()
        }
    }

    private fun assumeFixture() {
        assumeTrue("provisioned text GGUF missing at ${modelFile.absolutePath}", fixturePresent)
    }

    @Test
    fun realGenerationProducesNonEmptyText() =
        runBlocking {
            assumeFixture()
            val result =
                generator.generate(
                    GenerationRequest(
                        system = "You are a meeting note taker. Answer in one short sentence.",
                        prompt = "Summarise: Ana asked for the 40-seat tier and will confirm SSO by Friday.",
                        maxTokens = 64,
                        deadlineMs = 120_000,
                    ),
                )
            assertTrue("expected real tokens, got '${result.text}'", result.text.isNotBlank())
            assertTrue("token count must reflect decoded tokens", result.tokenCount > 0)
            assertTrue("duration must be measured", result.durationMs >= 0)
        }

    @Test
    fun grammarConstrainsTheDecoderToTheAllowedLanguage() =
        runBlocking {
            assumeFixture()
            val grammar = """root ::= "yes" | "no""""
            val result =
                generator.generate(
                    GenerationRequest(
                        system = "",
                        prompt = "Answer yes or no: is the sky blue?",
                        grammar = grammar,
                        maxTokens = 8,
                        deadlineMs = 60_000,
                    ),
                )
            val normalized = result.text.trim().lowercase()
            assertTrue("grammar allowed only yes/no, got '${result.text}'", normalized == "yes" || normalized == "no")
        }

    @Test
    fun separateCallsDoNotSeeEachOthersContext() =
        runBlocking {
            assumeFixture()
            val first =
                generator.generate(
                    GenerationRequest(
                        system = "",
                        prompt = "Repeat exactly this code word and nothing else: QZX441.",
                        maxTokens = 24,
                        deadlineMs = 60_000,
                    ),
                )
            val second =
                generator.generate(
                    GenerationRequest(
                        system = "",
                        prompt = "Repeat exactly this code word and nothing else: VWP882.",
                        maxTokens = 24,
                        deadlineMs = 60_000,
                    ),
                )
            assertTrue(first.text.isNotBlank())
            assertTrue(second.text.isNotBlank())
            assertFalse(
                "second call echoed the first call's code word, so context leaked: '${second.text}'",
                second.text.contains("QZX441", ignoreCase = false),
            )
            assertTrue("context must be empty after a completed call", generator.contextTokensForTest() == 0)
        }

    @Test
    fun deadlineAbortsAndReturnsPartialText() =
        runBlocking {
            assumeFixture()
            // The model is already loaded, so this deadline lands inside decode, not model loading.
            val result =
                generator.generate(
                    GenerationRequest(
                        system = "",
                        prompt = "Write a long detailed paragraph about on-device speech recognition.",
                        maxTokens = 256,
                        deadlineMs = 80,
                    ),
                )
            assertFalse("a deadline-cut reply must not be reported as complete", result.complete)
        }

    @Test
    fun coroutineCancellationStopsTheDecodeAndTheGeneratorStillWorks() =
        runBlocking {
            assumeFixture()
            val cancelled =
                withTimeoutOrNull(120) {
                    generator.generate(
                        GenerationRequest(
                            system = "",
                            prompt = "Write a very long story about a phone that listens.",
                            maxTokens = 512,
                            deadlineMs = 120_000,
                        ),
                    )
                }
            assertTrue("expected the timeout to cancel the call, got a completed reply", cancelled == null)
            val after =
                generator.generate(
                    GenerationRequest(
                        system = "",
                        prompt = "Say OK.",
                        maxTokens = 8,
                        deadlineMs = 60_000,
                    ),
                )
            assertTrue("generator must remain usable after cancellation", after.text.isNotBlank())
        }

    @Test
    fun explicitCancelReturnsPartialText() =
        runBlocking {
            assumeFixture()
            val deferred =
                async {
                    generator.generate(
                        GenerationRequest(
                            system = "",
                            prompt = "Count slowly from one to five hundred.",
                            maxTokens = 512,
                            deadlineMs = 120_000,
                        ),
                    )
                }
            delay(150)
            generator.cancel()
            val result = deferred.await()
            assertFalse("explicit cancel must not report a complete reply", result.complete)
            assertTrue("context must be empty after an aborted call", generator.contextTokensForTest() == 0)
        }
}
