package com.kiku.ml.text

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.pipeline.text.GenerationRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Close is idempotent and a closed generator refuses work instead of touching a freed native handle. */
@RunWith(AndroidJUnit4::class)
class LlamaTextGeneratorResourceTest {
    @Test
    fun closeIsIdempotentAndALeaseBackedGeneratorRefusesAfterClose() =
        runBlocking {
            val path =
                InstrumentationRegistry.getArguments().getString("kikuTextModel")
                    ?: "/data/local/tmp/kiku-text-models/Qwen3.5-0.8B-Q4_K_M.gguf"
            val file = File(path)
            assumeTrue("provisioned text GGUF missing at ${file.absolutePath}", file.isFile)
            val generator =
                LlamaTextGenerator.open(
                    TestModelPacks.textModelLease(file),
                    LlamaTextOptions(nCtx = 4096, maxOutputTokens = 1024),
                )
            try {
                val first =
                    generator.generate(
                        GenerationRequest(system = "", prompt = "Say OK.", maxTokens = 8, deadlineMs = 60_000),
                    )
                assertTrue(first.text.isNotBlank())
            } finally {
                generator.close()
                generator.close()
            }
            var failedAsClosed = false
            try {
                generator.generate(GenerationRequest(system = "", prompt = "Say OK.", maxTokens = 4))
            } catch (error: TextGenerationException) {
                failedAsClosed = error.failure == TextFailure.ALREADY_CLOSED
            }
            assertTrue("closed generator must refuse new calls", failedAsClosed)
        }
}
