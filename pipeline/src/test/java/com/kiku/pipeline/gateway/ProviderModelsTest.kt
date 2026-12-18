package com.kiku.pipeline.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class ProviderModelsTest {
    private val deepSeek = "https://api.deepseek.com/v1"
    private val mimo = "https://api.xiaomimimo.com/v1"
    private val secrets = InMemoryProviderSecretStore()
    private val client = RecordingClient()
    private val gateway = ProviderGateway(InMemoryProviderConfigStore(), secrets, client = client)

    @Test
    fun `an explicit draft lookup uses one bounded authenticated GET without configuring a provider`() {
        for (endpoint in listOf(deepSeek, mimo)) {
            val before = gateway.configuration(Role.CHAT)
            val result = gateway.listTextModels(Role.CHAT, endpoint, "draft-key")
            assertEquals(ModelList.Loaded(listOf(ProviderModel("new-model"))), result)
            val request = client.requests.last()
            assertEquals("$endpoint/models", request.url.toString())
            assertEquals("GET", request.requestMethod)
            assertEquals("Bearer draft-key", request.getRequestProperty("Authorization"))
            assertFalse(request.doOutput)
            assertFalse(request.instanceFollowRedirects)
            assertFalse(request.useCaches)
            assertTrue(request.connectTimeout in 1..5_000)
            assertTrue(request.readTimeout in 1..10_000)
            assertEquals(before, gateway.configuration(Role.CHAT))
            assertNull(secrets.get(ProviderProfileKey(Role.CHAT, ProviderClass.NETWORK, endpoint)))
        }
        assertEquals(2, client.requests.size)
    }

    @Test
    fun `a saved key works before model selection and a draft neither changes nor falls back to it`() {
        gateway.configure(Role.NOTES, ProviderClass.NETWORK, mimo, "", "saved-key")
        for (key in listOf("", " ", "bad\r\nheader", "x".repeat(4097))) {
            assertEquals(ModelList.NeedsKey, gateway.listTextModels(Role.NOTES, mimo, key))
        }
        gateway.listTextModels(Role.NOTES, mimo, "draft-key")
        gateway.listTextModels(Role.NOTES, mimo, null)
        assertEquals(listOf("Bearer draft-key", "Bearer saved-key"),
            client.requests.map { it.getRequestProperty("Authorization") })
        assertFalse(gateway.hasSessionConsent(Role.NOTES, "meeting"))
    }

    @Test
    fun `even a retained key cannot cross roles endpoints or inactive profiles`() {
        gateway.configure(Role.NOTES, ProviderClass.NETWORK, deepSeek, "model", "notes-key")
        secrets.put(ProviderProfileKey(Role.NOTES, ProviderClass.NETWORK, mimo), "stale-key")
        assertEquals(ModelList.NeedsKey, gateway.listTextModels(Role.NOTES, mimo, null))
        assertEquals(ModelList.NeedsKey, gateway.listTextModels(Role.CHAT, deepSeek, null))
        gateway.configure(Role.NOTES, ProviderClass.ON_DEVICE, "", "", null)
        assertEquals(ModelList.NeedsKey, gateway.listTextModels(Role.NOTES, deepSeek, null))
        assertTrue(client.requests.isEmpty())
    }

    @Test
    fun `non text roles and lookalike endpoints never receive even a draft key`() {
        for (role in listOf(Role.ASR, Role.EMBEDDINGS)) {
            assertEquals(ModelList.Unavailable, gateway.listTextModels(role, deepSeek, "draft-key"))
        }
        val endpoints = listOf(
            "http://api.deepseek.com/v1", "https://api.xiaomimimo.com.test/v1", "https://api.deepseek.com:443/v1",
            "https://api.deepseek.com@evil.test/v1", "https://api.xiaomimimo.com/%761", "$deepSeek/",
            "$mimo?redirect", "$deepSeek#fragment", "$mimo/models", "https://opencode.ai/inference/go/openai/v1"
        )
        for (endpoint in endpoints) {
            assertEquals(ModelList.Unavailable, gateway.listTextModels(Role.CHAT, endpoint, "draft-key"))
        }
        assertTrue(client.requests.isEmpty())
    }

    @Test
    fun `keep distinct text models in provider order and only report positive integer token limits`() {
        client.reply = """{"object":"list","data":[
            {"id":"mimo-v2.6-flash","context_length":131072,"max_output_tokens":8192,"object":"model"},
            {"id":"mimo-v2.6-flash"},
            {"id":"mimo-omni","modalities":{"input":["image","text"],"output":["text"]},
                "context_window":65536,"max_completion_tokens":4096},
            {"id":"mimo-chat","type":"chat","limit":{"context":16384,"output":2048}},
            {"id":"mimo-next","context_length":2147483648,"max_output_tokens":1.5},
            {"id":"mimo-unknown","context_window":-1,"max_output_tokens":"4096"},
            {"id":"mimo-v2.5-tts"},{"id":"mimo-asr-2"},{"id":"mimo-embedding"},
            {"id":"mimo-voice","type":"speech"},{"id":"mimo-read","output_modalities":["audio"]},
            {"id":"mimo-picture","modalities":{"input":["text"],"output":["image"]}},
            {"id":"mimo-unsafe\n"},{"id":"../mimo"},{"id":"draft-key"},{"id":"${"x".repeat(129)}"},
            {"id":""},{"id":false},{"id":42},{"id":{}},null,"bad"
        ]}"""
        val expected = listOf(
            ProviderModel("mimo-v2.6-flash", 131072, 8192), ProviderModel("mimo-omni", 65536, 4096),
            ProviderModel("mimo-chat", 16384, 2048), ProviderModel("mimo-next"), ProviderModel("mimo-unknown")
        )
        assertEquals(ModelList.Loaded(expected), gateway.listTextModels(Role.SUGGESTIONS, mimo, "draft-key"))
    }

    @Test
    fun `DeepSeek metadata is display safe and only matching modalities and supported efforts survive`() {
        client.reply = """{"data":[
            {"id":"deepseek-flash","name":"DeepSeek Flash","context_window":1048576,"max_output_tokens":393216,
             "input_modalities":["image","text"],"output_modalities":["text"],
             "effort":{"supported_levels":["low",null,"high",false,"max","max","unknown"]}},
            {"id":"deepseek-future","name":"unsafe\u202e","effort":{"supported_levels":"not an array"}},
            {"id":"deepseek-new","name":"echo draft-key"},
            {"id":"deepseek-only-image","input_modalities":["image"],"output_modalities":["text"]},
            {"id":"deepseek-sound","input_modalities":["text"],"output_modalities":["audio"]}
        ]}"""
        val expected = listOf(
            ProviderModel("deepseek-flash", 1048576, 393216, "DeepSeek Flash", listOf("low", "high", "max")),
            ProviderModel("deepseek-future"), ProviderModel("deepseek-new")
        )
        assertEquals(ModelList.Loaded(expected), gateway.listTextModels(Role.CHAT, deepSeek, "draft-key"))
    }

    @Test
    fun `only positive integer advertised input limits survive and MiMo does not offer thinking levels`() {
        client.reply = """{"data":[
            {"id":"a","max_input_tokens":1024,"effort":{"supported_levels":["low","high"]}},
            {"id":"b","limit":{"input":70}}, {"id":"c","max_input_tokens":"100"},
            {"id":"d","max_input_tokens":0}, {"id":"e","max_input_tokens":20000000000}
        ]}"""
        val expected = listOf(ProviderModel("a", input = 1024), ProviderModel("b", input = 70),
            ProviderModel("c"), ProviderModel("d"), ProviderModel("e"))
        assertEquals(ModelList.Loaded(expected), gateway.listTextModels(Role.CHAT, mimo, "draft-key"))
        val direct = gateway.listTextModels(Role.CHAT, deepSeek, "draft-key") as ModelList.Loaded
        assertEquals(expected.first().copy(efforts = listOf("low", "high")), direct.models.first())
    }

    @Test
    fun `MiMo ID-only rows exclude all ASR TTS and ranking variants`() {
        client.reply = """{"data":[
            {"id":"mimo-v2.5-asr"},{"id":"mimo-v2.5-tts"},{"id":"mimo-v2.5-tts-voiceclone"},
            {"id":"mimo-v2.5-tts-voicedesign"},{"id":"mimo-v2.6-flash"},{"id":"mimo-v2.6-pro"},
            {"id":"mimo-v2.6-pro-ultraspeed"},{"id":"mimo-rerank"},{"id":"mimo-reranker"}
        ]}"""
        val expected = listOf("mimo-v2.6-flash", "mimo-v2.6-pro", "mimo-v2.6-pro-ultraspeed")
        val loaded = gateway.listTextModels(Role.CHAT, mimo, "draft-key") as ModelList.Loaded
        assertEquals(expected, loaded.models.map { it.id })
    }

    @Test
    fun `the anonymous speech exception does not weaken credentialed diagnostics`() {
        assertThrows(ProviderProtocolException::class.java) {
            client.models(SpeechProviders.DEEPGRAM_ENDPOINT, "", ProviderClass.DEEPGRAM)
        }
        assertTrue(client.requests.isEmpty())
    }

    @Test
    fun `Deepgram model lookup is anonymous even with a saved or draft key`() {
        gateway.configure(Role.ASR, ProviderClass.DEEPGRAM, SpeechProviders.DEEPGRAM_ENDPOINT, "nova-3", "saved")
        client.reply = """{"stt":[]}"""
        for (key in listOf(null, "draft")) {
            gateway.listSpeechModels(ProviderClass.DEEPGRAM, key)
            val request = client.requests.last()
            assertEquals("https://api.deepgram.com/v1/models", request.url.toString())
            assertEquals("GET", request.requestMethod)
            assertFalse(request.instanceFollowRedirects)
            assertNull(request.getRequestProperty("Authorization"))
            assertNull(request.getRequestProperty("xi-api-key"))
        }
        assertEquals(2, client.requests.size)
    }

    @Test
    fun `ElevenLabs lookup only accepts a valid draft or the current ASR credential`() {
        val service = ProviderClass.ELEVENLABS
        assertEquals(ModelList.Unavailable, gateway.listSpeechModels(ProviderClass.NETWORK, "draft"))
        assertEquals(ModelList.NeedsKey, gateway.listSpeechModels(service, null))
        client.reply = """[{"model_id":"scribe_v2"}]"""
        gateway.listSpeechModels(service, "draft")
        gateway.configure(Role.ASR, service, SpeechProviders.ELEVENLABS_ENDPOINT, "scribe_v2", "saved")
        assertEquals(ModelList.NeedsKey, gateway.listSpeechModels(service, ""))
        gateway.listSpeechModels(service, null)
        gateway.configure(Role.ASR, ProviderClass.ON_DEVICE, "", "", null)
        assertEquals(ModelList.NeedsKey, gateway.listSpeechModels(service, null))
        assertEquals(listOf("draft", "saved"), client.requests.map { it.getRequestProperty("xi-api-key") })
        for (request in client.requests) {
            assertEquals("https://api.elevenlabs.io/v1/models", request.url.toString())
            assertEquals("GET", request.requestMethod)
            assertFalse(request.instanceFollowRedirects)
            assertNull(request.getRequestProperty("Authorization"))
        }
    }

    @Test
    fun `a valid catalog can contain no text models`() {
        for (body in listOf("""{"data":[]}""", """{"data":[{"id":"mimo-tts"}]}""")) {
            client.reply = body
            assertEquals(ModelList.Loaded(emptyList()), gateway.listTextModels(Role.NOTES, mimo, "draft-key"))
        }
    }

    @Test
    fun `unusable malformed and oversized responses do not reveal provider messages`() {
        val valid = client.reply
        for (body in listOf(
            "not json", "[]", "{data:[]}", """{"data":{}}""",
            """{"error":"private","data":[{"id":"not-a-model"}]}""",
            """{"data":[{"id":"one","id":"two"}]}""",
            valid + " ".repeat(512 * 1024)
        )) {
            client.reply = body
            assertEquals(ModelList.Unavailable, gateway.listTextModels(Role.NOTES, deepSeek, "draft-key"))
        }
    }

    @Test
    fun `redirects HTTP errors and connection failures never retry or return raw details`() {
        for (status in listOf(302, 401, 500, -1)) {
            client.status = status
            assertEquals(ModelList.Unavailable, gateway.listTextModels(Role.CHAT, mimo, "draft-key"))
        }
        assertEquals(4, client.requests.size)
    }

    @Test
    fun `a restricted ElevenLabs catalog does not imply transcription denial or trigger an audio probe`() {
        for (code in listOf(401, 403, 429, 500)) {
            client.status = code
            val result = gateway.listSpeechModels(ProviderClass.ELEVENLABS, "test")
            if (code == 401 || code == 403) assertEquals(ModelList.CatalogDenied, result)
            else assertEquals(ModelList.Unavailable, result)
        }
        assertEquals(4, client.requests.size)
        assertTrue(client.requests.all { it.requestMethod == "GET" && it.url.path == "/v1/models" && !it.doOutput })
    }

    private class RecordingClient : OpenAiCompatibleClient() {
        val requests = mutableListOf<HttpURLConnection>()
        var reply = """{"data":[{"id":"new-model"}]}"""
        var status = 200

        override fun networkConnection(target: URL): HttpURLConnection = object : HttpURLConnection(target) {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override fun usingProxy() = false
            override fun getInputStream() = reply.byteInputStream()
            override fun getResponseCode() = if (status == -1) throw IOException("private detail") else status
        }.also(requests::add)
    }
}
