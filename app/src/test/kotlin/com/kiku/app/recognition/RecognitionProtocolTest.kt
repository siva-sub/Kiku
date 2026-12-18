package com.kiku.app.recognition

import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The platform extras are strings; a typo compiles and silently ignores a caller's request. These tests pin the
 * mirror to the platform constants and pin the two defaults a meeting depends on (profanity unmasked, no
 * segmented session invented).
 */
class RecognitionProtocolTest {

    @Test
    fun `every key mirrors the platform constant exactly`() {
        assertEquals(RecognizerIntent.EXTRA_LANGUAGE, RecognitionKeys.LANGUAGE)
        assertEquals(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognitionKeys.LANGUAGE_MODEL)
        assertEquals(RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS, RecognitionKeys.MASK_OFFENSIVE_WORDS)
        assertEquals(RecognizerIntent.EXTRA_BIASING_STRINGS, RecognitionKeys.BIASING_STRINGS)
        assertEquals(RecognizerIntent.EXTRA_REQUEST_WORD_TIMING, RecognitionKeys.REQUEST_WORD_TIMING)
        assertEquals(RecognizerIntent.EXTRA_REQUEST_WORD_CONFIDENCE, RecognitionKeys.REQUEST_WORD_CONFIDENCE)
        assertEquals(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognitionKeys.SEGMENTED_SESSION)
        assertEquals(RecognizerIntent.EXTRA_PARTIAL_RESULTS, RecognitionKeys.PARTIAL_RESULTS)
        assertEquals(RecognizerIntent.EXTRA_PREFER_OFFLINE, RecognitionKeys.PREFER_OFFLINE)
        assertEquals(RecognizerIntent.EXTRA_AUDIO_SOURCE, RecognitionKeys.AUDIO_SOURCE)
        assertEquals(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, RecognitionKeys.AUDIO_SOURCE_CHANNEL_COUNT)
        assertEquals(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, RecognitionKeys.AUDIO_SOURCE_ENCODING)
        assertEquals(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RecognitionKeys.AUDIO_SOURCE_SAMPLING_RATE)
        assertEquals(SpeechRecognizer.RESULTS_RECOGNITION, RecognitionKeys.RESULTS_RECOGNITION)
    }

    @Test
    fun `an absent mask extra defaults to the platform value true`() {
        val options = RecognitionProtocol.optionsFrom(emptyMap())
        assertTrue(options.maskOffensiveWords)
    }

    @Test
    fun `a meeting caller can turn the profanity mask off and it is not overwritten`() {
        val options = RecognitionProtocol.optionsFrom(
            mapOf(
                RecognitionKeys.MASK_OFFENSIVE_WORDS to false,
                RecognitionKeys.LANGUAGE to "en-GB",
                RecognitionKeys.BIASING_STRINGS to arrayListOf("Ana", "Acme"),
                RecognitionKeys.SEGMENTED_SESSION to true,
                RecognitionKeys.PARTIAL_RESULTS to true
            )
        )
        assertFalse(options.maskOffensiveWords)
        assertEquals("en-GB", options.language)
        assertEquals(listOf("Ana", "Acme"), options.biasingStrings)
        assertTrue(options.segmentedSession)
        assertTrue(options.partialResults)
    }

    @Test
    fun `external pcm format is read from the caller and defaults to mono sixteen kilohertz`() {
        val options = RecognitionProtocol.optionsFrom(
            mapOf(
                RecognitionKeys.AUDIO_SOURCE to Any(),
                RecognitionKeys.AUDIO_SOURCE_CHANNEL_COUNT to 2,
                RecognitionKeys.AUDIO_SOURCE_SAMPLING_RATE to 48_000,
                RecognitionKeys.AUDIO_SOURCE_ENCODING to 2
            )
        )
        assertTrue(options.hasAudioSource)
        assertEquals(2, options.audioChannelCount)
        assertEquals(48_000, options.audioSamplingRate)
        assertEquals(PCM_16BIT, options.audioEncoding)

        val defaults = RecognitionProtocol.optionsFrom(mapOf(RecognitionKeys.AUDIO_SOURCE to Any()))
        assertEquals(1, defaults.audioChannelCount)
        assertEquals(16_000, defaults.audioSamplingRate)
        assertEquals(PCM_16BIT, defaults.audioEncoding)
    }

    @Test
    fun `options map to the shared asr port without losing the caller's masks`() {
        val options = RecognitionOptions(
            biasingStrings = listOf("Ben"),
            wordTiming = true,
            wordConfidence = true,
            language = "de-DE",
            maskOffensiveWords = false
        )
        val asr = RecognitionProtocol.asrOptions(options)
        assertEquals(listOf("Ben"), asr.biasingStrings)
        assertTrue(asr.wordTiming)
        assertTrue(asr.wordConfidence)
        assertEquals("de-DE", asr.language)
        assertFalse(asr.maskOffensiveWords)
    }

    @Test
    fun `results are read from the platform bundle shape`() {
        assertEquals(
            listOf("hello", "hello there"),
            RecognitionProtocol.resultsFrom(mapOf(RecognitionKeys.RESULTS_RECOGNITION to arrayListOf("hello", "hello there")))
        )
        assertEquals(
            listOf("array form"),
            RecognitionProtocol.resultsFrom(mapOf(RecognitionKeys.RESULTS_RECOGNITION to arrayOf("array form")))
        )
        assertEquals(
            listOf("single"),
            RecognitionProtocol.resultsFrom(mapOf(RecognitionKeys.RESULTS_RECOGNITION to "single"))
        )
        assertEquals("", RecognitionProtocol.firstResult(emptyMap()))
    }
}
