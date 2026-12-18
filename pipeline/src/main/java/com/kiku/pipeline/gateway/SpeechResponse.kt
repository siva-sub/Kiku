package com.kiku.pipeline.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Speech failures never carry provider text, account metadata or parser exceptions. */
internal object SpeechResponse {
    private const val MAX_TEXT = 128 * 1024

    fun decode(provider: ProviderClass, model: String, diarize: Boolean, body: String, bytesOut: Long): AsrResult {
        fun invalid(): Nothing = throw ProviderProtocolException("Invalid transcription response", bytesOut)
        if (!strictObject(body)) invalid()
        val root = runCatching { JsonParser.parseString(body).asJsonObject }.getOrElse { invalid() }
        if (root.get("error")?.isJsonNull == false || root.has("err_code") || root.has("detail")) invalid()
        val result = when (provider) {
            ProviderClass.ELEVENLABS -> scribe(root, model, diarize)
            ProviderClass.DEEPGRAM -> deepgram(root, model, diarize)
            else -> null
        }
        return result ?: invalid()
    }

    private fun scribe(root: JsonObject, model: String, diarize: Boolean): AsrResult? {
        val text = root.transcript("text") ?: return null
        val words = root.arrayOrNull("words") ?: return AsrResult(text, model)
        return AsrResult(AsrTurns.speechText(words, text), model, AsrTurns.elevenLabs(words, diarize, text))
    }

    private fun deepgram(root: JsonObject, model: String, diarize: Boolean): AsrResult? {
        val results = root.get("results")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val channel = results.arrayOrNull("channels")?.firstObject() ?: return null
        val alternative = channel.arrayOrNull("alternatives")?.firstObject() ?: return null
        val text = alternative.transcript("transcript") ?: return null
        val turns = results.arrayOrNull("utterances")?.let { AsrTurns.utterances(it, diarize, text) }.orEmpty()
        val complete = turns.ifEmpty {
            alternative.arrayOrNull("words")?.let { AsrTurns.deepgram(it, diarize, text) }.orEmpty()
        }
        return AsrResult(text, model, complete)
    }

    private fun JsonArray.firstObject(): JsonObject? = firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.transcript(field: String): String? = stringOrNull(field)?.takeIf { it.length <= MAX_TEXT }

    /** The model lists are distinct from the OpenAI `data` envelope and do not establish ASR access. */
    fun models(body: String, provider: ProviderClass, bytesOut: Long): List<String> {
        fun invalid(): Nothing = throw ProviderProtocolException("Invalid speech model list", bytesOut)
        val root = runCatching { JsonParser.parseString(body) }.getOrElse { invalid() }
        val items = when (provider) {
            ProviderClass.ELEVENLABS -> root.takeIf(JsonElement::isJsonArray)?.asJsonArray
            ProviderClass.DEEPGRAM -> root.takeIf(JsonElement::isJsonObject)?.asJsonObject?.arrayOrNull("stt")
            else -> null
        } ?: invalid()
        return items.flatMap { element ->
            val item = element.takeIf { it.isJsonObject }?.asJsonObject ?: invalid()
            if (provider == ProviderClass.ELEVENLABS) listOf(item.stringOrNull("model_id") ?: invalid()) else
                listOfNotNull(item.stringOrNull("name"), item.stringOrNull("canonical_name"))
        }
    }
}
