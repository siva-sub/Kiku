package com.kiku.ml.moonshine

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Runs the production Moonshine path against the runtime checker's speech fixture and returns characters. */
object MoonshineProbe {

    @JvmStatic
    fun run(modelDirectory: File, speechFixture: File?): Int {
        val wav = speechFixture ?: return 0
        require(wav.isFile) { "speech fixture is missing" }
        val samples = readWav(wav)
        val engine = MoonshineLiveAsr(modelDirectory, diarizationDirectory = null)
        return try {
            engine.prepare { }
            engine.start()
            var offset = 0
            var characters = 0
            while (offset < samples.size) {
                val until = minOf(samples.size, offset + 1_600)
                characters += engine.accept(samples.copyOfRange(offset, until)).sumOf { it.text.length }
                offset = until
            }
            characters + engine.finish().sumOf { it.text.length }
        } finally {
            engine.close()
        }
    }

    private fun readWav(file: File): FloatArray {
        val bytes = file.readBytes()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var cursor = 12
        while (cursor + 8 <= bytes.size) {
            val id = String(bytes, cursor, 4, Charsets.US_ASCII)
            val size = buffer.getInt(cursor + 4)
            if (id == "data") {
                val offset = cursor + 8
                return FloatArray(size / 2) { index -> buffer.getShort(offset + index * 2) / 32_768f }
            }
            cursor += 8 + size + (size and 1)
        }
        error("no data chunk")
    }
}
