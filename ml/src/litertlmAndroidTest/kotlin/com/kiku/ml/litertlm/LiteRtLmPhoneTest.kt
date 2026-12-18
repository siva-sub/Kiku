package com.kiku.ml.litertlm

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.pipeline.text.GenerationRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * LFM3-1.7B-LiteRT on the phone, on a small transcript with known facts. First generate includes engine load;
 * the second is warm. Thinking is disabled by the adapter (LFM3 leaks ` thinking` into notes otherwise).
 */
@RunWith(AndroidJUnit4::class)
class LiteRtLmPhoneTest {

    private val model = File("/data/local/tmp/speakoflow/LFM3-1.7B_mixed_int4_ekv2048.litertlm")
    private val transcript =
        "Ana: We agreed to ship the onboarding refresh on Friday.\n" +
            "Sam: I will send the updated budget of \$23,450 by Tuesday.\n" +
            "Ana: The vendor contract is approved for another year.\n"

    @Test
    fun notesFromTranscriptOnThePhone() = runBlocking {
        assumeTrue("LFM3 model not pushed", model.isFile)
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val generator = LiteRtLmTextGenerator(model, cacheDir = cache)
        val gpuGenerator = LiteRtLmTextGenerator(model, gpu = true, cacheDir = cache)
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
            Log.i(TAG, "RESULT model=LFM3-1.7B-int4 loadAndFirstMs=$firstMs warmMs=$warmMs " +
                "chars=${first.text.length} complete=${first.complete}")
            Log.i(TAG, "NOTES ${first.text.replace('\n', ' ')}")
            assertTrue("expected Friday in notes: ${first.text}", first.text.contains("Friday"))
            assertTrue("expected an owner in notes: ${first.text}", first.text.contains("Ana") || first.text.contains("Sam"))
            assertTrue("expected the budget in notes: ${first.text}", first.text.contains("23,450") || first.text.contains("23450"))
            assertTrue("warm generate should be faster than the load call", warmMs < firstMs)
            repeat(2) { attempt ->
                val gpuStart = SystemClock.elapsedRealtime()
                val gpu = gpuGenerator.generate(request)
                val gpuMs = SystemClock.elapsedRealtime() - gpuStart
                Log.i(TAG, "RESULT model=LFM3-1.7B-int4-gpu attempt=$attempt loadOrTotalMs=$gpuMs " +
                    "chars=${gpu.text.length} complete=${gpu.complete}")
                assertTrue("GPU notes should keep Friday", gpu.text.contains("Friday"))
            }
        } finally {
            generator.close()
            gpuGenerator.close()
        }
    }

    private companion object {
        const val TAG = "KIKU_BAKEOFF"
    }
}
