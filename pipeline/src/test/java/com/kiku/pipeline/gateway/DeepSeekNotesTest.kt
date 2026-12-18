package com.kiku.pipeline.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.notes.ExternalNotes
import com.kiku.pipeline.notes.NoteTemplates
import com.kiku.pipeline.notes.NotesGenerator
import com.kiku.pipeline.notes.NotesOutcome
import com.kiku.pipeline.notes.NotesRung
import com.kiku.pipeline.text.ScriptedTextGenerator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepSeekNotesTest {
    private val endpoint = "https://api.deepseek.com/v1"
    private val model = "deepseek-flash"
    private val excerpt = Utterance(
        id = "local-id", sessionId = "meeting", stream = Stream.ME, speaker = SpeakerLabel.You,
        text = "We approved the pilot.", startMs = 0, endMs = 100
    )
    private val notes = ExternalNotes.request(NoteTemplates.generic, listOf(excerpt), emptyList(), 1_000, 150_000)
    private val answer = """{"notes":[{"section":"Decisions","text":"Pilot approved","cites":["u1"]}]}"""

    @Test
    fun `only a structured external notes request enables JSON even with identical prompts`() = runBlocking {
        val client = RecordingClient()
        val gateway = ProviderGateway(InMemoryProviderConfigStore(), InMemoryProviderSecretStore(), client = client)
        for (role in listOf(Role.NOTES, Role.CHAT, Role.SUGGESTIONS)) {
            gateway.configure(role, ProviderClass.NETWORK, endpoint, model, "fake")
            gateway.grant(role, "meeting", 0)
            val result = gateway.chat(role, "meeting", notes.system, notes.prompt, notes.maxTokens,
                structuredNotes = notes.structuredNotes)
            assertEquals(answer, result.text)
            assertEquals(role == Role.NOTES, client.bodies.last().has("response_format"))
        }
        gateway.chat(Role.NOTES, "meeting", notes.system, notes.prompt)
        assertFalse(client.bodies.last().has("response_format"))
        gateway.checkConnection(Role.NOTES)
        assertEquals(5, client.bodies.size)
        val probe = client.bodies.last()
        assertFalse(probe.has("response_format"))
        assertEquals(4, probe["max_tokens"].asInt)
        val messages = client.bodies.first().getAsJsonArray("messages")
        val system = messages.first().asJsonObject["content"].asString
        assertTrue(system.contains("json", ignoreCase = true))
        assertTrue(system.contains("""{"notes":[{"section":"""))
    }

    @Test
    fun `official models and accepted aliases keep the requested thinking mode and bounded budget`() {
        val models = listOf(model, "deepseek-v4-pro", "deepseek-v4-flash", "deepseek-v4-flash-vision-exp")
        for (base in listOf("https://api.deepseek.com", "https://API.DeepSeek.com:443/v1/")) {
            for (id in models) {
                for (level in ThinkingLevel.entries) {
                    val request = body(base, id, payload.copy(thinking = level))
                    assertEquals("json_object", request.getAsJsonObject("response_format")["type"].asString)
                    val enabled = level != ThinkingLevel.OFF
                    val mode = request.getAsJsonObject("thinking")["type"].asString
                    assertEquals(if (enabled) "enabled" else "disabled", mode)
                    assertEquals(enabled, request.has("reasoning_effort"))
                    assertEquals(!enabled, request.has("temperature"))
                    assertTrue(request["max_tokens"].asInt in notes.maxTokens..16_384)
                }
            }
        }
    }

    @Test
    fun `other providers paths and unknown models keep plain chat completions`() {
        listOf(
            "http://api.deepseek.com/v1", "https://api.deepseek.com:8443/v1",
            "https://api.deepseek.com.example.test/v1", "https://proxy.example.test/api.deepseek.com",
            "https://user@api.deepseek.com", "$endpoint?query", "$endpoint#fragment",
            "https://api.deepseek.com/anthropic", "http://127.0.0.1:8080/v1"
        ).forEach { base -> assertFalse(base, body(base, model, payload).has("response_format")) }
        listOf("", "unknown", "deepseek-flash-preview", "deepseek-reasoner", "deepseek-chat").forEach { id ->
            assertFalse(id, body(endpoint, id, payload).has("response_format"))
        }
    }

    @Test
    fun `prompt-only providers and unstructured requests still accept plain text and no finish reason`() {
        val ordinary = listOf(
            ChatCompletions(endpoint, model, payload.copy(structuredNotes = false)),
            ChatCompletions(endpoint, model, payload, ProviderClass.LOCAL_SERVER),
            ChatCompletions(endpoint, "another-model", payload),
            ChatCompletions("https://gateway.example.test", model, payload)
        )
        for (chat in ordinary) {
            assertFalse(JsonParser.parseString(chat.encode().decodeToString()).asJsonObject.has("response_format"))
            val reply = """{"choices":[{"message":{"content":"plain text"}}]}"""
            assertEquals("plain text", chat.decode(reply, 20).value.text)
        }
    }

    @Test
    fun `blank or uncited JSON falls back locally without a second cloud request`() = runBlocking {
        for (content in listOf("   ", answer.replace("u1", "u2"))) {
            val client = RecordingClient().apply { response = reply(content) }
            val gateway = ProviderGateway(InMemoryProviderConfigStore(), InMemoryProviderSecretStore(), client = client)
            gateway.configure(Role.NOTES, ProviderClass.NETWORK, endpoint, model, "fake")
            gateway.grant(Role.NOTES, "meeting", 0)
            val remote = ScriptedTextGenerator { request ->
                val result = gateway.chat(Role.NOTES, "meeting", request.system, request.prompt, request.maxTokens,
                    structuredNotes = request.structuredNotes)
                ScriptedTextGenerator.answer(result.text)
            }
            val local = ScriptedTextGenerator { ScriptedTextGenerator.answer("Summary\tFACT\tPilot\tlocal-id") }
            val rungs = listOf(NotesRung("gateway:network", remote), NotesRung("local", local))
            val result = NotesGenerator(rungs).generate(listOf(excerpt), NoteTemplates.generic)
            assertEquals(NotesOutcome.Generated("local"), result.outcome)
            assertTrue(client.bodies.single().has("response_format"))
            assertFalse(local.requests.single().structuredNotes)
        }
    }

    @Test
    fun `invalid structured replies fail once without exposing output or losing the audit`() {
        val client = RecordingClient()
        val gateway = ProviderGateway(InMemoryProviderConfigStore(), InMemoryProviderSecretStore(), client = client)
        gateway.configure(Role.NOTES, ProviderClass.NETWORK, endpoint, model, "fake")
        gateway.grant(Role.NOTES, "meeting", 0)
        val invalid = listOf(
            reply("   "), reply("sensitive"), reply("[]"), reply("null"), reply("{unquoted:1}"),
            reply("$answer extra"), reply("```json\n$answer\n```"), reply(answer, "length"),
            reply(answer, "content_filter"), reply(answer).replace("\"finish_reason\":\"stop\",", ""),
            reply(answer).replace("assistant", "tool"), reply(answer).replace("message", "other"),
            reply(answer).replace("\"role\":\"assistant\",", ""),
            reply(answer).replace("\"role\"", "\"tool_calls\":[{}],\"role\""),
            reply(answer).replace("\"role\"", "\"refusal\":\"sensitive\",\"role\""),
            reply(answer).replace("\"choices\"", "choices"),
            reply(answer).replace("\"choices\"", "\"error\":{},\"choices\""),
            reply(answer).replace("\"choices\"", "\"choices\":[],\"choices\""),
            reply(answer.replace("\"text\"", "\"text\":\"sensitive\",\"text\"")),
            """{"choices":[{"finish_reason":"stop","text":"{}"}]}"""
        )
        invalid.forEachIndexed { index, response ->
            client.response = response
            val failure = assertThrows(response, ProviderProtocolException::class.java) {
                runBlocking {
                    gateway.chat(Role.NOTES, "meeting", notes.system, notes.prompt, notes.maxTokens,
                        structuredNotes = notes.structuredNotes)
                }
            }
            assertFalse(failure.message.orEmpty().contains("sensitive"))
            assertEquals(index + 1, client.bodies.size)
            val audit = gateway.auditRecordsFor("meeting")
            assertEquals(index + 1, audit.size)
            assertEquals(client.bodies.last().toString().toByteArray().size.toLong(), audit.last().bytesOut)
        }
    }

    private val payload = ChatPayload(notes.system, notes.prompt, notes.maxTokens, structuredNotes = true)

    private fun body(base: String, id: String, request: ChatPayload): JsonObject =
        JsonParser.parseString(ChatCompletions(base, id, request).encode().decodeToString()).asJsonObject

    private fun reply(content: String, finish: String = "stop"): String {
        val message = JsonObject().apply {
            addProperty("role", "assistant")
            addProperty("reasoning_content", "sensitive")
            addProperty("content", content)
        }
        return """{"choices":[{"finish_reason":"$finish","message":$message}]}"""
    }

    /** Exercise the real codec without ever opening a connection to an external host. */
    private inner class RecordingClient : OpenAiCompatibleClient() {
        val bodies = mutableListOf<JsonObject>()
        var response = reply(answer)

        override fun models(baseUrl: String, apiKey: String, providerClass: ProviderClass) =
            ClientResult(listOf(model), 0L)

        override fun chat(
            baseUrl: String, apiKey: String, model: String, payload: ChatPayload,
            providerClass: ProviderClass, onConnect: OnChatConnect?
        ): ClientResult<ChatResult> {
            val chat = ChatCompletions(baseUrl, model, payload, providerClass)
            val bytes = chat.encode()
            bodies += JsonParser.parseString(bytes.decodeToString()).asJsonObject
            return chat.decode(response, bytes.size.toLong())
        }
    }
}
