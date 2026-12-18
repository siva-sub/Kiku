package com.kiku.app.models.runtime

import com.kiku.core.SlotName
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.model.ModelRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt

/** The checker maps only measured probe results; a fake probe cannot force a health it did not measure. */
class ModelRuntimeCheckerTest {

    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun `loaded only is not inference checked`() = runTest {
        val probes = RecordingProbes { ModelRuntimeProbeResult.LoadedOnly }
        val result = checker(probes).check(
            lease(slot = SlotName.LIVE_ASR, runtime = ModelRuntime.SHERPA_STREAMING_CTC, artifactName = "model.onnx"),
            "build-1"
        )

        assertEquals(ModelRuntimeHealth.LOADED_ONLY, result.health)
        assertEquals(ModelRuntimeSupport.SUPPORTED, result.support)
        assertTrue(result.evidence.any { it.kind == ModelRuntimeEvidenceKind.RUNTIME_LOADED })
        assertEquals(1, probes.closed)
    }

    @Test
    fun `notes generated is inference checked`() = runTest {
        val probes = RecordingProbes { ModelRuntimeProbeResult.NotesGenerated(2, 3) }
        val result = checker(probes).check(lease(), "build-1")

        assertEquals(ModelRuntimeHealth.INFERENCE_CHECKED, result.health)
        assertTrue(
            result.evidence.any {
                it.kind == ModelRuntimeEvidenceKind.NOTES_GENERATED && it.detail == "bullets=2,citations=3"
            }
        )
    }

    @Test
    fun `empty or uncited notes fail`() = runTest {
        val result = checker(RecordingProbes { ModelRuntimeProbeResult.NotesGenerated(0, 0) })
            .check(lease(), "build-1")

        assertEquals(ModelRuntimeHealth.FAILED, result.health)
        assertEquals("NOTES_EMPTY_OR_UNCITED", result.failure?.code)
        assertEquals(ModelRuntimeCheckPhase.INFERENCE, result.failure?.phase)
    }

    @Test
    fun `the checker never returns the pre-check downloaded state`() = runTest {
        val result = checker(RecordingProbes { ModelRuntimeProbeResult.LoadedOnly }).check(
            lease(slot = SlotName.LIVE_ASR, runtime = ModelRuntime.SHERPA_STREAMING_CTC, artifactName = "model.onnx"),
            "build-1"
        )
        assertNotEquals(ModelRuntimeHealth.DOWNLOADED, result.health)
    }

    @Test
    fun `a valid embedding is inference checked`() = runTest {
        val result = checker(RecordingProbes { ModelRuntimeProbeResult.EmbeddingValidated(unitVector(768)) })
            .check(lease(slot = SlotName.EMBEDDING, artifactName = "embedding.gguf"), "build-1")

        assertEquals(ModelRuntimeHealth.INFERENCE_CHECKED, result.health)
        assertTrue(
            result.evidence.any {
                it.kind == ModelRuntimeEvidenceKind.EMBEDDING_VALIDATED && it.detail == "dim=768,norm=1.000"
            }
        )
    }

    @Test
    fun `embedding dimension finite and unit checks are named failures`() = runTest {
        val dimension = checker(RecordingProbes { ModelRuntimeProbeResult.EmbeddingValidated(unitVector(4)) })
            .check(lease(slot = SlotName.EMBEDDING, artifactName = "embedding.gguf"), "build-1")
        val nonFinite = checker(
            RecordingProbes {
                ModelRuntimeProbeResult.EmbeddingValidated(unitVector(768).also { it[0] = Float.NaN })
            }
        ).check(lease(slot = SlotName.EMBEDDING, artifactName = "embedding.gguf"), "build-1")
        val notUnit = checker(RecordingProbes { ModelRuntimeProbeResult.EmbeddingValidated(FloatArray(768) { 0.5f }) })
            .check(lease(slot = SlotName.EMBEDDING, artifactName = "embedding.gguf"), "build-1")

        assertEquals("EMBEDDING_DIMENSION_MISMATCH", dimension.failure?.code)
        assertEquals("EMBEDDING_NON_FINITE", nonFinite.failure?.code)
        assertEquals("EMBEDDING_NOT_UNIT", notUnit.failure?.code)
    }

    @Test
    fun `speech inference results are family checked`() = runTest {
        val asr = checker(RecordingProbes { ModelRuntimeProbeResult.SpeechTranscribed(42) }).check(
            lease(slot = SlotName.LIVE_ASR, runtime = ModelRuntime.SHERPA_STREAMING_CTC, artifactName = "model.onnx"),
            "build-1"
        )
        val vad = checker(RecordingProbes { ModelRuntimeProbeResult.VadDetected(3, 5) }).check(
            lease(slot = SlotName.VAD, runtime = ModelRuntime.SILERO_VAD, artifactName = "silero.onnx"),
            "build-1"
        )
        val diarization = checker(RecordingProbes { ModelRuntimeProbeResult.DiarizationLabelled(2) }).check(
            lease(
                slot = SlotName.DIARIZATION,
                runtime = ModelRuntime.LITERT_WESPEAKER,
                artifactName = "wespeaker.tflite"
            ),
            "build-1"
        )
        val speaker = checker(RecordingProbes { ModelRuntimeProbeResult.SpeakerEmbedded(unitVector(256)) }).check(
            lease(
                slot = SlotName.SPEAKER_EMBEDDING,
                runtime = ModelRuntime.LITERT_WESPEAKER,
                artifactName = "wespeaker.tflite"
            ),
            "build-1"
        )

        assertEquals(ModelRuntimeHealth.INFERENCE_CHECKED, asr.health)
        assertEquals(ModelRuntimeHealth.INFERENCE_CHECKED, vad.health)
        assertEquals(ModelRuntimeHealth.INFERENCE_CHECKED, diarization.health)
        assertEquals(ModelRuntimeHealth.INFERENCE_CHECKED, speaker.health)
        assertTrue(asr.evidence.any { it.kind == ModelRuntimeEvidenceKind.SPEECH_TRANSCRIBED })
        assertTrue(vad.evidence.any { it.kind == ModelRuntimeEvidenceKind.VAD_SPEECH_DETECTED })
        assertTrue(diarization.evidence.any { it.kind == ModelRuntimeEvidenceKind.DIARIZATION_SPANS })
        assertTrue(speaker.evidence.any { it.kind == ModelRuntimeEvidenceKind.SPEAKER_VECTOR })
    }

    @Test
    fun `empty speech evidence is a named inference failure`() = runTest {
        val asr = checker(RecordingProbes { ModelRuntimeProbeResult.SpeechTranscribed(0) }).check(
            lease(slot = SlotName.LIVE_ASR, runtime = ModelRuntime.SHERPA_STREAMING_CTC, artifactName = "model.onnx"),
            "build-1"
        )
        val vadShort = checker(RecordingProbes { ModelRuntimeProbeResult.VadDetected(0, 0) }).check(
            lease(slot = SlotName.VAD, runtime = ModelRuntime.SILERO_VAD, artifactName = "silero.onnx"),
            "build-1"
        )
        val vadSilent = checker(RecordingProbes { ModelRuntimeProbeResult.VadDetected(0, 5) }).check(
            lease(slot = SlotName.VAD, runtime = ModelRuntime.SILERO_VAD, artifactName = "silero.onnx"),
            "build-1"
        )
        val diarization = checker(RecordingProbes { ModelRuntimeProbeResult.DiarizationLabelled(0) }).check(
            lease(
                slot = SlotName.DIARIZATION,
                runtime = ModelRuntime.LITERT_WESPEAKER,
                artifactName = "wespeaker.tflite"
            ),
            "build-1"
        )
        val speaker = checker(RecordingProbes { ModelRuntimeProbeResult.SpeakerEmbedded(FloatArray(0)) }).check(
            lease(
                slot = SlotName.SPEAKER_EMBEDDING,
                runtime = ModelRuntime.LITERT_WESPEAKER,
                artifactName = "wespeaker.tflite"
            ),
            "build-1"
        )

        assertEquals("ASR_EMPTY_TRANSCRIPT", asr.failure?.code)
        assertEquals("VAD_FIXTURE_TOO_SHORT", vadShort.failure?.code)
        assertEquals("VAD_NO_SPEECH", vadSilent.failure?.code)
        assertEquals("DIARIZATION_NO_SPANS", diarization.failure?.code)
        assertEquals("SPEAKER_EMPTY_VECTOR", speaker.failure?.code)
    }

    @Test
    fun `a probe result from the wrong family is rejected`() = runTest {
        val probes = RecordingProbes { ModelRuntimeProbeResult.SpeechTranscribed(5) }
        val result = checker(probes).check(lease(), "build-1")

        assertEquals(ModelRuntimeHealth.FAILED, result.health)
        assertEquals("PROBE_RESULT_FAMILY_MISMATCH", result.failure?.code)
        assertEquals(1, probes.closed)
    }

    @Test
    fun `an unsupported family verifies files but never opens a probe`() = runTest {
        val probes = RecordingProbes { ModelRuntimeProbeResult.LoadedOnly }
        val result = checker(probes).check(
            lease(
                slot = SlotName.NOTES,
                runtime = ModelRuntime.PYANNOTE_SEGMENTATION,
                artifactName = "pyannote.tflite"
            ),
            "build-1"
        )

        assertEquals(ModelRuntimeHealth.FILES_VERIFIED, result.health)
        assertEquals(ModelRuntimeSupport.UNSUPPORTED, result.support)
        assertEquals("RUNTIME_FAMILY_UNSUPPORTED", result.unsupported?.code)
        assertEquals(0, probes.opened)
        assertTrue(result.evidence.any { it.code == "RUNTIME_FAMILY_UNSUPPORTED" })
    }

    @Test
    fun `blank runtime token fails before any probe`() = runTest {
        val probes = RecordingProbes { ModelRuntimeProbeResult.NotesGenerated(1, 1) }
        val result = checker(probes).check(lease(), "")

        assertEquals(ModelRuntimeHealth.FAILED, result.health)
        assertEquals(ModelRuntimeCheckPhase.CONFIG, result.failure?.phase)
        assertEquals("RUNTIME_VERSION_TOKEN_MISSING", result.failure?.code)
        assertEquals(0, probes.opened)
    }

    @Test
    fun `artifact size mismatch fails before any probe`() = runTest {
        val probes = RecordingProbes { ModelRuntimeProbeResult.NotesGenerated(1, 1) }
        val result = checker(probes).check(lease(declaredBytes = 9), "build-1")

        assertEquals(ModelRuntimeHealth.FAILED, result.health)
        assertEquals(ModelRuntimeCheckPhase.LEASE, result.failure?.phase)
        assertEquals("ARTIFACT_SIZE_MISMATCH", result.failure?.code)
        assertEquals(0, probes.opened)
    }

    @Test
    fun `a missing artifact key fails before any probe`() = runTest {
        val valid = lease()
        val probes = RecordingProbes { ModelRuntimeProbeResult.NotesGenerated(1, 1) }
        val result = checker(probes).check(
            RuntimeCheckFixtures.lease(valid.pack, emptyMap()),
            "build-1"
        )

        assertEquals("LEASE_ARTIFACT_KEY_MISSING", result.failure?.code)
        assertEquals(ModelRuntimeCheckPhase.LEASE, result.failure?.phase)
        assertEquals(0, probes.opened)
    }

    @Test
    fun `a missing speech fixture fails before any probe`() = runTest {
        val probes = RecordingProbes { ModelRuntimeProbeResult.LoadedOnly }
        val result = checker(probes).check(
            lease(slot = SlotName.LIVE_ASR, runtime = ModelRuntime.SHERPA_STREAMING_CTC, artifactName = "model.onnx"),
            "build-1",
            speechFixture = File(temporary.root, "missing.wav")
        )

        assertEquals("SPEECH_FIXTURE_MISSING", result.failure?.code)
        assertEquals(ModelRuntimeCheckPhase.CONFIG, result.failure?.phase)
        assertEquals(0, probes.opened)
    }

    @Test
    fun `cancellation propagates and closes the probe`() = runTest {
        val probes = RecordingProbes { throw CancellationException("cancel") }
        val thrown = runCatching { checker(probes).check(lease(), "build-1") }.exceptionOrNull()

        assertTrue("expected cancellation, got $thrown", thrown is CancellationException)
        assertEquals(1, probes.closed)
    }

    @Test
    fun `the caller keeps lease ownership`() = runTest {
        val releases = AtomicInteger()
        val caller = lease(release = { releases.incrementAndGet() })
        val probes = RecordingProbes { ModelRuntimeProbeResult.LoadedOnly }
        checker(probes).check(caller, "build-1")

        assertEquals(0, releases.get())
        assertNotSame(caller, probes.lastLease)
        caller.close()
        assertEquals(1, releases.get())
    }

    @Test
    fun `probe failures keep their safe phase code and cause`() = runTest {
        val probes = RecordingProbes {
            throw ModelRuntimeProbeException(
                ModelRuntimeCheckPhase.LOAD,
                "MODEL_LOAD_FAILED",
                "model_load_failed"
            )
        }
        val result = checker(probes).check(lease(), "build-1")

        assertEquals(ModelRuntimeHealth.FAILED, result.health)
        assertEquals(ModelRuntimeCheckPhase.LOAD, result.failure?.phase)
        assertEquals("MODEL_LOAD_FAILED", result.failure?.code)
        assertEquals("model_load_failed", result.failure?.safeCause)
        assertEquals(1, probes.closed)
    }

    @Test
    fun `unexpected exception messages are never surfaced`() = runTest {
        val probes = RecordingProbes { throw RuntimeException("SECRET prompt text") }
        val result = checker(probes).check(lease(), "build-1")

        assertEquals("UNEXPECTED_EXCEPTION", result.failure?.code)
        assertEquals("RuntimeException", result.failure?.safeCause)
        assertFalse(result.toString().contains("SECRET"))
    }

    @Test
    fun `same-length corruption is a digest failure before any probe`() = runTest {
        val expected = ByteArray(8) { it.toByte() }
        val corrupted = expected.copyOf().also { it[3] = (it[3] + 1).toByte() }
        val file = File(temporary.newFolder(), "model.gguf").apply { writeBytes(corrupted) }
        val pack = RuntimeCheckFixtures.pack(
            artifactName = "model.gguf",
            downloadBytes = expected.size.toLong(),
            artifactSha256 = RuntimeCheckFixtures.sha256(expected)
        )
        val probes = RecordingProbes { ModelRuntimeProbeResult.NotesGenerated(1, 1) }

        val result = checker(probes).check(RuntimeCheckFixtures.lease(pack, mapOf("model.gguf" to file)), "build-1")

        assertEquals(ModelRuntimeHealth.FAILED, result.health)
        assertEquals(ModelRuntimeCheckPhase.LEASE, result.failure?.phase)
        assertEquals("ARTIFACT_DIGEST_MISMATCH", result.failure?.code)
        assertEquals(0, probes.opened)
        assertFalse(result.evidence.any { it.kind == ModelRuntimeEvidenceKind.FILES_VERIFIED })
    }

    private fun checker(probes: ModelRuntimeProbes) = ModelRuntimeChecker(probes, 768)

    private fun lease(
        slot: SlotName = SlotName.NOTES,
        runtime: ModelRuntime = ModelRuntime.LLAMA_GGUF,
        artifactName: String = "model.gguf",
        declaredBytes: Long? = null,
        release: () -> Unit = {}
    ): ModelPackLease {
        val bytes = ByteArray(8) { it.toByte() }
        val file = File(temporary.newFolder(), artifactName).apply { writeBytes(bytes) }
        val pack = RuntimeCheckFixtures.pack(
            slot = slot,
            runtime = runtime,
            artifactName = artifactName,
            downloadBytes = declaredBytes ?: file.length(),
            artifactSha256 = RuntimeCheckFixtures.sha256(bytes)
        )
        return RuntimeCheckFixtures.lease(pack, mapOf(artifactName to file), release)
    }

    private fun unitVector(dimensions: Int): FloatArray {
        val value = 1f / sqrt(dimensions.toFloat())
        return FloatArray(dimensions) { value }
    }

    private class RecordingProbes(
        private val result: suspend () -> ModelRuntimeProbeResult
    ) : ModelRuntimeProbes {
        var opened = 0
        var closed = 0
        var lastLease: ModelPackLease? = null

        override suspend fun open(lease: ModelPackLease, speechFixture: File?): ModelRuntimeProbe {
            opened++
            lastLease = lease
            return object : ModelRuntimeProbe {
                override suspend fun run(): ModelRuntimeProbeResult = result()
                override fun close() { closed++ }
            }
        }
    }
}
