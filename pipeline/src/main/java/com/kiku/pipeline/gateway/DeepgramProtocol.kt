package com.kiku.pipeline.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** One decoded message from Deepgram's live `/v1/listen` socket, or the pre-recorded response body. */
sealed interface DeepgramEvent {
    data class Results(
        val transcript: String,
        val isFinal: Boolean,
        val speechFinal: Boolean,
        val startSeconds: Double,
        val durationSeconds: Double,
        val speaker: Int?,
        val fromFinalize: Boolean = false,
        val turns: List<AsrTurn> = emptyList(),
    ) : DeepgramEvent

    data object Finalized : DeepgramEvent
    data class SpeechStarted(val timestampSeconds: Double) : DeepgramEvent
    data class UtteranceEnd(val lastWordEndSeconds: Double) : DeepgramEvent
    data class Failure(val description: String) : DeepgramEvent
    data object Ignored : DeepgramEvent
}

/**
 * Deepgram's wire shapes, kept pure so the socket path is tested without a server.
 *
 * Results carry one alternative; the transcript is provisional until `is_final`, and `speech_final` is the
 * endpoint. `speaker` exists only when the stream asked for diarization. Nothing here logs audio or text.
 */
object DeepgramProtocol {

    /** The live endpoint derived from the configured base URL, with the features Kiku needs. */
    fun streamUrl(endpoint: String, model: String, diarize: Boolean): String {
        val base = endpoint.trim().trimEnd('/')
            .replaceFirst("https://", "wss://")
            .replaceFirst("http://", "ws://")
            .let { if (it.contains("/v1/listen")) it else "$it/v1/listen" }
        val features = listOf(
            "model" to model,
            "encoding" to "linear16",
            "sample_rate" to "16000",
            "channels" to "1",
            "interim_results" to "true",
            "punctuate" to "true",
            "smart_format" to "true",
            "vad_events" to "true"
        ) + if (diarize) listOf("diarize_model" to "latest") else emptyList()
        return base + "?" + features.joinToString("&") { (key, value) ->
            key + "=" + java.net.URLEncoder.encode(value, Charsets.UTF_8.name())
        }
    }

    fun restTranscript(body: String): String? {
        val root = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull() ?: return null
        return root.getAsJsonObject("results")
            ?.getAsJsonArray("channels")
            ?.firstOrNull()?.asJsonObject
            ?.getAsJsonArray("alternatives")
            ?.firstOrNull()?.asJsonObject
            ?.get("transcript")?.takeIf { it.isJsonPrimitive }?.asString
    }

    fun event(body: String, diarize: Boolean = false): DeepgramEvent {
        val root = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull()
            ?: return DeepgramEvent.Ignored
        return when (root.stringOrNull("type")) {
            "Results" -> results(root, diarize)
            "SpeechStarted" -> DeepgramEvent.SpeechStarted(root.double("timestamp") ?: 0.0)
            "UtteranceEnd" -> DeepgramEvent.UtteranceEnd(root.double("last_word_end") ?: 0.0)
            "Error" -> DeepgramEvent.Failure(root.stringOrNull("description") ?: "Deepgram stream error")
            else -> if (root.flag("from_finalize")) DeepgramEvent.Finalized else DeepgramEvent.Ignored
        }
    }

    private fun results(root: JsonObject, diarize: Boolean): DeepgramEvent.Results {
        val alternative = root.getAsJsonObject("channel")
            ?.getAsJsonArray("alternatives")
            ?.firstOrNull()?.asJsonObject
        val words = alternative?.arrayOrNull("words")
        val speaker = words?.map { word ->
            word.takeIf { it.isJsonObject }?.asJsonObject?.get("speaker")
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                ?.asString?.toIntOrNull()?.takeIf { it in 0..255 }
        }?.distinct()?.singleOrNull()
        val transcript = alternative?.stringOrNull("transcript").orEmpty()
        val final = root.flag("is_final")
        return DeepgramEvent.Results(
            transcript = transcript,
            isFinal = final,
            speechFinal = root.flag("speech_final"),
            startSeconds = root.double("start") ?: 0.0,
            durationSeconds = root.double("duration") ?: 0.0,
            speaker = speaker,
            fromFinalize = root.flag("from_finalize"),
            turns = if (diarize && final && words != null) {
                AsrTurns.deepgram(words, true, transcript)
            } else emptyList(),
        )
    }

    private fun JsonObject.flag(name: String) =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean == true

    private fun JsonObject.double(name: String): Double? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble
}
