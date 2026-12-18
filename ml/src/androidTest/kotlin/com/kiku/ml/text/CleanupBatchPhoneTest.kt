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
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Does one batched cleanup call preserve the per-utterance line boundaries the stage needs to map back? */
@RunWith(AndroidJUnit4::class)
class CleanupBatchPhoneTest {

    private val model = File("/data/local/tmp/speakoflow/SpeakoFlow-Mini-0.8B-Q4_K_M.gguf")

    @Test
    fun batchedCallKeepsLinesOrFallsBack() = runBlocking {
        assumeTrue("cleanup model not pushed", model.isFile)
        assumeTrue("native llama runtime not built", LlamaNative.available)
        val lease = lease()
        val generator = LlamaTextGenerator.open(lease)
        try {
            val lines = listOf(
                "Thanks for the update. I'll review it tonight.",
                "Let's ship it Thursday, no, Friday.",
                "The total is \$23,450 for 107 units.",
                "Email me at sam at example dot com",
                "First point. New paragraph. Second point.",
                "So the plan is—",
                "The meeting moved to 3:15pm tomorrow.",
                "Acme, sorry, Acme Corporation agreed."
            )
            val perLineStart = SystemClock.elapsedRealtime()
            val perLine = lines.map { generator.generate(DictationCleanup.request(it)).text.trim() }
            val perLineMs = SystemClock.elapsedRealtime() - perLineStart

            val batchStart = SystemClock.elapsedRealtime()
            val joined = generator.generate(DictationCleanup.request(lines.joinToString("\n"))).text.trim()
            val batchMs = SystemClock.elapsedRealtime() - batchStart
            val split = joined.lines().filter { it.isNotBlank() }
            Log.i(TAG, "RESULT perLineMs=$perLineMs batchMs=$batchMs lines=${lines.size} " +
                "batchedLines=${split.size} preserved=${split.size == lines.size}")
            Log.i(TAG, "BATCHED ${joined.replace('\n', '|')}")
            Log.i(TAG, "PER_LINE ${perLine.joinToString("|")}")
            val facts = listOf("Friday", "23,450").all { joined.contains(it) }
            val markedInput = lines.mapIndexed { index, line -> "[[${index + 1}]] $line" }.joinToString("\n")
            val markerStart = SystemClock.elapsedRealtime()
            val marked = generator.generate(DictationCleanup.request(markedInput)).text.trim()
            val markerMs = SystemClock.elapsedRealtime() - markerStart
            val markers = Regex("\\[\\[(\\d+)]]").findAll(marked).map { it.groupValues[1] }.toList()
            Log.i(TAG, "MARKED_MS=$markerMs markers=$markers preserved=${markers == (1..lines.size).map { it.toString() }}")
            Log.i(TAG, "MARKED ${marked.replace('\n', '|')}")
            Log.i(TAG, "FACTS=$facts")
            Unit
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
