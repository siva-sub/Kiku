package com.kiku.app.recognition

import com.kiku.pipeline.asr.AsrOptions

/**
 * The subset of `RecognizerIntent`/`RecognitionService` extras Kiku understands. The strings mirror the platform
 * constants exactly (the instrumentation probe asserts discovery, and the unit test asserts the mirror), because
 * a typo here is a silently ignored option rather than a compile error.
 */
object RecognitionKeys {
    const val LANGUAGE = "android.speech.extra.LANGUAGE"
    const val LANGUAGE_MODEL = "android.speech.extra.LANGUAGE_MODEL"
    const val MASK_OFFENSIVE_WORDS = "android.speech.extra.MASK_OFFENSIVE_WORDS"
    const val BIASING_STRINGS = "android.speech.extra.BIASING_STRINGS"
    const val REQUEST_WORD_TIMING = "android.speech.extra.REQUEST_WORD_TIMING"
    const val REQUEST_WORD_CONFIDENCE = "android.speech.extra.REQUEST_WORD_CONFIDENCE"
    const val SEGMENTED_SESSION = "android.speech.extra.SEGMENTED_SESSION"
    const val PARTIAL_RESULTS = "android.speech.extra.PARTIAL_RESULTS"
    const val PREFER_OFFLINE = "android.speech.extra.PREFER_OFFLINE"
    const val AUDIO_SOURCE = "android.speech.extra.AUDIO_SOURCE"
    const val AUDIO_SOURCE_CHANNEL_COUNT = "android.speech.extra.AUDIO_SOURCE_CHANNEL_COUNT"
    const val AUDIO_SOURCE_ENCODING = "android.speech.extra.AUDIO_SOURCE_ENCODING"
    const val AUDIO_SOURCE_SAMPLING_RATE = "android.speech.extra.AUDIO_SOURCE_SAMPLING_RATE"
    const val RESULTS_RECOGNITION = "results_recognition"
    const val CONFIDENCE_SCORES = "confidence_scores"
}

/** PCM16, the only external encoding Kiku accepts; other encodings are refused with an error, not guessed. */
const val PCM_16BIT = 2

data class RecognitionOptions(
    val language: String? = null,
    val maskOffensiveWords: Boolean = true,
    val biasingStrings: List<String> = emptyList(),
    val wordTiming: Boolean = false,
    val wordConfidence: Boolean = false,
    val segmentedSession: Boolean = false,
    val partialResults: Boolean = false,
    val preferOffline: Boolean = false,
    val hasAudioSource: Boolean = false,
    val audioChannelCount: Int = 1,
    val audioEncoding: Int = PCM_16BIT,
    val audioSamplingRate: Int = 16_000
)

object RecognitionProtocol {

    fun optionsFrom(extras: Map<String, Any?>): RecognitionOptions = RecognitionOptions(
        language = extras[RecognitionKeys.LANGUAGE] as? String,
        // The platform defaults this to true; a meeting transcript sets false, and Kiku's own caller does too.
        maskOffensiveWords = extras[RecognitionKeys.MASK_OFFENSIVE_WORDS] as? Boolean ?: true,
        biasingStrings = (extras[RecognitionKeys.BIASING_STRINGS] as? List<*>)
            .orEmpty()
            .filterIsInstance<String>(),
        wordTiming = extras[RecognitionKeys.REQUEST_WORD_TIMING] as? Boolean ?: false,
        wordConfidence = extras[RecognitionKeys.REQUEST_WORD_CONFIDENCE] as? Boolean ?: false,
        segmentedSession = extras[RecognitionKeys.SEGMENTED_SESSION] as? Boolean ?: false,
        partialResults = extras[RecognitionKeys.PARTIAL_RESULTS] as? Boolean ?: false,
        preferOffline = extras[RecognitionKeys.PREFER_OFFLINE] as? Boolean ?: false,
        hasAudioSource = extras.containsKey(RecognitionKeys.AUDIO_SOURCE),
        audioChannelCount = (extras[RecognitionKeys.AUDIO_SOURCE_CHANNEL_COUNT] as? Number)?.toInt() ?: 1,
        audioEncoding = (extras[RecognitionKeys.AUDIO_SOURCE_ENCODING] as? Number)?.toInt() ?: PCM_16BIT,
        audioSamplingRate = (extras[RecognitionKeys.AUDIO_SOURCE_SAMPLING_RATE] as? Number)?.toInt() ?: 16_000
    )

    fun asrOptions(options: RecognitionOptions): AsrOptions = AsrOptions(
        biasingStrings = options.biasingStrings,
        wordTiming = options.wordTiming,
        wordConfidence = options.wordConfidence,
        language = options.language,
        maskOffensiveWords = options.maskOffensiveWords
    )

    fun resultsFrom(result: Map<String, Any?>): List<String> {
        val raw = result[RecognitionKeys.RESULTS_RECOGNITION] ?: return emptyList()
        return when (raw) {
            is List<*> -> raw.filterIsInstance<String>()
            is Array<*> -> raw.filterIsInstance<String>()
            is String -> listOf(raw)
            else -> emptyList()
        }
    }

    fun firstResult(result: Map<String, Any?>): String = resultsFrom(result).firstOrNull().orEmpty()
}
