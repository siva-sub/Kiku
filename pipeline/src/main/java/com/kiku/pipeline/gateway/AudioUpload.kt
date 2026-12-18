package com.kiku.pipeline.gateway

import java.net.URLEncoder
import java.util.UUID

/**
 * Frame a caller-owned WAV on the gateway IO worker. Keep the file separate from its small MIME fields
 * so a ten-minute 16 kHz PCM chunk (~19 MB) does not become several heap-sized copies on a phone.
 */
internal class AudioUpload private constructor(
    val path: String, val contentType: String, val parts: List<ByteArray>
) {
    companion object {
        private const val MAX_AUDIO_BYTES = 24 * 1024 * 1024

        fun create(
            provider: ProviderClass, model: String, wav: ByteArray, language: String?, diarize: Boolean
        ): AudioUpload {
            if (provider.speechEndpoint != null) {
                if (!provider.supportsModel(model)) throw ProviderProtocolException("Unsupported speech model")
                if (wav.isEmpty() || wav.size > MAX_AUDIO_BYTES) throw ProviderProtocolException("Invalid WAV size")
            }
            return when (provider) {
                ProviderClass.DEEPGRAM -> deepgram(model, wav, diarize)
                ProviderClass.ELEVENLABS -> multipart("/v1/speech-to-text", wav) {
                    put("model_id", model)
                    put("timestamps_granularity", "word")
                    put("tag_audio_events", "true")
                    put("diarize", diarize.toString())
                }
                else -> multipart("/audio/transcriptions", wav) {
                    put("model", model)
                    if (!language.isNullOrBlank()) put("language", language)
                    put("response_format", "json")
                }
            }
        }

        private fun deepgram(model: String, wav: ByteArray, diarize: Boolean): AudioUpload {
            val query = buildString {
                append("model=").append(URLEncoder.encode(model, Charsets.UTF_8.name()))
                append("&smart_format=true&punctuate=true&encoding=linear16&sample_rate=16000&channels=1")
                // diarize_model enables diarization on its own; do not combine with the legacy flag.
                if (diarize) append("&diarize_model=latest&utterances=true")
            }
            return AudioUpload("/v1/listen?$query", "audio/wav", listOf(wav))
        }

        private fun multipart(
            path: String, wav: ByteArray, fields: MutableMap<String, String>.() -> Unit
        ): AudioUpload {
            val boundary = "----Kiku${UUID.randomUUID().toString().replace("-", "")}"
            val header = buildString {
                for ((name, value) in buildMap(fields)) {
                    append("--$boundary\r\n")
                    append("Content-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")
                }
                append("--$boundary\r\n")
                append("Content-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n")
                append("Content-Type: audio/wav\r\n\r\n")
            }
            val parts = listOf(header.toByteArray(), wav, "\r\n--$boundary--\r\n".toByteArray())
            return AudioUpload(path, "multipart/form-data; boundary=$boundary", parts)
        }
    }
}
