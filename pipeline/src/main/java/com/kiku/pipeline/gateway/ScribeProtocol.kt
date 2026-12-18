package com.kiku.pipeline.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okio.ByteString

internal sealed interface ScribeEvent {
    data object Ready : ScribeEvent
    data object Ignored : ScribeEvent
    data object Failure : ScribeEvent
    data class Partial(val text: String) : ScribeEvent
    data class Committed(val text: String, val index: Int?) : ScribeEvent
    data class Diarized(val index: Int, val turns: List<AsrTurn>, val speechText: String?) : ScribeEvent
    data class Merged(val from: Int, val to: Int) : ScribeEvent
}

/**
 * Scribe v2 realtime and opt-in v3 Live share manual commits. Only v3 supplies a second, indexed
 * diarized_transcript. Draft words and inferred names must never determine speaker identity.
 * https://elevenlabs.io/docs/eleven-api/guides/how-to/speech-to-text/realtime/diarization
 */
internal object ScribeProtocol {
    fun streamUrl(credential: EgressCredential): String {
        val model = SpeechProviders.liveModel(credential.providerClass, credential.model, credential.diarize)
        val base = SpeechProviders.ELEVENLABS_ENDPOINT.replaceFirst("https:", "wss:")
        return "$base/v1/speech-to-text/realtime?model_id=$model" +
            "&audio_format=pcm_16000&commit_strategy=manual" + if (credential.diarize) "&diarize=true" else ""
    }

    fun audio(bytes: ByteString, commit: Boolean = false): String =
        """{"message_type":"input_audio_chunk","audio_base_64":"${bytes.base64()}",""" +
            """"sample_rate":16000,"commit":$commit}"""

    fun event(body: String, diarize: Boolean, committed: String? = null): ScribeEvent {
        val data = JsonParser.parseString(body).asJsonObject
        val type = data.stringOrNull("message_type") ?: return ScribeEvent.Failure
        if (data.has("error") || type in errors) return ScribeEvent.Failure
        val text = data.stringOrNull("text")
        return when (type) {
            "session_started" -> ScribeEvent.Ready
            "partial_transcript" -> ScribeEvent.Partial(text.orEmpty())
            "committed_transcript" -> text?.let { ScribeEvent.Committed(it, data.index()) } ?: ScribeEvent.Failure
            "diarized_transcript" -> if (diarize) diarized(data, committed ?: text) else ScribeEvent.Ignored
            "speakers_merged" -> if (diarize) merge(data) else ScribeEvent.Ignored
            else -> ScribeEvent.Ignored // In particular, do not append committed_transcript_with_timestamps twice.
        }
    }

    private fun diarized(data: JsonObject, text: String?): ScribeEvent {
        val index = data.index() ?: return ScribeEvent.Ignored
        val words = data.arrayOrNull("words") ?: return ScribeEvent.Diarized(index, emptyList(), text)
        return ScribeEvent.Diarized(index, AsrTurns.elevenLabs(words, true, text),
            text?.let { AsrTurns.speechText(words, it) })
    }

    private fun merge(data: JsonObject): ScribeEvent {
        fun speaker(name: String) = data.stringOrNull(name)?.removePrefix("speaker_")
            ?.toIntOrNull()?.takeIf { it in 0..255 }
        val from = speaker("from_speaker_id") ?: return ScribeEvent.Ignored
        val to = speaker("to_speaker_id") ?: return ScribeEvent.Ignored
        return ScribeEvent.Merged(from, to)
    }

    private fun JsonObject.index() = get("segment_index")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
        ?.asString?.toIntOrNull()?.takeIf { it >= 0 }

    private val errors = setOf(
        "error", "auth_error", "quota_exceeded", "commit_throttled", "unaccepted_terms", "rate_limited",
        "queue_overflow", "resource_exhausted", "session_time_limit_exceeded", "input_error", "invalid_request",
        "chunk_size_exceeded", "insufficient_audio_activity", "transcriber_error",
    )
}
