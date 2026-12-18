package com.kiku.app.notes

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.models.AndroidModelRepository
import com.kiku.core.CleanupStatus
import com.kiku.core.SlotName
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.ml.text.LlamaTextGenerator
import com.kiku.ml.text.LlamaTextOptions
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.notes.NoteTemplates
import com.kiku.pipeline.notes.NotesGenerator
import com.kiku.pipeline.notes.NotesOutcome
import com.kiku.pipeline.notes.NotesRung
import com.kiku.pipeline.text.GenerationRequest
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * End-to-end text pipeline in the production package: the real catalogue, the real content-addressed lease,
 * the APK's extracted native library directory, then Qwen generation and the notes parser under the grammar.
 *
 * The transcript is a small typed fixture, not a recording and not a user meeting. A missing installed model
 * is an explicit JUnit assumption with the exact pack/state/path, never a passing test.
 */
@RunWith(AndroidJUnit4::class)
class ProductionTextPipelineTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository = AndroidModelRepository(context)

    @After
    fun close() = repository.close()

    @Test
    fun productionQwenGeneratesCitedNotesForTheSyntheticFixture() = runBlocking {
        val lease = installedNotesLease()
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        assertTrue(
            "production APK did not extract libkiku_llm.so into ${nativeDir.absolutePath}",
            File(nativeDir, "libkiku_llm.so").isFile
        )
        val entry = lease.files.entries.firstOrNull { it.key.endsWith(".gguf", ignoreCase = true) }
        assertNotNull("the Qwen lease must expose its logical .gguf artifact", entry)
        assertEquals("the store lays models out as a content-addressed payload", "payload", entry?.value?.name)
        assertTrue("the leased Qwen file is missing", entry?.value?.isFile == true)

        val generator = LlamaTextGenerator.open(lease, LlamaTextOptions(nCtx = 2048, maxOutputTokens = 1024))
        try {
            assertEquals(
                "provider identity must be the logical pack, not the physical payload name",
                "llama.cpp/${lease.pack.id}",
                generator.providerId
            )
            val direct = generator.generate(
                GenerationRequest(
                    system = "",
                    prompt = "Say OK.",
                    maxTokens = 8,
                    deadlineMs = 120_000
                )
            )
            assertTrue("production Qwen returned no text: '${direct.text}'", direct.text.isNotBlank())

            val result = NotesGenerator(
                rungs = listOf(NotesRung(generator.providerId, generator)),
                deadlineMsPerChunk = 180_000
            ).generate(
                transcript = syntheticTranscript(),
                template = NoteTemplates.generic,
                participants = listOf("Ana")
            )
            val outcome = result.outcome
            if (outcome is NotesOutcome.TranscriptOnly) {
                throw AssertionError("production Qwen notes were transcript-only: ${outcome.reason}")
            }
            assertTrue("expected generated notes, got $outcome", outcome is NotesOutcome.Generated)
            val bullets = result.version?.bullets.orEmpty()
            assertTrue("generated notes must contain at least one bullet", bullets.isNotEmpty())
            assertTrue(
                "every generated bullet must cite the fixture transcript",
                bullets.all { it.citations.isNotEmpty() }
            )
        } finally {
            generator.close()
        }
    }

    /**
     * The Qwen pack must be installed and every constituent file leased. [AndroidModelRepository.lease] is
     * all-or-nothing, so a partial install is a skip with the exact state rather than a failed generation.
     */
    private fun installedNotesLease(): ModelPackLease {
        val pack = repository.defaultPack(SlotName.NOTES)
            ?: throw AssertionError("the catalogue has no default notes pack")
        val row = repository.rows.value.firstOrNull { it.pack.id == pack.id }
        val lease = repository.lease(pack.id)
        if (lease == null) {
            val modelsDir = File(context.filesDir, "models").absolutePath
            assumeTrue(
                "SKIP: ${pack.displayName} (${pack.id}) is not installed: row.state=${row?.state}; " +
                    "expected a complete lease under $modelsDir/blobs",
                false
            )
            error("unreachable: assumeTrue throws on a missing model")
        }
        return lease
    }

    /** A typed, deliberately tiny fixture: two turns, one owner, one due date. Never a user meeting. */
    private fun syntheticTranscript(): List<Utterance> = listOf(
        Utterance(
            id = "fixture-u1",
            sessionId = "fixture-session",
            stream = Stream.ME,
            speaker = SpeakerLabel.You,
            text = "We need the 40-seat tier and SSO by Friday.",
            cleanupStatus = CleanupStatus.COMPLETED,
            startMs = 0,
            endMs = 3_000
        ),
        Utterance(
            id = "fixture-u2",
            sessionId = "fixture-session",
            stream = Stream.THEM,
            speaker = SpeakerLabel.Them,
            text = "Ana will confirm pricing with finance tomorrow.",
            cleanupStatus = CleanupStatus.COMPLETED,
            startMs = 3_000,
            endMs = 6_000
        )
    )
}
