package com.kiku.app.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EnvironmentStreamTest {
    @Test fun preservesTimingSpeechAndLastSampleAcrossUnevenChunks() {
        val source = ShortArray(4097) { ((it * 137) % 26000 - 13000).toShort() }
        val stream = EnvironmentStream()
        val output = mutableListOf<Short>()
        var delayed = FloatArray(640)
        for (chunk in source.toList().chunked(431)) {
            val raw = chunk.toShortArray()
            stream.enqueue(raw)
            delayed += FloatArray(raw.size) { raw[it] / 32768f }
            val n = delayed.size / 320 * 320 - 320
            output += stream.accept(delayed.copyOfRange(0, n)).toList()
            delayed = delayed.copyOfRange(n, delayed.size)
        }
        output += stream.accept(delayed + FloatArray(640)).toList()
        assertArrayEquals(source, output.toShortArray())
        assertTrue(stream.complete)
    }

    @Test fun protectsQuietVoicesIfTheModelTriesToMuteThem() {
        val stream = EnvironmentStream()
        val input = shortArrayOf(1024, -1024, 220, -220)
        stream.enqueue(input)
        val out = stream.accept(FloatArray(640 + input.size))
        assertTrue(out.indices.all { kotlin.math.abs(out[it].toInt()) >= kotlin.math.abs(input[it].toInt()) / 2 })
    }
}
