package com.kiku.ml.text

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The first rung is exercised through its real capability check. On an emulator without AICore the honest
 * outcome is Unavailable and a null generator, which is the transcript-only fallback; a device with AICore
 * takes the real generation branch. Neither branch is faked.
 */
@RunWith(AndroidJUnit4::class)
class MlKitTextGeneratorInstrumentedTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun capabilityCheckDecidesBetweenRealSystemGenerationAndTranscriptOnly() =
        runBlocking {
            val availability = MlKitTextGenerator.probe(context)
            when (availability) {
                is TextGeneratorAvailability.Available -> {
                    assertTrue(availability.providerId == MlKitTextGenerator.PROVIDER_ID)
                    val summarizer =
                        requireNotNull(MlKitTextGenerator.openSummarizer(context)) {
                            "AVAILABLE must produce a usable system summariser"
                        }
                    val summary =
                        summarizer.summarize(
                            SummaryChunk(
                                text = "Ana asked for the 40-seat tier and will confirm SSO by Friday.",
                                utteranceIds = listOf("u1", "u7"),
                            ),
                            deadlineMs = 60_000,
                        )
                    assertTrue("AVAILABLE system model returned an empty summary", summary.text.isNotBlank())
                    assertEquals(listOf("u1", "u7"), summary.citedUtteranceIds)
                    assertEquals("mlkit-summary", summary.rung)
                    assertTrue(
                        "system summariser must not claim GBNF",
                        summarizer.capabilities.grammar == GrammarSupport.NONE,
                    )
                    summarizer.close()
                }

                is TextGeneratorAvailability.Unavailable -> {
                    assertTrue(availability.reason.isNotBlank())
                    assertTrue("an unavailable system model must not open", MlKitTextGenerator.open(context) == null)
                }
            }
        }
}
