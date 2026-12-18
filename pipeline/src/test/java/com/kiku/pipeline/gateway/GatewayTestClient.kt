package com.kiku.pipeline.gateway

/**
 * A provider client that records calls and can change settings at the moment a request is in flight, which is
 * how the tests prove that routing and consent are frozen at authorisation rather than read at completion.
 */
internal class GatewayTestClient : OpenAiCompatibleClient() {
    var chatCalls = 0
    var transcribeCalls = 0
    var modelCalls = 0
    var fail = false
    var modelsUnsupported = false
    var duringCall: (() -> Unit)? = null
    var lastPrompt: String? = null
    var lastApiKey: String? = null
    var lastModel: String? = null

    override fun chat(
        baseUrl: String,
        apiKey: String,
        model: String,
        payload: ChatPayload,
        providerClass: ProviderClass,
        onConnect: OnChatConnect?
    ): ClientResult<ChatResult> {
        chatCalls++
        lastPrompt = payload.prompt
        lastApiKey = apiKey
        lastModel = model
        duringCall?.invoke()
        if (fail) throw ProviderHttpException(500, "provider failed", bytesOut = 42)
        return ClientResult(ChatResult("answer", model, 1, 1), payload.prompt.length.toLong())
    }

    override fun models(
        baseUrl: String,
        apiKey: String,
        providerClass: ProviderClass
    ): ClientResult<List<String>> {
        modelCalls++
        lastApiKey = apiKey
        duringCall?.invoke()
        if (fail) throw ProviderHttpException(401, "provider rejected the key", bytesOut = 0)
        if (modelsUnsupported) throw ProviderHttpException(404, "no model listing", bytesOut = 0)
        return ClientResult(listOf("model", "other-model"), 0)
    }

    override fun transcribe(
        baseUrl: String,
        apiKey: String,
        model: String,
        wav: ByteArray,
        language: String?,
        providerClass: ProviderClass,
        diarize: Boolean,
        onConnect: OnChatConnect?
    ): ClientResult<AsrResult> {
        transcribeCalls++
        duringCall?.invoke()
        if (fail) throw ProviderTransportException("transport failed", bytesOut = wav.size.toLong())
        return ClientResult(AsrResult("text", model), wav.size.toLong())
    }
}
