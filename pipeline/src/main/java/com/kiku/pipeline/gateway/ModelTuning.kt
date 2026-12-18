package com.kiku.pipeline.gateway

/** Advertised model limits and optional preferences. Neither endpoint nor model can select a route. */
data class ModelTuning(
    val endpoint: String,
    val model: String,
    val context: Int? = null,
    val output: Int? = null,
    val input: Int? = null,
    val efforts: List<String> = emptyList(),
    val effort: String? = null,
    val budget: Int? = null
) {
    /** Discovery metadata can only belong to one of the pinned inference endpoints. */
    fun isCatalogRoute(): Boolean = TextCatalog.entries.any { endpoint == it.endpoint } ||
        OpenCodeFamily.entries.any { endpoint == it.chatBase || endpoint == it.responses }

    /** Check persisted data as well as fresh catalog rows before using any capability. */
    fun sanitized(): ModelTuning {
        val advertised = when (endpoint) {
            OpenCodeFamily.GO.chatBase, OpenCodeFamily.GO.responses -> efforts.filter(GO_EFFORTS::contains)
            TextCatalog.DEEPSEEK.endpoint -> efforts.filter(DEEPSEEK_EFFORTS::contains)
            TextCatalog.MIMO.endpoint -> efforts.filter { it == "enabled" && model in MIMO_THINKING_MODELS }
            else -> emptyList()
        }.distinct()
        val total = context?.takeIf { it > 0 }
        return copy(
            context = total, input = input?.takeIf { it > 0 }, output = output?.takeIf { it > 0 },
            efforts = advertised, effort = effort?.takeIf(advertised::contains),
            budget = budget?.takeIf { it > 0 && (total == null || it <= total) }
        )
    }
}

internal val GO_EFFORTS = setOf("none", "minimal", "low", "medium", "high", "xhigh", "max")
internal val DEEPSEEK_EFFORTS = setOf("low", "high", "max")

// Binary control only: https://mimo.mi.com/docs/en-US/quick-start/usage-guide/other/deep-thinking
private val MIMO_THINKING_MODELS = setOf("mimo-v2.6-flash", "mimo-v2.6-pro", "mimo-v2.6-pro-ultraspeed")

internal fun ModelTuning.forRequest(url: String, id: String, provider: ProviderClass): ModelTuning? =
    takeIf { provider == ProviderClass.NETWORK && endpoint == url && model == id }?.sanitized()

/** Use only the frozen consented route. A stale setting must neither redirect a request nor limit a new model. */
internal fun ChatPayload.tuned(route: Routing, tuning: ModelTuning?): ChatPayload {
    val caps = tuning?.forRequest(route.baseUrl, route.model, route.descriptor.providerClass) ?: return this
    val limit = caps.outputLimit(system, prompt)
    val direct = route.baseUrl == TextCatalog.DEEPSEEK.endpoint
    return copy(
        maxTokens = minOf(maxTokens, limit),
        outputLimit = limit,
        thinking = if (direct) thinking.clamped(caps.efforts) else thinking,
        tuning = caps
    )
}

/** A tuned DeepSeek model without a supported level at or below the task request stays off. */
private fun ThinkingLevel.clamped(efforts: List<String>): ThinkingLevel {
    return ThinkingLevel.entries.lastOrNull { it <= this && it.name.lowercase() in efforts } ?: ThinkingLevel.OFF
}

private const val CHAT_FRAMING_TOKENS = 64L

private fun ModelTuning.outputLimit(system: String, prompt: String): Int {
    val total = budget ?: context
    val maximum = output ?: Int.MAX_VALUE
    if (total == null && input == null) return maximum
    // Without a provider tokenizer, reserve one token per UTF-8 byte plus both message envelopes.
    val used = CHAT_FRAMING_TOKENS + system.encodeToByteArray().size + prompt.encodeToByteArray().size
    val overInput = input != null && used > input
    val noReplySpace = total != null && used >= total
    if (overInput || noReplySpace) {
        throw EgressNotPermittedException(
            "Input exceeds the selected model or context budget.", ProviderFailureCode.INPUT_TOO_LARGE
        )
    }
    return if (total == null) maximum else minOf(maximum, total - used.toInt())
}
