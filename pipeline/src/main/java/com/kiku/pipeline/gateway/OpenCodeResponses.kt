package com.kiku.pipeline.gateway

import com.google.gson.JsonObject

/** A Responses endpoint is already the full POST URL. Never probe another protocol on failure. */
internal class OpenCodeResponses(model: String, payload: ChatPayload, private val go: Boolean) :
    ChatWire(model, payload, "", "input_tokens", "output_tokens") {
    override val strict = true

    override fun encode(): ByteArray = JsonObject().apply {
        addProperty("model", model)
        addProperty("instructions", payload.system)
        addProperty("input", payload.prompt)
        addProperty("stream", false)
        addProperty("store", false)
        // Reasoning and output share this limit, even for the four-token connectivity probe.
        val tokens = (payload.maxTokens.toLong() + 1_024).coerceAtMost(16_384).toInt()
        addProperty("max_output_tokens", minOf(tokens, payload.outputLimit))
        val selected = if (go) payload.tuning?.forRequest(OpenCodeFamily.GO.responses, model, ProviderClass.NETWORK)
            else null
        val effort = when {
            selected != null -> selected.effort
            model == "muse-ember-1.1" -> "minimal"
            else -> null
        }
        if (effort != null) {
            add("reasoning", JsonObject().apply { addProperty("effort", effort) })
        }
    }.toString().toByteArray()

    override fun JsonObject.answer(): String? {
        if (!completedResponse()) return null
        val items = get("output")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        val message = items.lastOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        // Muse can precede the answer with a completed reasoning item. Its contents are never output.
        for (index in 0 until items.size() - 1) {
            val item = items[index]
            if (!item.isJsonObject || !item.asJsonObject.completed("reasoning")) return null
        }
        return message.visibleAnswer()
    }

    private fun JsonObject.completedResponse(): Boolean {
        if (has("object") && string("object") != "response") return false
        if (has("model") && string("model").isNullOrBlank()) return false
        return string("status") == "completed" && !hasFailure() && !has("choices")
    }

    private fun JsonObject.visibleAnswer(): String? {
        if (!completed("message") || string("role") != "assistant") return null
        val content = get("content")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        val part = content.singleOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        if (part.string("type") != "output_text" || part.hasFailure()) return null
        if (part.has("status") && part.string("status") != "completed") return null
        return part.string("text")?.takeIf(String::isNotBlank)
    }

    private fun JsonObject.completed(type: String): Boolean =
        string("type") == type && string("status") == "completed" && !hasFailure()

    private fun JsonObject.hasFailure(): Boolean =
        get("error")?.isJsonNull == false || get("incomplete_details")?.isJsonNull == false ||
            hasNonAnswerFields()
}
