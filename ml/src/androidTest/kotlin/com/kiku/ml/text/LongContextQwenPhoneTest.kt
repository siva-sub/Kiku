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
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Qwen's 4,096-token context on the same long-transcript probe as the LFM3 test. */
@RunWith(AndroidJUnit4::class)
class LongContextQwenPhoneTest {

    private val model = File("/data/local/tmp/speakoflow/Qwen3.5-0.8B-Q4_K_M.gguf")
    private val system = "You write meeting notes. List the three decisions with owners and dates. Do not invent facts."

    @Test
    fun qwenContextLimits() = runBlocking {
        assumeTrue("Qwen model not pushed", model.isFile)
        assumeTrue("native llama runtime not built", LlamaNative.available)
        val lease = lease()
        val generator = LlamaTextGenerator.open(lease)
        try {
            for (words in listOf(700, 1_200, 2_600)) {
                val request = GenerationRequest(
                    system = system,
                    prompt = transcript(words) + "\nWrite the notes.",
                    maxTokens = 200,
                    deadlineMs = 180_000,
                    greedy = true
                )
                val started = SystemClock.elapsedRealtime()
                val outcome = runCatching { generator.generate(request) }
                val ms = SystemClock.elapsedRealtime() - started
                val text = outcome.getOrNull()?.text.orEmpty()
                val facts = listOf("Friday", "23,450", "renewal").count { text.contains(it) }
                Log.i(TAG, "RESULT model=Qwen3.5-0.8B-Q4 words=$words estTokens=${(words * 1.3).toInt()} " +
                    "ms=$ms facts=$facts/3 chars=${text.length} " +
                    "error=${outcome.exceptionOrNull()?.let { it::class.simpleName }}")
            }
        } finally {
            generator.close()
            lease.close()
        }
    }

    private fun transcript(words: Int): String {
        val facts = listOf(
            "Ana: We will ship the onboarding refresh on Friday.",
            "Sam: The budget is 23,450 dollars, due Tuesday.",
            "Ana: The vendor renewal is approved for one year."
        )
        val filler = listOf(
            "Sam: I checked the dashboard and the numbers look stable.",
            "Ana: Let's keep the current design and revisit after launch.",
            "Sam: I will follow up with the platform team tomorrow."
        )
        val builder = StringBuilder()
        var index = 0
        while (builder.toString().split(' ').size < words) {
            if (index == 0) builder.appendLine(facts[0])
            if (index == 40) builder.appendLine(facts[1])
            if (index == 80) builder.appendLine(facts[2])
            builder.appendLine(filler[index % filler.size])
            index++
        }
        return builder.toString()
    }

    private fun lease(): ModelPackLease {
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
        return ModelPackLease(pack, mapOf("Qwen3.5-0.8B-Q4_K_M.gguf" to model)) {}
    }

    private companion object {
        const val TAG = "KIKU_BAKEOFF"
    }
}
