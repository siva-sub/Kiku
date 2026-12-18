package com.kiku.ml.litertlm

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.pipeline.text.GenerationRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * How much transcript each notes model can take before its context is exhausted.
 *
 * The transcript is filler plus three planted facts (start, middle, end); a model that only answers from the
 * beginning, or fails with a context error, is not usable for a long meeting. Token counts are word-based
 * estimates (about 1.3 tokens/word); the phone's real tokenizer is authoritative.
 */
@RunWith(AndroidJUnit4::class)
class LongContextNotesPhoneTest {

    private val root = File("/data/local/tmp/speakoflow")
    private val system = "You write meeting notes. List the three decisions with owners and dates. Do not invent facts."

    @Test
    fun lfm3ContextLimits() = runBlocking {
        val files = listOf(
            "2048" to File(root, "LFM3-1.7B_mixed_int4_ekv2048.litertlm"),
            "4096" to File(root, "LFM3-1.7B_mixed_int4_ekv4096.litertlm")
        ).filter { it.second.isFile }
        assumeTrue("LFM3 files not pushed", files.isNotEmpty())
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        for ((tier, file) in files) {
            val generator = LiteRtLmTextGenerator(file, maxNumTokens = tier.toInt(), cacheDir = cache)
            try {
                for (words in listOf(700, 1_200, 2_600)) {
                    runOne("LFM3-int4-$tier", generator, transcript(words), words)
                }
            } finally {
                generator.close()
            }
        }
    }

    private suspend fun runOne(label: String, generator: LiteRtLmTextGenerator, transcript: String, words: Int) {
        val request = GenerationRequest(
            system = system,
            prompt = transcript + "\nWrite the notes.",
            maxTokens = 200,
            deadlineMs = 180_000,
            greedy = true
        )
        val started = SystemClock.elapsedRealtime()
        val outcome = runCatching { generator.generate(request) }
        val ms = SystemClock.elapsedRealtime() - started
        val text = outcome.getOrNull()?.text.orEmpty()
        val facts = listOf("Friday", "23,450", "renewal").count { text.contains(it) }
        Log.i(TAG, "RESULT model=$label words=$words estTokens=${(words * 1.3).toInt()} ms=$ms " +
            "facts=$facts/3 chars=${text.length} error=${outcome.exceptionOrNull()?.let { it::class.simpleName }}")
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

    private companion object {
        const val TAG = "KIKU_BAKEOFF"
    }
}
