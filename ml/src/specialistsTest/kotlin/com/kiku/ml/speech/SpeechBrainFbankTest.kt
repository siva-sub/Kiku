package com.kiku.ml.speech

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechBrainFbankTest {
    @Test
    fun `periodic 400 point Hamming with zero centered edges matches the SpeechBrain filterbank`() {
        // Independent NumPy 2.5.5 reference: rfft(pad(pcm, 200)[start:start+400] * hamming(401)[:-1]),
        // power times SpeechBrain v1.0.3 Filterbank triangular weights, then 10 log10 (no sentence CMN).
        val features = SpeechBrainFbank.compute(broadband())
        assertEquals(4 * 60, features.size)
        assertEquals(6.621685f, features.first(), 0.002f)
        assertEquals(-14.884948f, features[3 * 60 + 4], 0.002f)
        assertEquals(16.705168f, features.last(), 0.002f)
        val expected = floatArrayOf(
            -9.040835f, -1.615342f, 0.419550f, -6.733310f, 9.037611f, 8.741566f,
            13.215365f, 17.559137f, 14.942308f, 10.582551f, 12.770624f, 10.618428f,
            10.768741f, 7.289874f, 11.341911f, 11.006580f, 14.220838f, 19.295704f,
            18.669054f, 15.775996f, 8.336968f, 14.299233f, 18.584419f, 20.233471f,
            13.731609f, 13.384192f, 15.490134f, 15.345617f, 14.260538f, 18.211317f,
            16.045797f, 13.687908f, 10.815583f, 18.113743f, 16.809166f, 17.385475f,
            13.583530f, 16.255926f, 18.792778f, 14.736170f, 13.112973f, 17.007263f,
            18.130594f, 13.355483f, 16.225079f, 16.464655f, 17.402731f, 19.645998f,
            19.760002f, 16.508827f, 14.630508f, 14.223167f, 13.955738f, 14.390793f,
            21.029829f, 19.273127f, 16.523705f, 17.735071f, 18.852104f, 20.125727f
        )
        assertArrayEquals(expected, features.copyOfRange(120, 180), 0.002f)
    }

    @Test
    fun `quiet frames are floored relative to the loudest band anywhere in the input`() {
        val pcm = broadband()
        for (i in 0 until 240) pcm[i] *= 1e-8f
        val features = SpeechBrainFbank.compute(pcm)
        assertEquals(20.625671f, features.max(), 0.002f)
        assertTrue(features.take(60).all { it == features.max() - 80f })
    }

    @Test
    fun `uniformly faint nonzero input uses the absolute power floor`() {
        val pcm = broadband()
        for (i in pcm.indices) pcm[i] *= 1e-8f
        assertArrayEquals(FloatArray(4 * 60) { -100f }, SpeechBrainFbank.compute(pcm), 0f)
    }

    private fun broadband(): FloatArray {
        var state = 143
        return FloatArray(480) {
            state = 1_664_525 * state + 1_013_904_223
            ((state ushr 16) - 32_768) / 65_536f
        }
    }
}
