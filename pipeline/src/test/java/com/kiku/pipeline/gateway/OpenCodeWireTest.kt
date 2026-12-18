package com.kiku.pipeline.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** Capture requests after URL and header selection without opening provider sockets. */
class OpenCodeWireTest {
    private val go = "https://opencode.ai/inference/go"
    private val zen = "https://opencode.ai/inference"
    private val muse = "muse-ember-1.1"
    private val client = RecordingClient()
    private val gateway = ProviderGateway(InMemoryProviderConfigStore(), InMemoryProviderSecretStore(), client = client)

    @Test
    fun `connection checks use the pinned anonymous public listing for both OpenCode protocols`() {
        for (family in listOf(go, zen)) {
            for (suffix in listOf("", "/responses")) {
                val endpoint = "$family/openai/v1$suffix/"
                val result = client.models(endpoint, "test-key")
                val request = client.requests.last()
                assertEquals("$family/v1/models", request.url.toString())
                assertEquals("GET", request.requestMethod)
                assertNull(request.getRequestProperty("Authorization"))
                assertEquals(listOf(muse), result.value)
                assertEquals(0L, result.bytesOut)
                assertFalse(request.instanceFollowRedirects)
                if (family == go) request.goSession()
            }
        }
    }

    @Test
    fun `Go chat completions keep the original wire format and use a stable anonymous session per meeting`() {
        gateway.configure(Role.CHAT, ProviderClass.NETWORK, "$go/openai/v1", "another-model", "test-key")
        client.reply = """{"choices":[{"message":{"content":"done"}}]}"""
        fun send(session: String): UUID {
            gateway.grant(Role.CHAT, session, 0L)
            runBlocking { gateway.chat(Role.CHAT, session, "system", "prompt", 10) }
            val request = client.requests.last()
            assertEquals("$go/openai/v1/chat/completions", request.url.toString())
            assertEquals("Bearer test-key", request.getRequestProperty("Authorization"))
            assertEquals(10, request.json["max_tokens"].asInt)
            assertTrue(request.json.has("messages"))
            assertFalse(request.json.has("reasoning"))
            return request.goSession()
        }
        val meeting = UUID.randomUUID().toString()
        val first = send(meeting)
        assertNotEquals(meeting, first.toString())
        assertEquals(first, send(meeting))
        assertNotEquals(first, send("other meeting"))
        gateway.revokeAll(meeting)
        assertNotEquals(first, send(meeting))
    }

    @Test
    fun `settings can discover either catalog without any credential or meeting`() {
        for (family in listOf(go, zen)) {
            assertEquals(client.reply, client.openCodeCatalog(go = family == go))
            val request = client.requests.last()
            assertEquals("$family/v1/models", request.url.toString())
            assertEquals("GET", request.requestMethod)
            assertNull(request.getRequestProperty("Authorization"))
            if (family == go) request.goSession()
        }
    }

    private val message = """{"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"visible"}]}"""
    private val reasoning = """{"type":"reasoning","status":"completed","summary":[{"type":"summary_text","text":"hidden"}]}"""
    private val usage = """{"input_tokens":42,"output_tokens":15,"output_tokens_details":{"reasoning_tokens":13}}"""
    private val complete = """{"object":"response","status":"completed","model":"served","error":null,"incomplete_details":null,"output":[$reasoning,$message],"usage":$usage}"""

    @Test
    fun `both exact Responses endpoints route any model and preserve consent cancellation audit and token credit`() {
        client.reply = complete
        for (family in listOf(go, zen)) {
            val endpoint = "$family/openai/v1/responses"
            for (model in listOf(muse, "future-model")) {
                val session = "meeting-$model"
                gateway.configure(Role.NOTES, ProviderClass.NETWORK, "$endpoint/", model, "test-key")
                assertEquals(ProviderReadiness.Ready, gateway.readiness(Role.NOTES))
                assertEquals(endpoint, gateway.endpoint(Role.NOTES))
                assertThrows(EgressNotPermittedException::class.java) {
                    runBlocking { gateway.chat(Role.NOTES, session, "system", "private prompt") }
                }
                gateway.grant(Role.NOTES, session, 0L)
                val answer = runBlocking {
                    gateway.chat(Role.NOTES, session, "system", "private prompt", 14, ThinkingLevel.MAX, true)
                }
                assertEquals(ChatResult("visible", "served", 42, 15), answer)
                val request = client.requests.last()
                assertEquals(endpoint, request.url.toString())
                assertEquals("POST", request.requestMethod)
                assertEquals("Bearer test-key", request.getRequestProperty("Authorization"))
                if (family == go) request.goSession() else request.noSession()
                val json = request.json
                val keys = setOf("model", "instructions", "input", "stream", "store", "max_output_tokens")
                assertEquals(if (model == muse) keys + "reasoning" else keys, json.keySet())
                assertEquals(model, json["model"].asString)
                assertEquals("system", json["instructions"].asString)
                assertEquals("private prompt", json["input"].asString)
                assertFalse(json["stream"].asBoolean)
                assertFalse(json["store"].asBoolean)
                assertTrue(json["max_output_tokens"].asInt in 15..16_384)
                if (model == muse) assertEquals("minimal", json["reasoning"].asJsonObject["effort"].asString)
                val audit = gateway.auditRecordsFor(session).last()
                assertEquals(request.body.size().toLong(), audit.bytesOut)
                assertTrue(audit.consentedThisSession)
                assertEquals(endpoint, audit.endpoint)
            }
        }
        assertEquals(4, client.requests.size)
    }

    @Test
    fun `a Go diagnostic verifies public listing and authenticated inference without granting meeting access`() {
        val endpoint = "$go/openai/v1/responses"
        gateway.configure(Role.CHAT, ProviderClass.NETWORK, endpoint, muse, "test-key")
        client.reply = complete
        val probe = runBlocking { gateway.checkConnection(Role.CHAT) }
        assertEquals(true, probe.modelListed)
        assertEquals(ProviderProbeOutcome.Verified, probe.reachability)
        assertEquals(ProviderProbeOutcome.Verified, probe.inference)
        assertEquals(2, client.requests.size)
        val (list, send) = client.requests
        assertNull(list.getRequestProperty("Authorization"))
        assertEquals("Bearer test-key", send.getRequestProperty("Authorization"))
        assertEquals(endpoint, send.url.toString())
        assertTrue(send.json["max_output_tokens"].asInt > 4)
        send.goSession()
        val audit = gateway.diagnosticAuditRecords().single()
        assertEquals(send.body.size().toLong(), audit.bytesOut)
        assertFalse(audit.consentedThisSession)
    }

    @Test
    fun `a plain completed answer needs neither reasoning nor usage and registration happens before sending`() {
        client.reply = """{"status":"completed","output":[$message]}"""
        var registered = false
        val answer = client.chat("$go/openai/v1/responses", "test-key", "other", ChatPayload("", "p", Int.MAX_VALUE)) {
            assertEquals(0, client.requests.single().body.size())
            registered = true
        }
        assertTrue(registered)
        assertEquals(ChatResult("visible", "other", 0, 0), answer.value)
        assertEquals(16_384, client.requests.single().json["max_output_tokens"].asInt)
    }

    @Test
    fun `similar origins and unrelated paths keep the configured chat and models routes without Go headers`() {
        val endpoint = "$go/openai/v1/responses"
        val ordinary = listOf(
            endpoint.replace("https:", "http:"), endpoint.replace("opencode.ai", "opencode.ai:8443"),
            endpoint.replace("opencode.ai", "user@opencode.ai"), endpoint.replace("opencode.ai", "opencode.ai.test"),
            endpoint.replace("/go/", "/GO/"), endpoint.replace("/go/", "/%67o/"), "$endpoint/more",
            "https://proxy.example.test/opencode.ai/inference/go/openai/v1/responses",
            "https://api.openai.com/v1/responses", "$go/v2/responses"
        )
        client.reply = """{"choices":[{"message":{"content":"done"}}]}"""
        for (url in ordinary) {
            client.chat(url, "test-key", muse, ChatPayload("s", "p"))
            val chat = client.requests.last()
            assertEquals("$url/chat/completions", chat.url.toString())
            assertTrue(chat.json.has("messages"))
            chat.noSession()
            client.models(url, "test-key")
            val models = client.requests.last()
            assertEquals("$url/models", models.url.toString())
            assertEquals("Bearer test-key", models.getRequestProperty("Authorization"))
            models.noSession()
        }
        for (url in listOf("$endpoint?query", "$endpoint#fragment")) {
            assertNull(OpenCodeFamily.from(url, ProviderClass.NETWORK))
        }
        assertNull(OpenCodeFamily.from(endpoint, ProviderClass.LOCAL_SERVER))
    }

    @Test
    fun `incomplete refusal reasoning and unexpected output never become answers or lose the byte audit`() {
        gateway.configure(Role.SUGGESTIONS, ProviderClass.NETWORK, "$go/openai/v1/responses", muse, "test-key")
        gateway.grant(Role.SUGGESTIONS, "meeting", 0L)
        val part = """{"type":"output_text","text":"visible"}"""
        val reject = """{"type":"refusal","refusal":"hidden"}"""
        val cases = listOf(
            "not json", "[]", "$complete extra", complete.replace("\"status\"", "status"),
            complete.replaceFirst("completed", "incomplete"), complete.replace("\"error\":null", "\"error\":{}"),
            complete.replace("\"incomplete_details\":null", "\"incomplete_details\":{}"),
            complete.replace("\"output\":", "\"output\":[],\"output\":"),
            complete.replace("$reasoning,$message", ""), complete.replace(",$message", ""),
            complete.replace(message, "$message,$message"), complete.replace(message, "$message,$reasoning"),
            complete.replace(reasoning, reasoning.replace("completed", "in_progress")),
            complete.replace(message, message.replace("completed", "incomplete")),
            complete.replace("assistant", "tool"), complete.replace("message", "function_call"),
            complete.replace("\"served\"", "false"),
            complete.replace("\"content\"", "\"tool_calls\":[{}],\"content\""),
            complete.replace("\"content\"", "\"refusal\":\"hidden\",\"content\""),
            complete.replace("\"text\":\"visible\"", "\"status\":\"incomplete\",\"text\":\"visible\""),
            complete.replace(reasoning, """{"type":"function_call","status":"completed"}"""),
            complete.replace(part, reject), complete.replace(part, "$part,$reject"),
            complete.replace(part, "$part,$part"), complete.replace("output_text", "reasoning_text"),
            complete.replace("visible", "  "), complete.replace("\"visible\"", "123"),
            complete.replace("42", "-1"), complete.replace("15", "1.2"),
            """{"choices":[{"message":{"content":"hidden"}}]}"""
        )
        cases.forEachIndexed { index, body ->
            client.reply = body
            val error = assertThrows("case $index", ProviderProtocolException::class.java) {
                runBlocking { gateway.chat(Role.SUGGESTIONS, "meeting", "system", "private prompt") }
            }
            assertEquals(ProviderFailureCode.PROTOCOL_INVALID, error.failureCode)
            assertFalse(error.message.orEmpty().contains("hidden"))
            assertFalse(error.message.orEmpty().contains("private"))
            assertEquals(index + 1, client.requests.size)
            val audit = gateway.auditRecordsFor("meeting")
            assertEquals(index + 1, audit.size)
            assertEquals(client.requests.last().body.size().toLong(), audit.last().bytesOut)
        }
    }

    private val goChat = "$go/openai/v1"
    private val goResponses = "$goChat/responses"
    private val direct = "https://api.deepseek.com/v1"
    private val enabled = ModelTuning(goChat, "model", efforts = listOf("high", "low"), effort = "high")

    private fun tunedRequest(
        tuning: ModelTuning, endpoint: String = tuning.endpoint, model: String = tuning.model,
        tokens: Int = 120, level: ThinkingLevel = ThinkingLevel.OFF
    ): JsonObject {
        client.reply = if (endpoint.endsWith("/responses")) complete else
            """{"choices":[{"message":{"content":"done"}}]}"""
        gateway.configure(Role.CHAT, ProviderClass.NETWORK, endpoint, model, "test-key")
        gateway.grant(Role.CHAT, "meeting", 0)
        runBlocking { gateway.chat(Role.CHAT, "meeting", "system", "会議", tokens, level, tuning = tuning) }
        val request = client.requests.last()
        val expectedUrl = if (endpoint.endsWith("/responses")) endpoint else "$endpoint/chat/completions"
        assertEquals(expectedUrl, request.url.toString())
        assertEquals(model, request.json["model"].asString)
        assertFalse(request.instanceFollowRedirects)
        return request.json
    }

    @Test fun `Go effort follows the advertised selection and protocol without extra task tokens`() {
        val chat = tunedRequest(enabled.copy(output = 500))
        assertEquals("high", chat["reasoning_effort"].asString)
        assertFalse(chat.has("reasoning"))
        assertEquals(120, chat["max_tokens"].asInt)
        val responses = enabled.copy(endpoint = goResponses, output = 555, model = muse)
        val json = tunedRequest(responses)
        assertEquals("high", json.getAsJsonObject("reasoning")["effort"].asString)
        assertFalse(json.has("reasoning_effort"))
        assertEquals(555, json["max_output_tokens"].asInt)
        assertEquals("会議", json["input"].asString)
    }

    @Test fun `unadvertised or invalid effort is never sent and unrelated providers receive no Go option`() {
        for (bad in listOf(enabled.copy(effort = null), enabled.copy(effort = "max"),
            enabled.copy(efforts = listOf("bogus"), effort = "bogus"))) {
            assertFalse(tunedRequest(bad).has("reasoning_effort"))
            assertFalse(tunedRequest(bad.copy(endpoint = goResponses)).has("reasoning"))
        }
        for (endpoint in listOf("$zen/openai/v1", "$zen/openai/v1/responses", "$goChat/proxy",
            "https://api.xiaomimimo.com/v1", goChat.replace(".ai", ".ai.example"))) {
            val json = tunedRequest(enabled.copy(endpoint = endpoint))
            assertFalse(json.has("reasoning_effort") || json.has("reasoning"))
        }
    }

    @Test fun `misbound metadata cannot change the consented endpoint model or task defaults`() {
        val stale = enabled.copy(input = 1, context = 2, output = 1)
        for (tuning in listOf(stale.copy(endpoint = goResponses), stale.copy(model = "MODEL"),
            stale.copy(endpoint = "$goChat/"), stale.copy(endpoint = "https://elsewhere.example"))) {
            val json = tunedRequest(tuning, goChat, "model")
            assertFalse(json.has("reasoning_effort"))
            assertEquals(120, json["max_tokens"].asInt)
        }
    }

    @Test fun `total context bounds full generation including reasoning without shortening input`() {
        // Six system bytes and six UTF-8 prompt bytes plus framing must all fit before generation.
        for (tuning in listOf(enabled.copy(context = 100), enabled.copy(context = 1000, budget = 100))) {
            val chat = tunedRequest(tuning)
            assertEquals(24, chat["max_tokens"].asInt)
            assertEquals("会議", chat["messages"].asJsonArray.last().asJsonObject["content"].asString)
            val responses = tunedRequest(tuning.copy(endpoint = goResponses))
            assertEquals(24, responses["max_output_tokens"].asInt)
            val deepSeek = tunedRequest(tuning.copy(endpoint = direct), level = ThinkingLevel.HIGH)
            assertEquals(24, deepSeek["max_tokens"].asInt)
        }
        assertEquals(10, tunedRequest(enabled.copy(output = 10))["max_tokens"].asInt)
    }

    @Test fun `DeepSeek honors task overrides and off without promoting unsupported levels or exceeding caps`() {
        val task = enabled.copy(endpoint = direct, output = 500)
        val off = tunedRequest(task)
        assertFalse(off.has("reasoning_effort"))
        assertEquals(120, off["max_tokens"].asInt)
        val lower = tunedRequest(task, level = ThinkingLevel.LOW)
        assertEquals("low", lower["reasoning_effort"].asString)
        assertEquals(500, lower["max_tokens"].asInt)
        val clamped = tunedRequest(task, level = ThinkingLevel.MAX)
        assertEquals("high", clamped["reasoning_effort"].asString)
        val onlyMax = task.copy(efforts = listOf("max"))
        assertFalse(tunedRequest(onlyMax, level = ThinkingLevel.LOW).has("reasoning_effort"))
        val noLevels = task.copy(efforts = emptyList(), output = null)
        assertFalse(tunedRequest(noLevels, level = ThinkingLevel.MAX).has("reasoning_effort"))
        val legacy = tunedRequest(noLevels, model = "other-model", level = ThinkingLevel.MAX)
        assertEquals("max", legacy["reasoning_effort"].asString)
        assertEquals(8_312, legacy["max_tokens"].asInt)
    }

    @Test fun `explicit Go provider default overrides legacy Muse fallback`() {
        val choice = enabled.copy(endpoint = goResponses, model = muse, effort = null)
        assertFalse(tunedRequest(choice).has("reasoning"))
        assertFalse(tunedRequest(choice.copy(effort = "unadvertised")).has("reasoning"))
    }

    @Test fun `explicit MiMo thinking is binary and limited to exact eligible direct models`() {
        val endpoint = "https://api.xiaomimimo.com/v1"
        val selected = ModelTuning(endpoint, "mimo-v2.6-flash", efforts = listOf("enabled"), effort = "enabled")
        for (id in listOf("mimo-v2.6-flash", "mimo-v2.6-pro", "mimo-v2.6-pro-ultraspeed")) {
            val options = selected.copy(model = id)
            assertEquals(options, options.sanitized())
            val on = tunedRequest(options)
            assertEquals("enabled", on.getAsJsonObject("thinking")["type"].asString)
            assertFalse(on.has("temperature") || on.has("reasoning_effort"))
            assertEquals(120, on["max_tokens"].asInt)
            val off = tunedRequest(options.copy(effort = null), level = ThinkingLevel.MAX)
            assertEquals("disabled", off.getAsJsonObject("thinking")["type"].asString)
            assertTrue(off.has("temperature"))
            assertFalse(off.has("reasoning_effort"))
        }
        for (options in listOf(selected.copy(endpoint = "$endpoint/proxy"), selected.copy(model = "mimo-v2.6"),
            selected.copy(model = "mimo-v2.6-pro", efforts = emptyList()))) {
            assertNull(options.sanitized().effort)
            assertFalse(tunedRequest(options).has("thinking"))
        }
    }

    private inner class RecordingClient : OpenAiCompatibleClient() {
        val requests = mutableListOf<Exchange>()
        var reply = """{"data":[{"id":"$muse"}]}"""

        override fun networkConnection(target: URL): Exchange {
            val body = if (target.path.endsWith("/models")) """{"data":[{"id":"$muse"}]}""" else reply
            return Exchange(target, body).also(requests::add)
        }
    }

    private class Exchange(target: URL, val reply: String) : HttpURLConnection(target) {
        val body = ByteArrayOutputStream()
        val json: JsonObject get() = JsonParser.parseString(body.toString("UTF-8")).asJsonObject
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getInputStream() = reply.byteInputStream()
        override fun getResponseCode() = 200
        override fun getOutputStream() = body

        fun noSession() {
            assertNull(getRequestProperty("x-opencode-session"))
            assertNotEquals("Kiku/0.1", getRequestProperty("User-Agent"))
        }

        fun goSession(): UUID {
            assertEquals("Kiku/0.1", getRequestProperty("User-Agent"))
            return UUID.fromString(getRequestProperty("x-opencode-session")).also { assertEquals(4, it.version()) }
        }
    }
}
