package com.kiku.app.audio

import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.asr.FloatArrayAudioSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

class RoomSpeechTest {
    private val room = fixture(1, 0.004f)
    private val playback = fixture(2, 0.2f)

    @Test
    fun `quiet room voice survives delayed inverted playback and reflections at original samples`() {
        for (delay in listOf(0, 1281, 3200)) {
            val mic = microphone(delay)
            val recovered = clean(mic, playback).read(0, mic.size)
            assertTrue("delay $delay: room buried", similarity(room, recovered) > 0.85)
            assertTrue("delay $delay: voice not raised", dot(room, recovered) > 1.5 * dot(room, room))
            assertTrue(recovered.all { abs(it) <= 1f })
        }
    }

    @Test
    fun `loud colored playback alone is attenuated rather than gaining its own residual`() {
        val phone = playback.copyOf()
        for (i in 1 until phone.size) phone[i] = 0.97f * phone[i - 1] + 0.12f * phone[i]
        val mic = FloatArray(phone.size) { i ->
            0.36f * phone.getOrElse(i - 1280) { 0f } - 0.16f * phone.getOrElse(i - 1317) { 0f }
        }
        val residual = clean(mic, phone).read(0, mic.size)
        assertTrue("less than 24 dB attenuation", dot(residual, residual) < 0.004 * dot(mic, mic))
    }

    @Test
    fun `unvarying reference cannot identify a room response or erase genuine speech`() {
        val mic = FloatArray(room.size) { room[it] + 0.01f }
        assertArrayEquals(mic, clean(mic, FloatArray(room.size) { 0.5f }).read(0, mic.size), 0f)
    }

    @Test
    fun `missing silent unrelated or out of range playback passes through without raising the noise floor`() {
        val tooLate = microphone(4800)
        for (reference in listOf(FloatArray(0), FloatArray(room.size), fixture(4, 0.1f), playback)) {
            assertArrayEquals(tooLate, clean(tooLate, reference).read(0, tooLate.size), 0f)
        }
    }

    @Test
    fun `a noisy mic does not acquire inverted speech when the loudspeaker cuts out mid frame`() {
        val mic = microphone(1280)
        val headset = 14_400 until 34_560
        for (i in headset) mic[i] = room[i]
        val recovered = clean(mic, playback).read(0, mic.size)
        val voice = room.sliceArray(headset)
        val played = recovered.sliceArray(headset)
        assertTrue("injected playback into room speech", similarity(voice, played) > 0.95)
        val stable = 0 until 6_400
        assertTrue(similarity(room.sliceArray(stable), recovered.sliceArray(stable)) > 0.85)
    }

    @Test
    fun `mic below the noise floor needs no reference tape reads`() {
        val quiet = FloatArray(room.size) { room[it] * 0.01f }
        val reference = object : AudioSource by FloatArrayAudioSource(playback) {
            override fun read(startSample: Long, count: Int): FloatArray = error("unneeded playback read")
        }
        val speech = RoomSpeech(FloatArrayAudioSource(quiet), reference)
        assertArrayEquals(quiet, speech.read(0, quiet.size), 0f)
    }

    @Test
    fun `a muted interval with quantization noise cannot receive the opposite of playback`() {
        val mic = microphone(1280)
        val quiet = 14_000 until 35_000
        for (i in quiet) mic[i] = if (i % 2 == 0) 1f / 32768 else -1f / 32768
        val recovered = clean(mic, playback).read(0, mic.size)
        assertTrue(quiet.all { abs(recovered[it]) <= 2f / 32768 })
    }

    @Test
    fun `recovery never creates sound in a muted microphone or changes speech after playback ends`() {
        val mic = microphone(1111)
        mic.fill(0f, 15_000, 34_000)
        room.copyInto(mic, 39_000, 39_000)
        val recovered = clean(mic, playback.copyOf(37_000)).read(0, mic.size)
        assertTrue(recovered.sliceArray(15_000 until 34_000).all { it == 0f })
        assertArrayEquals(room.copyOfRange(52_000, room.size), recovered.copyOfRange(52_000, room.size), 0f)
    }

    @Test
    fun `random reads and uneven partitions agree exactly through the short tail with bounded source reads`() {
        val mic = microphone(959)
        val copy = RoomSpeech(bounded(mic), bounded(playback))
        assertEquals(mic.size.toLong(), copy.sampleCount)
        val full = copy.read(0, mic.size + 200)
        assertEquals(mic.size, full.size)
        for (start in mic.indices step 4289) {
            val end = minOf(start + 4289, mic.size)
            assertArrayEquals(full.copyOfRange(start, end), copy.read(start.toLong(), 4289), 0f)
        }
        assertEquals(0, copy.read(copy.sampleCount, 3).size)
    }

    @Test
    fun `a growing microphone renders complete hops once and flushes the last partial hop`() {
        val mic = microphone(959)
        val expected = clean(mic, playback).read(0, mic.size)
        var available = 0L
        val reads = mutableSetOf<Long>()
        val growing = object : AudioSource {
            override val sampleCount get() = available
            override fun read(startSample: Long, count: Int): FloatArray {
                assertTrue("repeated frame at $startSample", reads.add(startSample))
                assertTrue(startSample + count <= available)
                return FloatArrayAudioSource(mic).read(startSample, count)
            }
        }
        val speech = RoomSpeech(growing, FloatArrayAudioSource(playback))
        var at = 0
        while (at + 12_800 <= mic.size) {
            available = at + 12_800L
            assertArrayEquals(expected.copyOfRange(at, at + 6400), speech.read(at.toLong(), 6400), 0f)
            at += 6400
        }
        available = mic.size.toLong()
        assertArrayEquals(expected.copyOfRange(at, mic.size), speech.read(at.toLong(), mic.size), 0f)
    }

    @Test
    fun `a long read can be cancelled before processing all its frames`() {
        var checks = 0
        val copy = RoomSpeech(FloatArrayAudioSource(microphone(800)), FloatArrayAudioSource(playback)) {
            if (++checks == 3) throw CancellationException()
        }
        assertThrows(CancellationException::class.java) { copy.read(0, room.size) }
    }

    private fun clean(mic: FloatArray, remote: FloatArray) =
        RoomSpeech(FloatArrayAudioSource(mic), FloatArrayAudioSource(remote))

    private fun bounded(pcm: FloatArray) = object : AudioSource by FloatArrayAudioSource(pcm) {
        override fun read(startSample: Long, count: Int): FloatArray {
            assertTrue(startSample >= 0 && count in 1..16_384)
            return FloatArrayAudioSource(pcm).read(startSample, count)
        }
    }

    private fun microphone(delay: Int) = FloatArray(room.size) { i ->
        room[i] - 0.35f * playback.getOrElse(i - delay) { 0f } +
            0.11f * playback.getOrElse(i - delay - if (delay == 3200) -97 else 97) { 0f }
    }

    private fun fixture(seed: Int, level: Float): FloatArray {
        val random = Random(seed)
        var previous = 0f
        return FloatArray(64_179) {
            previous = 0.6f * previous + level * (random.nextFloat() - 0.5f)
            previous
        }
    }

    private fun similarity(x: FloatArray, y: FloatArray) = dot(x, y) / sqrt(dot(x, x) * dot(y, y))

    private fun dot(x: FloatArray, y: FloatArray) = x.indices.sumOf { x[it].toDouble() * y[it] }
}
