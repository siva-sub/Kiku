package com.kiku.ml.text

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.core.Deliverable
import com.kiku.core.Licence
import com.kiku.core.SlotName
import com.kiku.pipeline.model.ModelArtifact
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.model.ModelRuntime
import com.kiku.pipeline.text.GenerationRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Same notes prompt as the LFM3 phone test, through the current Qwen3.5-0.8B llama.cpp path. */
@RunWith(AndroidJUnit4::class)
class QwenNotesPhoneTest {

    private val model = File("/data/local/tmp/speakoflow/Qwen3.5-0.8B-Q4_K_M.gguf")
    private val transcript =
        "Ana: We agreed to ship the onboarding refresh on Friday.\n" +
            "Sam: I will send the updated budget of \$23,450 by Tuesday.\n" +
            "Ana: The vendor contract is approved for another year.\n"

    @Test
    fun notesFromTranscriptOnThePhone() = runBlocking {
        assumeTrue("Qwen model not pushed", model.isFile)
        assumeTrue("native llama runtime not built", LlamaNative.available)
        val deliverable = Deliverable(
            id = "notes-qwen3.5-0.8b-q4-k-m-gguf",
            displayName = "Qwen3.5 0.8B Q4_K_M",
            slot = SlotName.NOTES,
            pinnedUrl = "https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/resolve/" +
                "6ab461498e2023f6e3c1baea90a8f0fe38ab64d0/Qwen3.5-0.8B-Q4_K_M.gguf",
            sha256 = "bd258782e35f7f458f8aced1adc053e6e92e89bc735ba3be89d38a06121dc517",
            downloadBytes = model.length(),
            residentBytes = 1_109_000_000,
            licence = Licence.APACHE_2,
            licenceCheckedOn = "2026-11-01",
            evidence = "catalogue/models.json"
        )
        val pack = ModelPack(
            id = "notes-qwen3.5-0.8b-q4-k-m",
            displayName = "Notes — Qwen3.5 0.8B",
            slot = SlotName.NOTES,
            runtime = ModelRuntime.LLAMA_GGUF,
            artifacts = listOf(ModelArtifact("Qwen3.5-0.8B-Q4_K_M.gguf", deliverable))
        )
        val lease = ModelPackLease(pack, mapOf("Qwen3.5-0.8B-Q4_K_M.gguf" to model)) {}
        val generator = LlamaTextGenerator.open(lease)
        try {
            val request = GenerationRequest(
                system = "You write meeting notes. Given a transcript, list decisions and action items " +
                    "with owners and dates. Do not invent facts.",
                prompt = transcript + "\nWrite the notes.",
                maxTokens = 220,
                deadlineMs = 120_000,
                greedy = true
            )
            val started = SystemClock.elapsedRealtime()
            val first = generator.generate(request)
            val firstMs = SystemClock.elapsedRealtime() - started
            val warmStart = SystemClock.elapsedRealtime()
            val second = generator.generate(request)
            val warmMs = SystemClock.elapsedRealtime() - warmStart
            Log.i(TAG, "RESULT model=Qwen3.5-0.8B-Q4 loadAndFirstMs=$firstMs warmMs=$warmMs " +
                "chars=${first.text.length} complete=${first.complete}")
            Log.i(TAG, "NOTES ${first.text.replace('\n', ' ')}")
            assertTrue("Qwen notes should keep Friday", first.text.contains("Friday"))
            assertTrue("Qwen notes should keep an owner", first.text.contains("Ana") || first.text.contains("Sam"))
            assertTrue("Qwen notes should keep the budget", first.text.contains("23,450") || first.text.contains("23450"))
            assertTrue("warm generate should be faster than the load call", warmMs < firstMs)
        } finally {
            generator.close()
            lease.close()
        }
    }

    private companion object {
        const val TAG = "KIKU_BAKEOFF"
    }
}
