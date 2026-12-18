package com.kiku.pipeline.gateway

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Synthetic audio and an in-memory HTTP exchange; no keys or samples go on the network. */
class SpeechApiTest {
    private val client = Recorder()
    private val config = InMemoryProviderConfigStore()
    private val gateway = ProviderGateway(config, InMemoryProviderSecretStore(), client = client)
    private val wav = "RIFF\u0001\u0002\u0003\u0004WAVE".toByteArray()
    private val eleven = ProviderClass.ELEVENLABS
    private val deepgram = ProviderClass.DEEPGRAM
    private val elevenUrl = "https://api.elevenlabs.io"
    private val deepgramUrl = "https://api.deepgram.com"

    @Test
    fun `dedicated providers are ASR only, credentialed, and off by default`() {
        assertEquals(ProviderClass.ON_DEVICE, gateway.selected(Role.ASR).providerClass)
        listOf(eleven, deepgram).forEach { provider ->
            val descriptor = gateway.providers(Role.ASR).single { it.providerClass == provider }
            assertTrue(descriptor.needsConsentPerSession)
            assertTrue(descriptor.capabilities.streaming && descriptor.capabilities.wordTiming)
            assertTrue(descriptor.capabilities.diarization)
            assertTrue(provider.requiresKey)
            assertEquals(listOf(Role.ASR), Role.entries.filter { ProviderClassPolicy.supports(it, provider) })
            assertThrows(EgressNotPermittedException::class.java) {
                gateway.configure(Role.NOTES, provider, elevenUrl, "scribe_v2", "fixture")
            }
        }
        assertNull(gateway.streamingCredential(Role.NOTES))
        assertEquals("scribe_v2_realtime", SpeechProviders.liveModel(eleven, "scribe_v2", false))
        assertEquals("scribe_v3_live", SpeechProviders.liveModel(eleven, "scribe_v2", true))
        assertEquals("nova-2", SpeechProviders.liveModel(deepgram, "nova-2", true))
        assertTrue(deepgram.supportsModel("nova-2"))
        assertFalse(deepgram.supportsModel("nova-3&diarize=true"))
        assertFalse(eleven.supportsModel("scribe_v3_live"))
        assertTrue("ok".validSpeechKey())
        assertFalse("header\r\ninjection".validSpeechKey())
    }

    @Test
    fun `a speech provider cannot receive chat or embeddings even through the HTTP adapter`() {
        for ((provider, url) in listOf(eleven to elevenUrl, deepgram to deepgramUrl)) {
            assertThrows(EgressNotPermittedException::class.java) {
                client.chat(url, "fixture", "m", ChatPayload("system", "prompt"), provider)
            }
            assertThrows(EgressNotPermittedException::class.java) {
                client.embed(url, "fixture", "m", listOf("example"), provider)
            }
        }
        assertTrue(client.requests.isEmpty())
    }

    @Test
    fun `only the pinned TLS origin can receive a speech key and WAV`() {
        listOf(eleven to elevenUrl, deepgram to deepgramUrl).forEach { (provider, base) ->
            val model = if (provider == eleven) "scribe_v2" else "nova-3"
            gateway.configure(Role.ASR, provider, "$base/", model, "fixture")
            for (bad in listOf(
                "$base.evil.test", "$base/v1", "$base:444", "$base?secret", "$base#x",
                base.replace("https:", "http:"), base.replace("//", "//name@")
            )) {
                assertThrows(EgressNotPermittedException::class.java) {
                    gateway.configure(Role.ASR, provider, bad, model, "rotated", allowInsecureLocal = true)
                }
                assertThrows(ProviderFailureException::class.java) {
                    client.transcribe(bad, "rotated", model, wav, providerClass = provider)
                }
                assertThrows(ProviderFailureException::class.java) { client.models(bad, "rotated", provider) }
            }
            val credential = requireNotNull(gateway.streamingCredential(Role.ASR))
            assertEquals(EgressCredential(provider, base, model, "fixture"), credential)
            assertFalse(credential.toString().contains("fixture"))
        }
        assertTrue(client.requests.isEmpty())
    }

    @Test
    fun `ElevenLabs locks the REST model even after restoring an invalid profile`() {
        configure(eleven, true)
        assertThrows(EgressNotPermittedException::class.java) {
            gateway.configure(Role.ASR, eleven, elevenUrl, "scribe_v2_realtime", null)
        }
        assertEquals("scribe_v2", gateway.configuration(Role.ASR).model)
        assertTrue(gateway.configuration(Role.ASR).diarize)
        config.putProfile(Role.ASR, eleven, ProviderProfileConfig(elevenUrl, "unknown"))
        assertTrue(gateway.readiness(Role.ASR) is ProviderReadiness.NotReady)
        assertNull(gateway.streamingCredential(Role.ASR))
        assertThrows(ProviderNotReadyException::class.java) { gateway.grant(Role.ASR, "file", 123) }
        assertTrue(client.requests.isEmpty())
    }

    @Test
    fun `explicit connection checks only GET the correct catalog and never grant audio consent`() {
        for (provider in listOf(eleven, deepgram)) {
            configure(provider, true)
            client.reply = if (provider == eleven) """[{"model_id":"scribe_v2"}]""" else
                """{"stt":[{"name":"nova-3","canonical_name":"nova-3-general"}]}"""
            val result = runBlocking { gateway.checkConnection(Role.ASR) }
            val request = client.requests.last()
            assertEquals("GET", request.requestMethod)
            assertEquals("${result.endpoint}/v1/models", request.url.toString())
            assertEquals(0, request.out.size())
            assertEquals(ProviderProbeOutcome.NotRun, result.inference)
            assertEquals(ProviderProbeOutcome.Verified, result.reachability)
            assertEquals(true, result.modelListed)
            assertNull(result.audit?.sessionId)
            assertEquals(0L, result.audit?.bytesOut)
            assertFalse(gateway.hasSessionConsent(Role.ASR, "file"))
            request.checkAuth(provider)
        }
        assertEquals(2, client.requests.size)
    }

    @Test
    fun `ElevenLabs posts only the multipart file and Scribe options, with opt-in diarization`() {
        for (diarize in listOf(false, true)) {
            configure(eleven, diarize)
            val grant = requireNotNull(gateway.consentRequest(Role.ASR, 500, "[audio]"))
            assertEquals(diarize, grant.diarize)
            assertEquals(ProviderId("elevenlabs"), grant.preview.providerId)
            assertThrows(EgressNotPermittedException::class.java) {
                runBlocking { gateway.transcribe(Role.ASR, "file", wav) }
            }
            gateway.grant(grant, "file")
            client.reply = """{"text":"Hello!","words":[
                {"type":"word","text":"Hello!","start":0.1235,"end":0.8,"speaker_id":"speaker_2"}]}"""
            val result = runBlocking { gateway.transcribe(Role.ASR, "file", wav) }
            assertEquals("Hello!", result.text)
            assertEquals("scribe_v2", result.model)
            assertEquals(listOf(AsrTurn(124, 800, "Hello!", if (diarize) 2 else null)), result.turns)
            val request = client.requests.last()
            assertEquals("$elevenUrl/v1/speech-to-text", request.url.toString())
            assertEquals("POST", request.requestMethod)
            request.checkAuth(eleven)
            val boundary = request.getRequestProperty("Content-Type").substringAfter("multipart/form-data; boundary=")
            val body = request.out.toString("UTF-8")
            assertTrue(body.startsWith("--$boundary\r\n"))
            assertTrue(body.endsWith("\r\n--$boundary--\r\n"))
            assertTrue(body.contains("name=\"model_id\"\r\n\r\nscribe_v2\r\n"))
            assertTrue(body.contains("name=\"file\"; filename=\"audio.wav\""))
            assertTrue(body.contains("Content-Type: audio/wav\r\n\r\n${wav.decodeToString()}\r\n"))
            assertEquals(diarize, body.contains("name=\"diarize\"\r\n\r\ntrue\r\n"))
            assertFalse(body.contains("speaker_names") || body.contains("response_format"))
            val audit = gateway.records().last()
            assertEquals(request.out.size().toLong(), audit.bytesOut)
            assertTrue(audit.consentedThisSession)
        }
        assertEquals(2, client.requests.size)
    }

    @Test
    fun `Deepgram returns all timed speakers without losing the original transcript`() {
        configure(deepgram, true)
        client.reply = """{"results":{"channels":[{"alternatives":[{"transcript":"Hi! Yes. OK?"}]}],
            "utterances":[{"start":0.1,"end":1.3,"speaker":0,"transcript":"Hi! Yes.","words":[
              {"start":0.1,"end":0.6,"word":"hi","speaker":0},
              {"start":0.7,"end":1.3,"word":"yes","speaker":1}]},
              {"start":1.6,"end":2,"speaker":0,"transcript":"OK?"}]}}"""
        val result = send()
        assertEquals("Hi! Yes. OK?", result.text)
        assertEquals(listOf(
            AsrTurn(100, 600, "Hi!", 0), AsrTurn(700, 1300, "Yes.", 1), AsrTurn(1600, 2000, "OK?", 0)
        ), result.turns)
        val request = client.requests.single()
        request.checkAuth(deepgram)
        assertTrue(request.url.toString().startsWith("$deepgramUrl/v1/listen?model=nova-3"))
        assertTrue(request.url.query.contains("diarize_model=latest"))
        assertTrue(request.url.query.contains("utterances=true"))
        assertTrue(wav.contentEquals(request.out.toByteArray()))
        assertEquals(wav.size.toLong(), gateway.records().single().bytesOut)
    }

    @Test
    fun `partial utterances fall back to complete words or the exact full text`() {
        configure(deepgram, true)
        client.reply = """{"results":{"channels":[{"alternatives":[{"transcript":"Yes. No.","words":[
              {"start":0,"end":1,"word":"yes","speaker":1},
              {"start":1,"end":1.8,"word":"no","speaker":0}]}]}],
            "utterances":[{"start":0,"end":1,"speaker":1,"transcript":"Yes."}]}}"""
        assertEquals(listOf(AsrTurn(0, 1000, "Yes.", 1), AsrTurn(1000, 1800, "No.", 0)), send().turns)
        client.reply = client.reply.replace("Yes. No.", "Yes. No. More.")
        assertEquals(AsrResult("Yes. No. More.", "nova-3"), send())
    }

    @Test
    fun `network library errors never expose raw exception messages`() {
        configure(eleven, false)
        client.reply = "transport exception"
        val ex = assertThrows(ProviderTransportException::class.java) { send() }
        assertFalse(ex.stackTraceToString().contains("library-private"))
        assertEquals(client.requests.single().out.size().toLong(), ex.bytesOut)
        assertEquals(ex.bytesOut, gateway.records().single().bytesOut)
    }

    @Test
    fun `an excessive speech response is bounded and reported without losing the audit`() {
        configure(eleven, false)
        client.reply = "x".repeat(4 * 1024 * 1024 + 1)
        val ex = assertThrows(ProviderProtocolException::class.java) { send() }
        assertEquals(ProviderFailureCode.RESPONSE_TOO_LARGE, ex.failureCode)
        assertEquals(client.requests.single().out.size().toLong(), gateway.records().single().bytesOut)
    }

    @Test
    fun `redirect or malformed responses fail closed without secrets, with attempted byte count`() {
        for (provider in listOf(eleven, deepgram)) {
            configure(provider, true)
            client.status = 307
            assertEquals(ProviderFailureCode.REDIRECT_REFUSED,
                assertThrows(ProviderHttpException::class.java) { send() }.failureCode)
            client.status = 200
            for (invalid in listOf("private", """{"text":true}""", """{"text":"private","text":"duplicate"}""",
                """{"error":"private","text":"private"}""", """{"results":{"channels":[false]}}""")) {
                client.reply = invalid
                val ex = assertThrows(ProviderProtocolException::class.java) { send() }
                assertFalse(ex.message.orEmpty().contains("private"))
                assertEquals(client.requests.last().out.size().toLong(), ex.bytesOut)
                assertEquals(ex.bytesOut, gateway.records().last().bytesOut)
                assertTrue(ex.bytesOut > 0)
            }
            assertEquals(provider, gateway.selected(Role.ASR).providerClass)
        }
    }

    private fun configure(provider: ProviderClass, diarize: Boolean) {
        val base = if (provider == eleven) elevenUrl else deepgramUrl
        val model = if (provider == eleven) "scribe_v2" else "nova-3"
        gateway.configure(Role.ASR, provider, base, model, "fixture", diarize = diarize)
    }

    private fun send(): AsrResult = runBlocking {
        gateway.grant(Role.ASR, "meeting", 123)
        gateway.transcribe(Role.ASR, "meeting", wav)
    }

    private fun Exchange.checkAuth(provider: ProviderClass) {
        assertFalse(instanceFollowRedirects)
        assertEquals(if (provider == eleven) "fixture" else null, getRequestProperty("xi-api-key"))
        assertEquals(if (provider == deepgram) "Token fixture" else null, getRequestProperty("Authorization"))
    }

    private class Recorder : OpenAiCompatibleClient() {
        var reply = ""
        var status = 200
        val requests = mutableListOf<Exchange>()
        override fun networkConnection(target: URL): Exchange = Exchange(target, status, reply).also(requests::add)
    }

    private class Exchange(target: URL, val status: Int, val body: String) : HttpURLConnection(target) {
        val out = ByteArrayOutputStream()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getInputStream() = if (body == "transport exception") {
            throw IOException("library-private")
        } else body.byteInputStream()
        override fun getResponseCode() = status
        override fun getOutputStream() = out
    }
}
