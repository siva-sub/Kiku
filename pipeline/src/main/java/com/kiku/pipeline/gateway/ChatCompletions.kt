package com.kiku.pipeline.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.net.URI

/** Freeze the response contract alongside the non-streaming request, never on mutable provider settings. */
internal class ChatCompletions(
    baseUrl: String,
    model: String,
    payload: ChatPayload,
    providerClass: ProviderClass = ProviderClass.NETWORK
) : ChatWire(model, payload, "/chat/completions", "prompt_tokens", "completion_tokens") {
    private val endpoint = URI(baseUrl)
    private val tuning = payload.tuning?.forRequest(baseUrl, model, providerClass)
    private val goEffort = tuning?.takeIf { baseUrl == OpenCodeFamily.GO.chatBase }?.effort
    private val mimoControl = tuning?.takeIf { baseUrl == TextCatalog.MIMO.endpoint && "enabled" in it.efforts }
    private val deepSeek = providerClass == ProviderClass.NETWORK && endpoint.isDirectApi("api.deepseek.com")
    private val mimoFlash = providerClass == ProviderClass.NETWORK && endpoint.isDirectApi("api.xiaomimimo.com") &&
        endpoint.rawPath.trimEnd('/') == "/v1" && model == "mimo-v2.6-flash"
    private val jsonNotes = deepSeek && payload.structuredNotes && model in JSON_MODELS &&
        endpoint.rawPath.trimEnd('/') in setOf("", "/v1")
    override val strict = jsonNotes

    override fun encode(): ByteArray =
        JsonObject().apply {
            addProperty("model", model)
            addProperty("stream", false)
            addGenerationOptions()
            if (jsonNotes) add("response_format", JsonObject().apply { addProperty("type", "json_object") })
            add("messages", JsonArray().apply {
                if (payload.system.isNotBlank()) {
                    add(JsonObject().apply {
                        addProperty("role", "system")
                        addProperty("content", payload.system)
                    })
                }
                add(JsonObject().apply {
                    addProperty("role", "user")
                    addProperty("content", payload.prompt)
                })
            })
        }.toString().toByteArray()

    private fun JsonObject.addGenerationOptions() {
        val level = if (deepSeek) payload.thinking else ThinkingLevel.OFF
        val mimoEnabled = mimoControl?.effort == "enabled"
        if (deepSeek || mimoFlash || mimoControl != null) {
            // Short gates must not spend their whole budget on implicit thinking, including MiMo Flash.
            // https://mimo.mi.com/models/en-US/mimo-v2.6-flash
            val mode = if (level != ThinkingLevel.OFF || mimoEnabled) "enabled" else "disabled"
            add("thinking", JsonObject().apply { addProperty("type", mode) })
        }
        if (level == ThinkingLevel.OFF) {
            addProperty("max_tokens", payload.maxTokens)
            if (!mimoEnabled) addProperty("temperature", 0.0)
            goEffort?.let { addProperty("reasoning_effort", it) }
        } else {
            addProperty("max_tokens", reasoningBudget(payload.maxTokens, level))
            addProperty("reasoning_effort", level.name.lowercase())
        }
    }

    // Reasoning and the visible answer share max_tokens. Bound the combined cost even for long prompts.
    private fun reasoningBudget(answerTokens: Int, level: ThinkingLevel): Int {
        val extra = when (level) {
            ThinkingLevel.OFF -> 0
            ThinkingLevel.LOW -> 1_024
            ThinkingLevel.HIGH -> 4_096
            ThinkingLevel.MAX -> 8_192
        }
        return minOf(answerTokens.toLong() + extra, 16_384L, payload.outputLimit.toLong()).toInt()
    }

    override fun JsonObject.answer(): String? {
        val choices = get("choices")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        if (jsonNotes && (has("error") || choices.size() != 1)) return null
        val first = choices.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        if ((jsonNotes || first.has("finish_reason")) && first.string("finish_reason") != "stop") return null
        // DeepSeek can return only spaces even on stop. Fail this rung, never retry a paid request.
        return first.visibleAnswer()?.takeIf { it.isNotBlank() && (!jsonNotes || strictObject(it)) }
    }

    /** A message never falls back to reasoning_content or other provider metadata. */
    private fun JsonObject.visibleAnswer(): String? {
        val message = get("message") ?: return if (jsonNotes) null else string("text")
        if (!message.isJsonObject) return null
        val content = message.asJsonObject
        if ((jsonNotes || content.has("role")) && content.string("role") != "assistant") return null
        if (jsonNotes && content.hasNonAnswerFields()) return null
        return content.string("content")
    }

    private companion object {
        // https://api-docs.deepseek.com/quick_start/pricing/ lists both models and accepted Flash aliases.
        val JSON_MODELS = setOf(
            "deepseek-flash", "deepseek-v4-pro", "deepseek-v4-flash", "deepseek-v4-flash-vision-exp"
        )
    }
}
