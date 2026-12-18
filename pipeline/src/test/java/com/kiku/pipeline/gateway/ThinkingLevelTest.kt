package com.kiku.pipeline.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ThinkingLevelTest {
    private val deepSeek = "https://api.deepseek.com/v1"

    @Test
    fun `thinking is explicitly off by default on the direct DeepSeek endpoint`() {
        val request = encode(deepSeek, ChatPayload("system", "prompt", 80))
        assertEquals("disabled", request.getAsJsonObject("thinking").get("type").asString)
        assertFalse(request.has("reasoning_effort"))
        assertEquals(0.0, request.get("temperature").asDouble, 0.0)
        assertEquals(80, request.get("max_tokens").asInt)
        assertEquals(request, encode("https://API.DeepSeek.com:443", ChatPayload("system", "prompt", 80)))
    }

    @Test
    fun `direct MiMo Flash always disables thinking without expanding a live or notes budget`() {
        val base = "https://API.XiaomiMiMo.com:443/v1/"
        for (level in ThinkingLevel.entries) {
            for (notes in listOf(false, true)) {
                val payload = ChatPayload("system", "prompt", 12, level, structuredNotes = notes)
                val request = mimoRequest(base, payload)
                assertEquals("disabled", request.getAsJsonObject("thinking")["type"].asString)
                assertFalse(request.has("reasoning_effort"))
                assertFalse(request.has("response_format"))
                assertEquals(12, request["max_tokens"].asInt)
                assertEquals(0.0, request["temperature"].asDouble, 0.0)
                assertEquals(request, mimoRequest("https://api.xiaomimimo.com/v1", payload))
            }
        }
    }

    @Test
    fun `MiMo thinking switch excludes other models LAN servers proxies and noncanonical URLs`() {
        val endpoint = "https://api.xiaomimimo.com/v1"
        val payload = ChatPayload("system", "prompt", 12, ThinkingLevel.MAX, structuredNotes = true)
        val ordinary = mimoRequest("https://proxy.example.test", payload)
        assertFalse(ordinary.has("thinking"))
        assertFalse(ordinary.has("response_format"))
        listOf(
            "http://api.xiaomimimo.com/v1", "https://api.xiaomimimo.com:8443/v1",
            "https://api.xiaomimimo.com.example.test/v1", "https://proxy.example.test/api.xiaomimimo.com/v1",
            "https://api.xiaomimimo.com", "https://api.xiaomimimo.com/v2", "$endpoint/other",
            "https://user@api.xiaomimimo.com/v1", "$endpoint?proxy", "$endpoint#proxy"
        ).forEach { base -> assertEquals(base, ordinary, mimoRequest(base, payload)) }
        assertEquals(ordinary, mimoRequest(endpoint, payload, providerClass = ProviderClass.LOCAL_SERVER))
        listOf("mimo-v2.6", "mimo-v2.6-flash-preview", "MIMO-V2.6-FLASH", "deepseek-flash").forEach { id ->
            val request = mimoRequest(endpoint, payload, model = id)
            assertFalse(id, request.has("thinking"))
            assertFalse(id, request.has("reasoning_effort"))
            assertFalse(id, request.has("response_format"))
        }
    }

    private fun mimoRequest(
        base: String,
        payload: ChatPayload,
        model: String = "mimo-v2.6-flash",
        providerClass: ProviderClass = ProviderClass.NETWORK
    ): JsonObject {
        val bytes = ChatCompletions(base, model, payload, providerClass).encode()
        return JsonParser.parseString(bytes.decodeToString()).asJsonObject
    }

    @Test
    fun `each enabled effort reserves bounded reasoning tokens without temperature`() {
        val efforts = mapOf(
            ThinkingLevel.LOW to ("low" to 1_024),
            ThinkingLevel.HIGH to ("high" to 4_096),
            ThinkingLevel.MAX to ("max" to 8_192)
        )
        efforts.forEach { (level, expected) ->
            val (effort, allowance) = expected
            val payload = ChatPayload("system", "prompt", 200, level)
            val request = encode(deepSeek, payload)
            assertEquals("enabled", request.getAsJsonObject("thinking").get("type").asString)
            assertEquals(effort, request.get("reasoning_effort").asString)
            assertFalse(request.has("temperature"))
            assertEquals(200 + allowance, request.get("max_tokens").asInt)
            assertEquals(16_384, encode(deepSeek, payload.copy(maxTokens = Int.MAX_VALUE)).get("max_tokens").asInt)
        }
    }

    @Test
    fun `the gateway forwards the per-call choice without changing subsequent calls`() = runBlocking {
        val received = mutableListOf<ChatPayload>()
        val client = object : OpenAiCompatibleClient() {
            override fun chat(
                baseUrl: String,
                apiKey: String,
                model: String,
                payload: ChatPayload,
                providerClass: ProviderClass,
                onConnect: OnChatConnect?
            ): ClientResult<ChatResult> {
                received.add(payload)
                return ClientResult(ChatResult("answer", model, 1, 1), 120L)
            }
        }
        val gateway = ProviderGateway(InMemoryProviderConfigStore(), InMemoryProviderSecretStore(), client = client)
        gateway.configure(Role.CHAT, ProviderClass.NETWORK, deepSeek, "model", "fake")
        gateway.grant(Role.CHAT, "session", 0L)
        gateway.chat(Role.CHAT, "session", "system", "first", 200, thinking = ThinkingLevel.MAX)
        gateway.chat(Role.CHAT, "session", "system", "second")
        assertEquals(
            listOf(ChatPayload("system", "first", 200, ThinkingLevel.MAX), ChatPayload("system", "second")),
            received
        )
    }

    @Test
    fun `proxies and other origins never get DeepSeek controls or extra tokens`() {
        val payload = ChatPayload("system", "prompt", 80)
        val generic = encode("https://gateway.example.test/v1", payload)
        assertFalse(generic.has("thinking"))
        assertFalse(generic.has("reasoning_effort"))
        assertEquals(80, generic.get("max_tokens").asInt)
        assertEquals(0.0, generic.get("temperature").asDouble, 0.0)
        listOf(
            "http://api.deepseek.com/v1",
            "https://api.deepseek.com:8443/v1",
            "https://api.deepseek.com/v1?proxy",
            "https://api.deepseek.com/v1#proxy",
            "https://api.deepseek.com.example.test/v1",
            "https://proxy.example.test/api.deepseek.com",
            "https://api.deepseek.com@proxy.example.test/v1",
            "https://user@api.deepseek.com/v1",
            "http://127.0.0.1:8888/v1"
        ).forEach { base ->
            ThinkingLevel.entries.forEach { level ->
                assertEquals(base, generic, encode(base, payload.copy(thinking = level)))
            }
        }
    }

    @Test
    fun `assistant answers omit hidden rationale and reject reasoning-only replies`() {
        fun reply(content: String, role: String = "assistant"): ClientResult<ChatResult> {
            val message = """{"role":"$role","reasoning_content":"hidden","content":"$content"}"""
            val body = """{"choices":[{"message":$message}]}"""
            return ChatCompletions(deepSeek, "model", ChatPayload("s", "p")).decode(body, 123L)
        }
        assertEquals(ChatResult("visible", "model", 0, 0), reply("visible").value)
        assertThrows(ProviderProtocolException::class.java) { reply("hidden", "tool") }
        val failure = assertThrows(ProviderProtocolException::class.java) { reply("") }
        assertFalse(failure.message.orEmpty().contains("hidden"))
        assertEquals(123L, failure.bytesOut)
    }

    @Test
    fun `explicit off and inherited choices stay scoped to one prompt`() = runBlocking {
        assertNull(coroutineContext[ThinkingOverride])
        withContext(ThinkingOverride(ThinkingLevel.HIGH)) {
            withContext(ThinkingOverride(ThinkingLevel.OFF)) {
                assertEquals(ThinkingLevel.OFF, coroutineContext[ThinkingOverride]?.level)
            }
            withContext(ThinkingOverride(null)) {
                assertEquals(ThinkingOverride(null), coroutineContext[ThinkingOverride])
            }
            assertEquals(ThinkingLevel.HIGH, coroutineContext[ThinkingOverride]?.level)
        }
        assertNull(coroutineContext[ThinkingOverride])
    }

    private fun encode(base: String, payload: ChatPayload): JsonObject {
        val bytes = ChatCompletions(base, "deepseek-v4-flash", payload).encode()
        return JsonParser.parseString(bytes.decodeToString()).asJsonObject
    }
}
