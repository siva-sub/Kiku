package com.kiku.ml.diarize

import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import org.tensorflow.lite.InterpreterApi
import java.io.File

/**
 * A small LiteRT model with float32 inputs and outputs, used by the pyannote segmentation graph.
 *
 * Shapes are read from the `.tflite` itself before the compiled model is created, so callers pass flat arrays
 * whose sizes are checked against the model's declared layout instead of guessing. One instance owns one
 * compiled graph; calls are synchronous and run on the offline worker.
 */
internal class LiteRtTensorRunner(
    private val model: File,
    private val accelerator: Accelerator,
    private val numThreads: Int,
    environment: Environment?,
) {
    private var environment: Environment? = environment
    private var ownsEnvironment = false
    private var compiled: CompiledModel? = null

    var inputShapes: List<IntArray> = emptyList()
        private set
    var outputShapes: List<IntArray> = emptyList()
        private set

    fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        require(model.isFile) { "LiteRT model missing: ${model.absolutePath}" }
        if (accelerator == Accelerator.NPU && environment == null) {
            error("NPU requires a LiteRT Environment created with the vendor dispatch libraries")
        }
        onStatus("Loading ${model.name}")
        val options = InterpreterApi.Options().setNumThreads(1)
        InterpreterApi.create(model, options).use { interpreter ->
            inputShapes = (0 until interpreter.inputTensorCount).map { interpreter.getInputTensor(it).shape() }
            outputShapes = (0 until interpreter.outputTensorCount).map { interpreter.getOutputTensor(it).shape() }
        }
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
        onProgress(1.0)
    }

    fun run(inputs: List<FloatArray>): List<FloatArray> {
        val active = compiled ?: error("LiteRT model ${model.name} is not prepared")
        require(inputs.size == inputShapes.size) {
            "${model.name} expects ${inputShapes.size} inputs, got ${inputs.size}"
        }
        inputs.forEachIndexed { index, values ->
            require(values.size == inputShapes[index].elementCount()) {
                "${model.name} input $index expects ${inputShapes[index].elementCount()} floats, got ${values.size}"
            }
        }
        val buffers = active.createInputBuffers()
        val outputs = mutableListOf<TensorBuffer>()
        return try {
            require(buffers.size == inputs.size) {
                "${model.name} declares ${inputShapes.size} inputs but created ${buffers.size} buffers"
            }
            buffers.forEachIndexed { index, buffer -> buffer.writeFloat(inputs[index]) }
            val produced = active.run(buffers)
            outputs += produced
            require(produced.size == outputShapes.size) {
                "${model.name} expects ${outputShapes.size} outputs, got ${produced.size}"
            }
            produced.mapIndexed { index, buffer ->
                val values = buffer.readFloat()
                val expected = outputShapes[index].elementCount()
                require(values.size == expected) {
                    "${model.name} output $index expects $expected floats, got ${values.size}"
                }
                values
            }
        } finally {
            buffers.forEach { it.close() }
            outputs.forEach { it.close() }
        }
    }

    fun close() {
        compiled?.close()
        compiled = null
        if (ownsEnvironment) environment?.close()
        environment = null
        ownsEnvironment = false
    }

    private fun IntArray.elementCount(): Int = fold(1) { total, dimension -> total * dimension }
}
