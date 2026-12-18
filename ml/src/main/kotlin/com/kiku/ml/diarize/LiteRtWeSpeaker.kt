package com.kiku.ml.diarize

import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import com.kiku.core.SlotStatus
import com.kiku.core.SpeakerId
import com.kiku.core.Voiceprint
import com.kiku.pipeline.diarize.KaldiFbank
import com.kiku.pipeline.speaker.Identification
import com.kiku.pipeline.speaker.KnownSpeaker
import com.kiku.pipeline.speaker.SpeakerCluster
import com.kiku.pipeline.speaker.SpeakerIdentifier
import com.kiku.pipeline.speaker.SpeakerMatching
import org.tensorflow.lite.InterpreterApi
import java.io.File
import kotlin.math.sqrt

/**
 * LiteRT WeSpeaker ResNet34 speaker embeddings (ADR-0006/0021), the `SPEAKER_EMBEDDING` half of the
 * diarization/identification stack.
 *
 * The model contract is read from the `.tflite` itself: the input tensor's dimensions decide whether features
 * are `[1, T, 80]` or `[1, 80, T]`, and a fixed time axis is cropped or zero-padded only to the length the
 * model declares. Features are real Kaldi fbank frames ([KaldiFbank]); a model that returns a zero vector is a
 * failure, never a substitute embedding.
 *
 * This adapter is unvalidated until the instrumented inference test runs with externally provisioned
 * `wespeaker_resnet34` weights. The pyannote segmentation `.tflite` is a separate blocked artefact: its exact
 * window and powerset layout are not evidenced in this repository, so [SherpaOfflineDiarization] remains the
 * working end-to-end diarizer rather than pretending a guessed power-set decoder is validated.
 *
 * Inference runs on the caller's single final-pass worker. Not thread-safe.
 */
class LiteRtWeSpeaker(
    private val model: File,
    override val modelId: String = "wespeaker-resnet34-fp16",
    val displayName: String = "LiteRT WeSpeaker ResNet34",
    private val accelerator: Accelerator = Accelerator.CPU,
    private val numThreads: Int = 2,
    private var environment: Environment? = null,
) : SpeakerIdentifier {

    @Volatile
    private var compiled: CompiledModel? = null

    @Volatile
    private var layout: InputLayout? = null

    @Volatile
    private var ownsEnvironment = false

    @Volatile
    private var state: SlotStatus = if (model.isFile) {
        SlotStatus.Error("WeSpeaker is present but not loaded", "SPEAKER_NOT_PREPARED")
    } else {
        SlotStatus.Error("WeSpeaker model missing: ${model.absolutePath}", "SPEAKER_MODEL_MISSING")
    }

    fun status(): SlotStatus = state

    // Native loaders throw a mix of exceptions; every failure must become a named SlotStatus.
    @Suppress("TooGenericExceptionCaught")
    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        if (!model.isFile) {
            val reason = "WeSpeaker model missing: ${model.absolutePath}"
            state = SlotStatus.Error(reason, "SPEAKER_MODEL_MISSING")
            error(reason)
        }
        if (accelerator == Accelerator.NPU && environment == null) {
            val reason = "NPU WeSpeaker requires a LiteRT Environment created with the vendor dispatch libraries"
            state = SlotStatus.Error(reason, "SPEAKER_NPU_ENVIRONMENT_MISSING")
            error(reason)
        }
        onStatus("Loading $displayName")
        try {
            val shape = readInputShape()
            layout = inputLayout(shape)
            val env = environment ?: Environment.create().also {
                environment = it
                ownsEnvironment = true
            }
            compiled = CompiledModel.create(
                model.absolutePath,
                CompiledModel.Options(accelerator).apply {
                    cpuOptions = CompiledModel.CpuOptions(numThreads = numThreads)
                },
                env
            )
            state = SlotStatus.Ready
            onProgress(1.0)
        } catch (error: Exception) {
            state = SlotStatus.Error(
                "WeSpeaker failed to load: ${error.message ?: error::class.simpleName}",
                "SPEAKER_LOAD_FAILED"
            )
            throw error
        }
    }

    override suspend fun embed(samples: FloatArray): FloatArray = embedBlocking(samples)

    /**
     * Non-suspending because the frozen [SpeakerIdentifier.enrol] contract is pure. The caller must invoke it
     * on the inference worker; it performs real model runs, not a fabricated mean of caller-supplied vectors.
     */
    override fun enrol(person: SpeakerId, segments: List<FloatArray>, modelId: String, nowMs: Long): Voiceprint {
        require(segments.isNotEmpty()) { "enrolment needs at least one segment" }
        val embeddings = segments.map { unit(embedBlocking(it)) }
        val mean = unit(FloatArray(embeddings.first().size).also { out ->
            for (embedding in embeddings) {
                for (i in out.indices) out[i] += embedding[i] / embeddings.size
            }
        })
        val spread = embeddings.map { 1.0 - SpeakerMatching.cosine(it, mean) }.average()
        return Voiceprint(
            speakerId = person,
            embedding = mean,
            spread = spread,
            segmentCount = embeddings.size,
            modelId = modelId,
            updatedAtMs = nowMs
        )
    }

    override suspend fun identify(
        clusters: List<SpeakerCluster>,
        known: List<KnownSpeaker>
    ): List<Identification> = clusters.map { SpeakerMatching.match(it, known) }

    override fun close() {
        compiled?.close()
        compiled = null
        if (ownsEnvironment) environment?.close()
        environment = null
        layout = null
        ownsEnvironment = false
        state = SlotStatus.Error("WeSpeaker is closed", "SPEAKER_CLOSED")
    }

    private fun embedBlocking(samples: FloatArray): FloatArray {
        val active = compiled ?: error("WeSpeaker is not prepared")
        val inputLayout = layout ?: error("WeSpeaker input layout is not known")
        val features = KaldiFbank.compute(samples, KaldiFbank.Window.HAMMING)
        require(features.isNotEmpty()) {
            "WeSpeaker needs at least ${KaldiFbank.FRAME_LENGTH} samples for one frame"
        }
        val values = inputLayout.flatten(features)
        val inputs = active.createInputBuffers()
        val outputs = mutableListOf<TensorBuffer>()
        return try {
            require(inputs.size == 1) { "WeSpeaker expects one input tensor, model has ${inputs.size}" }
            inputs.single().writeFloat(values)
            val produced = active.run(inputs)
            outputs += produced
            require(produced.size == 1) { "WeSpeaker expects one output tensor, model has ${produced.size}" }
            unit(produced.single().readFloat())
        } finally {
            inputs.forEach { it.close() }
            outputs.forEach { it.close() }
        }
    }

    private fun readInputShape(): IntArray {
        val options = InterpreterApi.Options().setNumThreads(1)
        InterpreterApi.create(model, options).use { interpreter ->
            require(interpreter.inputTensorCount == 1) {
                "WeSpeaker expects one input tensor, model has ${interpreter.inputTensorCount}"
            }
            return interpreter.getInputTensor(0).shape()
        }
    }

    private fun inputLayout(shape: IntArray): InputLayout {
        val featureDim = KaldiFbank.MEL_BINS
        val dims = shape.toList()
        return when {
            dims.size == 3 && dims[0] == 1 -> layoutFromAxes(dims[1], dims[2], featureDim)
            dims.size == 2 -> layoutFromAxes(dims[0], dims[1], featureDim)
            else -> error(
                "unsupported WeSpeaker input shape ${dims.joinToString(prefix = "[", postfix = "]")}"
            )
        }
    }

    private fun layoutFromAxes(first: Int, second: Int, featureDim: Int): InputLayout = when {
        second == featureDim -> InputLayout(transpose = false, fixedFrames = first.takeIf { it > 0 })
        first == featureDim -> InputLayout(transpose = true, fixedFrames = second.takeIf { it > 0 })
        else -> error(
            "WeSpeaker input has no $featureDim-bin axis (saw $first x $second)"
        )
    }

    private fun unit(vector: FloatArray): FloatArray {
        var norm = 0.0
        for (value in vector) norm += value.toDouble() * value
        norm = sqrt(norm)
        require(norm > 0.0) { "WeSpeaker returned a zero embedding; refusing to persist it" }
        return FloatArray(vector.size) { (vector[it] / norm).toFloat() }
    }

    /**
     * [transpose] false means `[T, F]` row-major; true means the model's time axis is last (`[F, T]`).
     * A positive [fixedFrames] is the model's declared time dimension and is honoured by crop or zero padding.
     */
    private data class InputLayout(val transpose: Boolean, val fixedFrames: Int?) {
        fun flatten(features: Array<FloatArray>): FloatArray {
            val frames = if (fixedFrames == null || fixedFrames == features.size) {
                features
            } else {
                val width = features.first().size
                Array(fixedFrames) { index ->
                    features.getOrNull(index) ?: FloatArray(width)
                }
            }
            val frameCount = frames.size
            val width = frames.first().size
            val out = FloatArray(frameCount * width)
            if (!transpose) {
                for (t in 0 until frameCount) {
                    for (f in 0 until width) out[t * width + f] = frames[t][f]
                }
            } else {
                for (t in 0 until frameCount) {
                    for (f in 0 until width) out[f * frameCount + t] = frames[t][f]
                }
            }
            return out
        }
    }

    companion object {
        /** Catalogue SPEAKER_EMBEDDING key from [com.kiku.pipeline.model.ModelPack.files]. */
        const val PACK_KEY = "wespeaker-resnet34.tflite"

        fun fromPack(
            files: Map<String, File>,
            modelId: String = "wespeaker-resnet34-fp16",
            displayName: String = "LiteRT WeSpeaker ResNet34",
            accelerator: Accelerator = Accelerator.CPU,
            numThreads: Int = 2,
            environment: Environment? = null
        ): LiteRtWeSpeaker = LiteRtWeSpeaker(
            model = requireNotNull(files[PACK_KEY]) { "speaker pack is missing $PACK_KEY" },
            modelId = modelId,
            displayName = displayName,
            accelerator = accelerator,
            numThreads = numThreads,
            environment = environment
        )
    }

}
