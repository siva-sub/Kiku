package com.kiku.ml.litertlm

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.core.Deliverable
import com.kiku.core.Licence
import com.kiku.core.SlotName
import com.kiku.ml.text.LlamaNative
import com.kiku.ml.text.LlamaTextGenerator
import com.kiku.pipeline.model.ModelArtifact
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.model.ModelRuntime
import com.kiku.pipeline.text.GenerationRequest
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Quality benchmark for the three jobs a meeting copilot is judged on: notes/action items, pushback/risk
 * spotting, and mid-meeting questions. Outputs plus gold rubric data are written to the app's external files
 * directory; a host script scores them. No summary text is judged by its length here.
 */
@RunWith(AndroidJUnit4::class)
class ModelQualityBenchmarkTest {

    private data class Case(
        val id: String,
        val transcript: String,
        val gold: JSONObject
    )

    private val root = File("/data/local/tmp/speakoflow")
    private val cases = listOf(syncCase(), budgetCase())

    @Test
    fun compareNotesPushbackAndAsk() = runBlocking {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val qwenFile = File(root, "Qwen3.5-0.8B-Q4_K_M.gguf")
        val lfmFile = File(root, "LFM3-1.7B_mixed_int4_ekv4096.litertlm")
        assumeTrue("Qwen model missing", qwenFile.isFile)
        assumeTrue("LFM3 model missing", lfmFile.isFile)
        assumeTrue("native llama runtime missing", LlamaNative.available)

        val results = JSONObject().apply { put("cases", JSONArray()) }
        val qwenLease = qwenLease(qwenFile)
        val qwen = LlamaTextGenerator.open(qwenLease)
        val lfm = LiteRtLmTextGenerator(lfmFile, maxNumTokens = 4_096, cacheDir = cache)
        try {
            for (case in cases) {
                val caseJson = JSONObject().apply {
                    put("id", case.id)
                    put("transcript", case.transcript)
                    put("gold", case.gold)
                    put("runs", JSONArray())
                }
                for ((name, generator) in listOf("qwen" to qwen, "lfm3" to lfm)) {
                    val calls = runCatching { runCase(generator, case.transcript) }.getOrElse { error ->
                        JSONArray().put(JSONObject().put("task", "error")
                            .put("error", error::class.simpleName))
                    }
                    caseJson.getJSONArray("runs").put(JSONObject().put("model", name).put("calls", calls))
                }
                results.getJSONArray("cases").put(caseJson)
            }
        } finally {
            qwen.close()
            qwenLease.close()
            lfm.close()
        }
        val out = File(
            InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),
            "quality-results.json"
        )
        out.writeText(results.toString(2))
        Log.i(TAG, "QUALITY_WRITTEN ${out.absolutePath}")
        Unit
    }

    private suspend fun runCase(
        generator: com.kiku.pipeline.text.TextGenerator,
        transcript: String
    ): JSONArray {
        val calls = JSONArray()
        for (task in listOf("notes", "pushback", "ask")) {
            val request = requestFor(task, transcript)
            val started = SystemClock.elapsedRealtime()
            val outcome = runCatching { generator.generate(request) }
            calls.put(JSONObject().apply {
                put("task", task)
                put("ms", SystemClock.elapsedRealtime() - started)
                put("text", outcome.getOrNull()?.text.orEmpty())
                put("error", outcome.exceptionOrNull()?.let { it::class.simpleName })
            })
        }
        return calls
    }

    private fun requestFor(task: String, transcript: String): GenerationRequest = when (task) {
        "notes" -> GenerationRequest(
            system = "You write meeting notes. Return exactly three sections: Decisions, Action items " +
                "(owner, due date), Risks. Use only facts in the transcript. Do not invent owners or dates.",
            prompt = transcript + "\nWrite the notes.",
            maxTokens = 700, deadlineMs = 180_000, greedy = true
        )
        "pushback" -> GenerationRequest(
            system = "You are a meeting copilot. Identify up to three statements that deserve a pushback or " +
                "clarification, each with a short quote from the transcript as evidence. If nothing is " +
                "questionable, say so. Never invent evidence.",
            prompt = transcript + "\nList the pushbacks.",
            maxTokens = 260, deadlineMs = 180_000, greedy = true
        )
        else -> GenerationRequest(
            system = "Answer the question using only the transcript. If the transcript does not say, say " +
                "it is not stated. Keep the answer to two sentences.",
            prompt = transcript + "\nQuestion: What did we decide about the launch date, what is the " +
                "budget, and who owns the design review?",
            maxTokens = 160, deadlineMs = 180_000, greedy = true
        )
    }

    private fun syncCase(): Case {
        val transcript = """
            u1 Ana: We agreed to ship the onboarding refresh on Friday, but QA has not signed off yet.
            u2 Sam: The budget is 23,450 dollars, and I will send the updated sheet by Tuesday.
            u3 Ana: Marketing wants the same date, even though QA asked for another week.
            u4 Sam: Ana will own the design review; I can cover the vendor call.
            u5 Ana: The vendor renewal is approved for another year.
            u6 Sam: We are also assuming the API migration is done, but nobody confirmed that.
        """.trimIndent()
        val gold = JSONObject()
            .put("decisions", JSONArray().put("ship onboarding refresh Friday").put("vendor renewal approved"))
            .put("actions", JSONArray()
                .put(JSONObject().put("owner", "Sam").put("action", "send updated budget sheet").put("due", "Tuesday"))
                .put(JSONObject().put("owner", "Ana").put("action", "own the design review").put("due", "")))
            .put("risks", JSONArray().put("QA has not signed off").put("API migration not confirmed")
                .put("marketing date ignores QA"))
            .put("answerKeywords", JSONArray().put("Friday").put("23,450").put("Ana"))
            .put("notStated", JSONArray())
        return Case("sync", transcript, gold)
    }

    private fun budgetCase(): Case {
        val transcript = """
            u1 Ana: We planned 120 thousand for contractor spend, but the sheet says 102 thousand.
            u2 Sam: The difference is the two invoices that were paid late; the true spend is 118 thousand.
            u3 Ana: That still breaks the quarterly cap by 8 thousand, so we need a decision.
            u4 Sam: Proposal: pause the new contractor onboarding until next quarter and keep the two current ones.
            u5 Ana: Agreed. Sam will confirm the pause with finance by Wednesday.
            u6 Sam: Also, the dashboard numbers are stale; they have not been refreshed since Monday.
            u7 Ana: Then we should not present them in Thursday's review; ask finance for a fresh export.
            u8 Sam: I will request the export today.
        """.trimIndent()
        val gold = JSONObject()
            .put("decisions", JSONArray().put("pause new contractor onboarding until next quarter")
                .put("do not present stale dashboard numbers"))
            .put("actions", JSONArray()
                .put(JSONObject().put("owner", "Sam").put("action", "confirm pause with finance").put("due", "Wednesday"))
                .put(JSONObject().put("owner", "Sam").put("action", "request fresh finance export").put("due", "today"))
                .put(JSONObject().put("owner", "finance").put("action", "fresh export").put("due", "")))
            .put("risks", JSONArray().put("quarterly cap broken by 8 thousand")
                .put("dashboard numbers stale").put("late invoices confusion"))
            .put("answerKeywords", JSONArray().put("pause").put("118").put("finance"))
            .put("notStated", JSONArray().put("launch date").put("design review"))
        return Case("budget", transcript, gold)
    }

    private fun qwenLease(model: File): ModelPackLease {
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
        const val TAG = "KIKU_QUALITY"
    }
}
