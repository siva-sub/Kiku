// Native loaders throw several exception types; each becomes a LOAD/INFERENCE code without its message.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.models.runtime

import com.kiku.app.controller.SpeechRuntimes
import com.kiku.core.SlotStatus
import com.kiku.ml.diarize.LiteRtDiarization
import com.kiku.ml.diarize.LiteRtWeSpeaker
import com.kiku.pipeline.speaker.SpeakerIdentifier
import com.kiku.ml.speech.SileroVad
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.asr.AsrSlot
import com.kiku.pipeline.asr.FloatArrayAudioSource
import com.kiku.pipeline.asr.VadSegmenter
import com.kiku.pipeline.model.ModelPackLease
import kotlinx.coroutines.CancellationException
import java.io.File

/**
 * Speech-family probes. Without a supplied real WAV they only construct and prepare the production runtime, so
 * the honest result is [ModelRuntimeHealth.LOADED_ONLY]. Silence is never fed to ASR, VAD or diarization and
 * never claimed as inference evidence.
 */
internal fun openAsrProbe(lease: ModelPackLease, speechFixture: File?): ModelRuntimeProbe =
    try {
        AsrRuntimeProbe(SpeechRuntimes.native(lease), speechFixture)
    } catch (error: Exception) {
        throw ModelRuntimeProbeException(ModelRuntimeCheckPhase.LOAD, "ASR_OPEN_FAILED", error::class.simpleName)
    }

internal fun openVadProbe(lease: ModelPackLease, speechFixture: File?): ModelRuntimeProbe =
    try {
        VadRuntimeProbe(SileroVad.fromPack(lease.files, lease.pack.displayName), speechFixture)
    } catch (error: Exception) {
        throw ModelRuntimeProbeException(ModelRuntimeCheckPhase.LOAD, "VAD_OPEN_FAILED", error::class.simpleName)
    }

internal fun openDiarizationProbe(lease: ModelPackLease, speechFixture: File?): ModelRuntimeProbe {
    val pyannote = lease.files.entries
        .firstOrNull { it.key.contains("pyannote") && it.key.endsWith(".tflite") }
        ?.value
    val weSpeaker = lease.files.entries
        .firstOrNull { it.key.contains("wespeaker") && it.key.endsWith(".tflite") }
        ?.value
    if (pyannote == null || weSpeaker == null) {
        throw ModelRuntimeProbeException(ModelRuntimeCheckPhase.LOAD, "DIARIZATION_ARTIFACT_MISSING")
    }
    return try {
        DiarizationRuntimeProbe(
            LiteRtDiarization(pyannote, weSpeaker, displayName = lease.pack.displayName),
            speechFixture
        )
    } catch (error: Exception) {
        throw ModelRuntimeProbeException(
            ModelRuntimeCheckPhase.LOAD, "DIARIZATION_OPEN_FAILED", error::class.simpleName
        )
    }
}

internal fun openSpeakerProbe(lease: ModelPackLease, speechFixture: File?): ModelRuntimeProbe {
    val artifact = lease.pack.artifacts.singleOrNull() ?: missing("SPEAKER_ARTIFACT_AMBIGUOUS")
    val file = lease.files[artifact.name] ?: missing("SPEAKER_ARTIFACT_MISSING")
    return try {
        SpeakerRuntimeProbe(
            LiteRtWeSpeaker(file, artifact.deliverable.id, displayName = lease.pack.displayName),
            speechFixture
        )
    } catch (error: Exception) {
        throw ModelRuntimeProbeException(
            ModelRuntimeCheckPhase.LOAD, "SPEAKER_OPEN_FAILED", error::class.simpleName
        )
    }
}

/**
 * The FUTO speaker head is optional (`-Pkiku.futo=true`); in a default build the class is absent and the checker
 * says so instead of pretending the pack can be used. The adapter needs no Context, so it is reached by
 * reflection with its model directory.
 */
@Suppress("SwallowedException") // the probe reports a stable code; the exception text is never surfaced
internal fun openOnnxSpeakerProbe(lease: ModelPackLease, speechFixture: File?): ModelRuntimeProbe {
    if (lease.pack.runtime == com.kiku.pipeline.model.ModelRuntime.SHERPA_SPEAKER_EMBEDDING) {
        val artifact = lease.pack.artifacts.single()
        val model = com.kiku.ml.diarize.SherpaCampPlus(lease.files.getValue(artifact.name), artifact.deliverable.id)
        return GenericSpeakerProbe(model, speechFixture)
    }
    val directory = lease.files.values.firstOrNull()?.parentFile ?: missing("SPEAKER_ARTIFACT_MISSING")
    val type = try {
        Class.forName("com.kiku.ml.futo.FutoSpeakerEmbedder")
    } catch (error: ClassNotFoundException) {
        throw ModelRuntimeProbeException(
            ModelRuntimeCheckPhase.CONFIG, "ONNX_RUNTIME_NOT_IN_BUILD", "futo-sv"
        )
    }
    val modelId = lease.pack.artifacts.firstOrNull()?.deliverable?.id ?: lease.pack.id
    val identifier = try {
        type.getConstructor(File::class.java, String::class.java)
            .newInstance(directory, modelId) as SpeakerIdentifier
    } catch (error: Exception) {
        throw ModelRuntimeProbeException(
            ModelRuntimeCheckPhase.LOAD, "SPEAKER_OPEN_FAILED", error::class.simpleName
        )
    }
    return GenericSpeakerProbe(identifier, speechFixture)
}

@Suppress("SwallowedException") // the probe reports a stable code
internal fun openOnnxAsrProbe(lease: ModelPackLease, speechFixture: File?): ModelRuntimeProbe {
    val directory = lease.files.values.firstOrNull()?.parentFile ?: missing("ASR_ARTIFACT_MISSING")
    val type = try {
        Class.forName("com.kiku.ml.futo.FutoStreamingAsr")
    } catch (error: ClassNotFoundException) {
        throw ModelRuntimeProbeException(
            ModelRuntimeCheckPhase.CONFIG, "ONNX_RUNTIME_NOT_IN_BUILD", "futo-asr"
        )
    }
    val slot = try {
        type.getConstructor(File::class.java, String::class.java)
            .newInstance(directory, lease.pack.displayName) as AsrSlot
    } catch (error: Exception) {
        throw ModelRuntimeProbeException(
            ModelRuntimeCheckPhase.LOAD, "ASR_OPEN_FAILED", error::class.simpleName
        )
    }
    return AsrRuntimeProbe(slot, speechFixture)
}

private class GenericSpeakerProbe(
    private val speaker: SpeakerIdentifier,
    private val fixture: File?
) : ModelRuntimeProbe {
    override suspend fun run(): ModelRuntimeProbeResult {
        load({ SlotStatus.Ready }, "SPEAKER_LOAD_FAILED") { speaker.prepare({}, {}) }
        if (fixture == null) return ModelRuntimeProbeResult.LoadedOnly
        val samples = fixtureSamples(fixture)
        val vector = inference("SPEAKER_INFERENCE_FAILED") { speaker.embed(samples) }
        return ModelRuntimeProbeResult.SpeakerEmbedded(vector)
    }

    override fun close() = speaker.close()
}

private class AsrRuntimeProbe(private val slot: AsrSlot, private val fixture: File?) : ModelRuntimeProbe {
    override suspend fun run(): ModelRuntimeProbeResult {
        load({ slot.status() }, "ASR_LOAD_FAILED") { slot.prepare({}, {}) }
        if (fixture == null) return ModelRuntimeProbeResult.LoadedOnly
        val samples = fixtureSamples(fixture)
        val text = inference("ASR_INFERENCE_FAILED") {
            slot.transcribe(samples, null, AsrOptions.FOR_MEETING)
        }
        return ModelRuntimeProbeResult.SpeechTranscribed(text.length)
    }

    override fun close() = slot.close()
}

private class VadRuntimeProbe(private val vad: SileroVad, private val fixture: File?) : ModelRuntimeProbe {
    override suspend fun run(): ModelRuntimeProbeResult {
        load({ vad.status() }, "VAD_LOAD_FAILED") { vad.prepare({}, {}) }
        if (fixture == null) return ModelRuntimeProbeResult.LoadedOnly
        val samples = fixtureSamples(fixture)
        var speech = 0
        var total = 0
        var offset = 0
        while (offset + VadSegmenter.CHUNK_SAMPLES <= samples.size) {
            val chunk = samples.copyOfRange(offset, offset + VadSegmenter.CHUNK_SAMPLES)
            if (inference("VAD_INFERENCE_FAILED") { vad.isSpeech(chunk) }) speech++
            total++
            offset += VadSegmenter.CHUNK_SAMPLES
        }
        return ModelRuntimeProbeResult.VadDetected(speech, total)
    }

    override fun close() = vad.close()
}

private class DiarizationRuntimeProbe(
    private val diarizer: LiteRtDiarization,
    private val fixture: File?
) : ModelRuntimeProbe {
    override suspend fun run(): ModelRuntimeProbeResult {
        load({ diarizer.status() }, "DIARIZATION_LOAD_FAILED") { diarizer.prepare({}, {}) }
        if (fixture == null) return ModelRuntimeProbeResult.LoadedOnly
        val samples = fixtureSamples(fixture)
        val spans = inference("DIARIZATION_INFERENCE_FAILED") {
            diarizer.labelSource(FloatArrayAudioSource(samples), emptyList())
        }
        return ModelRuntimeProbeResult.DiarizationLabelled(spans.size)
    }

    override fun close() = diarizer.close()
}

private class SpeakerRuntimeProbe(
    private val speaker: LiteRtWeSpeaker,
    private val fixture: File?
) : ModelRuntimeProbe {
    override suspend fun run(): ModelRuntimeProbeResult {
        load({ speaker.status() }, "SPEAKER_LOAD_FAILED") { speaker.prepare({}, {}) }
        if (fixture == null) return ModelRuntimeProbeResult.LoadedOnly
        val samples = fixtureSamples(fixture)
        val vector = inference("SPEAKER_INFERENCE_FAILED") { speaker.embed(samples) }
        return ModelRuntimeProbeResult.SpeakerEmbedded(vector)
    }

    override fun close() = speaker.close()
}

private suspend fun load(
    status: () -> SlotStatus,
    fallbackCode: String,
    block: suspend () -> Unit
) {
    try {
        block()
    } catch (error: Exception) {
        error.rethrowBoundary()
        val code = (status() as? SlotStatus.Error)?.code ?: fallbackCode
        throw ModelRuntimeProbeException(ModelRuntimeCheckPhase.LOAD, code, error::class.simpleName)
    }
}

private suspend fun <T> inference(code: String, block: suspend () -> T): T =
    try {
        block()
    } catch (error: Exception) {
        error.rethrowBoundary()
        throw ModelRuntimeProbeException(ModelRuntimeCheckPhase.INFERENCE, code, error::class.simpleName)
    }

private fun missing(code: String): Nothing =
    throw ModelRuntimeProbeException(ModelRuntimeCheckPhase.LOAD, code)

private fun Throwable.rethrowBoundary() {
    if (this is CancellationException) throw this
    if (this is ModelRuntimeProbeException) throw this
}

private fun fixtureSamples(fixture: File): FloatArray =
    try {
        PcmWav.read(fixture).samples
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        throw ModelRuntimeProbeException(
            ModelRuntimeCheckPhase.INFERENCE, "SPEECH_FIXTURE_INVALID", error::class.simpleName
        )
    }
