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
import com.kiku.pipeline.transcript.DictationCleanup
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** On-phone cleanup model: pinned SpeakoFlow Q4 through Kiku's llama.cpp runtime, cleanup cases + latency. */
@RunWith(AndroidJUnit4::class)
class CleanupPhoneTest {

    private val model = File("/data/local/tmp/speakoflow/SpeakoFlow-Mini-0.8B-Q4_K_M.gguf")

    @Test
    fun cleanupModelOnThePhone() = runBlocking {
        assumeTrue("cleanup model not pushed", model.isFile)
        assumeTrue("native llama runtime not built", LlamaNative.available)
        val lease = lease()
        val generator = LlamaTextGenerator.open(lease)
        try {
            val cases = listOf(
                "no_op" to ("Thanks for the update. I'll review it tonight." to
                    "Thanks for the update. I'll review it tonight."),
                "retraction" to ("Let's ship it Thursday, no, Friday." to "Let's ship it Friday."),
                "number" to ("The total is \$23,450 for 107 units." to "The total is \$23,450 for 107 units."),
                "spoken_command" to ("First point. New paragraph. Second point." to null)
            )
            var passed = 0
            for ((name, pair) in cases) {
                val request = DictationCleanup.request(pair.first)
                val started = SystemClock.elapsedRealtime()
                val generated = generator.generate(request.copy(greedy = true))
                val elapsed = SystemClock.elapsedRealtime() - started
                val ok = pair.second?.let { generated.text.trim() == it } ?: generated.text.contains("\n")
                if (ok) passed++
                Log.i(TAG, "RESULT model=SpeakoFlow-Mini-Q4_K_M case=$name ok=$ok inferMs=$elapsed " +
                    "tokens=${generated.tokenCount} complete=${generated.complete} text=${generated.text.trim()}")
            }
            Log.i(TAG, "RESULT file=phone cleanup cases passed=$passed/${cases.size}")
            assertTrue("expected at least 3/4 cleanup cases on phone, got $passed", passed >= 3)
        } finally {
            generator.close()
            lease.close()
        }
    }

    private fun lease(): ModelPackLease {
        val deliverable = Deliverable(
            id = "speakoflow-mini-08b-q4-k-m-gguf",
            displayName = "SpeakoFlow Mini 0.8B Q4_K_M",
            slot = SlotName.DICTATION,
            pinnedUrl = "https://huggingface.co/SpeakoFlow/speakoflow-mini/resolve/" +
                "835431771f72820251fe6c6b4b07f12b000e2647/SpeakoFlow-Mini-0.8B-Q4_K_M.gguf",
            sha256 = "530e0a5d4e9314e3bae2c92aecf3ab39ca48e8cfecac41372058f9fcb742329d",
            downloadBytes = model.length(),
            residentBytes = 1_109_000_000,
            licence = Licence.APACHE_2,
            licenceCheckedOn = "2026-11-01",
            evidence = "docs/verification/2026-11-01-cleanup-gate.md"
        )
        val pack = ModelPack(
            id = "dictation-speakoflow-mini-0.8b-q4",
            displayName = "Cleanup — SpeakoFlow Mini 0.8B Q4_K_M",
            slot = SlotName.DICTATION,
            runtime = ModelRuntime.LLAMA_GGUF,
            artifacts = listOf(ModelArtifact("SpeakoFlow-Mini-0.8B-Q4_K_M.gguf", deliverable))
        )
        return ModelPackLease(pack, mapOf("SpeakoFlow-Mini-0.8B-Q4_K_M.gguf" to model)) {}
    }

    private companion object {
        const val TAG = "KIKU_BAKEOFF"
    }
}
