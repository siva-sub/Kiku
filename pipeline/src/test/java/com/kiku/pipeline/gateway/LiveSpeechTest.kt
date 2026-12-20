package com.kiku.pipeline.gateway

import com.google.gson.JsonParser
import com.kiku.core.SlotStatus
import com.kiku.core.Stream
import com.kiku.pipeline.asr.LivePass
import com.kiku.pipeline.asr.SpeechSpan
import com.kiku.pipeline.asr.StreamingAsrSlot
import com.kiku.pipeline.asr.VadChunkClassifier
import com.kiku.pipeline.asr.VadSegmenter
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Every request, including handshakes, is rewritten to the local fixture before network I/O. */
class LiveSpeechTest {
    private val gateway = ProviderGateway(InMemoryProviderConfigStore(), InMemoryProviderSecretStore())
    private val server = MockWebServer()
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val original = chain.request()
        val url = server.url(original.url.encodedPath).newBuilder().encodedQuery(original.url.encodedQuery).build()
        chain.proceed(original.newBuilder().url(url).build())
    }.build()
    private val dg = ProviderClass.DEEPGRAM
    private val el = ProviderClass.ELEVENLABS
    private val samples = floatArrayOf(-1f, 0.5f, 1f)
    private val ready = """{"message_type":"session_started","session_id":"test"}"""

    @After
    fun stop() = server.shutdown()

    private fun slot(
        provider: ProviderClass, diarize: Boolean, timeout: Long = 2_000, tick: Long = 4_000
    ): OnlineStreamingAsr {
        val endpoint = if (provider == el) "https://api.elevenlabs.io" else "https://api.deepgram.com"
        val model = if (provider == el) "scribe_v2" else "nova-3"
        gateway.configure(Role.ASR, provider, endpoint, model, "test-key", diarize = diarize)
        gateway.grant(Role.ASR, "capture", 1)
        return OnlineStreamingAsr(gateway, "capture", provider, client, timeout, tick)
    }

    private fun listen(listener: WebSocketListener) {
        server.enqueue(MockResponse().withWebSocketUpgrade(listener))
    }

    @Test
    fun `authorization precedes the handshake and each subsequent frame`() {
        val slot = slot(dg, true)
        gateway.revokeAll("capture")
        assertThrows(EgressNotPermittedException::class.java) { slot.startStream() }
        assertEquals(0, server.requestCount)
        gateway.grant(Role.ASR, "capture", 2)
        val received = CountDownLatch(1)
        val bytesSent = AtomicInteger()
        listen(object : Peer() {
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                bytesSent.addAndGet(bytes.size)
                received.countDown()
            }
        })
        slot.startStream()
        runBlocking { slot.accept(samples) }
        assertTrue(received.await(2, TimeUnit.SECONDS))
        gateway.revokeAll("capture")
        assertThrows(EgressNotPermittedException::class.java) { runBlocking { slot.accept(samples) } }
        slot.close()
        assertEquals(6, bytesSent.get())
        assertEquals(6L, gateway.records().single().bytesOut)
    }

    @Test
    fun `Scribe waits for session and sends PCM16 in JSON with audited manual commit and no speaker hint`() {
        val sent = mutableListOf<String>()
        val slot = slot(el, false)
        listen(object : ScribeServer() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                sent += text
                if (commit(text)) {
                    webSocket.send("""{"message_type":"committed_transcript","text":"Done."}""")
                } else {
                    webSocket.send("""{"message_type":"partial_transcript","text":"Provisional"}""")
                }
            }
        })
        assertEquals("Done.", runBlocking { slot.transcribe(samples, null) })
        val request = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        assertEquals("test-key", request.getHeader("xi-api-key"))
        val url = requireNotNull(request.requestUrl)
        assertEquals("/v1/speech-to-text/realtime", url.encodedPath)
        assertEquals("scribe_v2_realtime", url.queryParameter("model_id"))
        assertEquals("pcm_16000", url.queryParameter("audio_format"))
        assertEquals("manual", url.queryParameter("commit_strategy"))
        assertFalse(url.toString().contains("test-key") || url.toString().contains("diarize"))
        assertEquals(listOf(false, true), sent.map { commit(it) })
        val packet = JsonParser.parseString(sent.first()).asJsonObject
        assertEquals("input_audio_chunk", packet["message_type"].asString)
        assertEquals(16000, packet["sample_rate"].asInt)
        val pcm = Base64.getDecoder().decode(packet["audio_base_64"].asString)
        assertArrayEquals(byteArrayOf(1, -128, -1, 63, -1, 127), pcm)
        assertEquals(sent.sumOf { it.length.toLong() }, gateway.records().single().bytesOut)
    }

    @Test
    fun `Scribe v3 correlates delayed speakers by segment index and uses absolute socket timing`() = runBlocking {
        val slot = slot(el, true)
        listen(object : ScribeServer() {
            var index = 0
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!commit(text)) return
                val start = index + 0.25
                val end = index + 0.6
                if (index == 1) {
                    webSocket.send(merge(2, 1))
                    webSocket.send(merge(1, 0))
                }
                val body = """"text":"Hello.","segment_index":$index"""
                webSocket.send("""{"message_type":"committed_transcript",$body}""")
                webSocket.send("""{"message_type":"committed_transcript_with_timestamps",$body}""")
                webSocket.send("""{"message_type":"diarized_transcript","segment_index":99,"text":"Wrong"}""")
                webSocket.send("""{"message_type":"diarized_transcript",$body,"words":[
                    {"type":"word","text":"Hello.","speaker_id":"speaker_2","start":$start,"end":$end}]}""")
                index++
            }
        })
        slot.startStream()
        try {
            val span = SpeechSpan("one", Stream.ME, 10_000, 26_000, 16_000)
            slot.accept(FloatArray(16_000) { 0.25f })
            val first = slot.finishTurns(span).single()
            assertEquals("Hello.", first.text)
            assertEquals(2, first.providerSpeaker)
            assertEquals(14_000L until 19_600L, first.span.sampleRange())
            slot.accept(FloatArray(16_000) { -0.25f })
            val next = slot.finishTurns(span.copy(id = "two", startSample = 60_000, endSample = 76_000)).single()
            assertEquals(0, next.providerSpeaker)
            assertEquals(mapOf(2 to 0, 1 to 0), next.providerSpeakerMerges)
            assertEquals(64_000L until 69_600L, next.span.sampleRange())
        } finally {
            slot.close()
        }
        val url = requireNotNull(server.takeRequest().requestUrl)
        assertEquals("scribe_v3_live", url.queryParameter("model_id"))
        assertEquals("true", url.queryParameter("diarize"))
        assertFalse(url.toString().contains("infer_speaker_names"))
    }

    @Test
    fun `Deepgram early and tail finals split by speaker within VAD and keep unresolved words`() = runBlocking {
        val slot = slot(dg, true)
        listen(object : Peer() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!text.contains("Finalize")) return
                webSocket.send("""{"type":"Results","is_final":true,"speech_final":true,"start":0,"duration":0.6,
                    "channel":{"alternatives":[{"transcript":"Hi! Yes.","words":[
                    {"word":"hi","start":0.05,"end":0.2,"speaker":1},
                    {"word":"yes","start":0.3,"end":0.6,"speaker":0}]}]}}""")
                webSocket.send("""{"type":"Results","is_final":true,"start":0.6,"duration":0.3,
                    "channel":{"alternatives":[{"transcript":"Sure.","words":[
                    {"word":"sure","start":0.7,"end":0.8}]}]}}""")
                webSocket.send("""{"type":"Results","is_final":true,"from_finalize":true,
                    "channel":{"alternatives":[{"transcript":"","words":[]}]}}""")
            }
        })
        val pass = LivePass("m", Stream.THEM, slot, VadChunkClassifier { true })
        pass.begin()
        try {
            pass.accept(FloatArray(16_800) { if (it % 2 == 0) 0.5f else -0.5f }, 20_000L)
            val turns = pass.finish()
            assertEquals(listOf("Hi!", "Yes.", "Sure."), turns.map { it.text })
            assertEquals(listOf(1, 0, null), turns.map { it.providerSpeaker })
            assertEquals(listOf(20_800L, 24_800L, 31_200L), turns.map { it.span.startSample })
            assertEquals(listOf(23_200L, 29_600L, 32_800L), turns.map { it.span.endSample })
            assertEquals("m/them/20000", turns.first().span.id)
            assertEquals(3, turns.map { it.span.id }.distinct().size)
        } finally {
            slot.close()
        }
    }

    @Test
    fun `the server cannot opt into diarization or smuggle its error into a failure`() {
        val slot = slot(dg, false)
        listen(object : Peer() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.contains("Finalize")) webSocket.send("""{"type":"Results","is_final":true,
                    "from_finalize":true,"channel":{"alternatives":[{"transcript":"All words",
                    "words":[{"word":"all","start":0,"end":0.01,"speaker":0}]}]}}""")
            }
        })
        slot.startStream()
        runBlocking {
            slot.accept(FloatArray(1024) { -0.5f })
            val line = slot.finishTurns(SpeechSpan("id", Stream.ME, 0, 1024, 1024)).single()
            assertEquals("All words", line.text)
            assertEquals(null, line.providerSpeaker)
        }
        slot.close()
        val scribe = slot(el, false)
        listen(object : Peer() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send("""{"message_type":"auth_error","error":"private test-key"}""")
            }
        })
        val error = assertThrows(ProviderFailureException::class.java) {
            runBlocking { scribe.transcribe(samples, null) }
        }
        assertFalse(error.stackTraceToString().contains("private"))
        assertFalse(error.stackTraceToString().contains("test-key"))
        assertEquals(0L, gateway.records().last().bytesOut)
    }

    @Test
    fun `missing commit does not promote a partial and closes the failed stream`() {
        val slot = slot(el, false, timeout = 350)
        listen(object : ScribeServer() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                webSocket.send("""{"message_type":"partial_transcript","text":"Not final"}""")
            }
        })
        assertThrows(ProviderTransportException::class.java) { runBlocking { slot.transcribe(samples, null) } }
        assertTrue(gateway.records().single().bytesOut > 0)
    }

    @Test
    fun `Deepgram replaces the interim suffix without losing early finals on the same live span`() = runBlocking {
        val slot = slot(dg, false)
        listen(object : Peer() {
            var frame = 0
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                when (++frame) {
                    1 -> {
                        webSocket.send(result("Book", final = true))
                        webSocket.send(result("a cab"))
                    }
                    2 -> webSocket.send(result("a ca"))
                    3 -> webSocket.send(result("a car"))
                }
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.contains("Finalize")) webSocket.send(result("a car.", final = true, flush = true))
            }
            private fun result(text: String, final: Boolean = false, flush: Boolean = false) =
                """{"type":"Results","is_final":$final,"from_finalize":$flush,
                    "channel":{"alternatives":[{"transcript":"$text"}]}}"""
        })
        verifyLiveDrafts(slot)
    }

    @Test
    fun `Scribe replaces the whole live draft until the committed transcript arrives`() = runBlocking {
        val slot = slot(el, false)
        listen(object : ScribeServer() {
            val drafts = listOf("Book a cab", "Book a ca", "Book a car").iterator()
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (commit(text)) {
                    webSocket.send("""{"message_type":"committed_transcript","text":"Book a car."}""")
                } else if (drafts.hasNext()) {
                    webSocket.send("""{"message_type":"partial_transcript","text":"${drafts.next()}"}""")
                }
            }
        })
        verifyLiveDrafts(slot)
    }

    private suspend fun verifyLiveDrafts(slot: OnlineStreamingAsr) {
        val drafts = mutableListOf<Triple<Stream, String, String>>()
        val pass = LivePass("m", Stream.THEM, slot, { true },
            { stream, id, text -> drafts += Triple(stream, id, text) })
        val chunk = FloatArray(VadSegmenter.CHUNK_SAMPLES) { 0.5f }
        pass.begin()
        try {
            pass.accept(chunk, 512L)
            for (draft in listOf("Book a cab", "Book a ca", "Book a car")) {
                awaitDraft(slot, draft)
                pass.accept(chunk)
                assertEquals(Triple(Stream.THEM, "m/them/512", draft), drafts.last())
            }
            val final = pass.finish().single()
            assertEquals("m/them/512", final.span.id)
            assertEquals("Book a car.", final.text)
            assertEquals("", slot.accept(floatArrayOf()))
        } finally {
            slot.close()
        }
    }

    // Wait for the fixture reply before feeding another VAD chunk, without uploading extra audio.
    private suspend fun awaitDraft(slot: StreamingAsrSlot, expected: String) = withTimeout(2_000) {
        while (slot.accept(floatArrayOf()) != expected) delay(10)
    }

    @Test
    fun `forks own their sockets and reset cannot contaminate the next phrase`() = runBlocking {
        val slot = slot(el, false)
        val fork = slot.fork()
        listOf("A", "B").forEach { name ->
            listen(object : ScribeServer() {
                var index = 0
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (commit(text)) webSocket.send(
                        """{"message_type":"committed_transcript","text":"$name${index++}"}"""
                    ) else webSocket.send("""{"message_type":"partial_transcript","text":"$name$index draft"}""")
                }
            })
        }
        try {
            slot.startStream()
            slot.accept(samples)
            fork.startStream()
            fork.accept(samples)
            awaitDraft(slot, "A0 draft")
            awaitDraft(fork, "B0 draft")
            slot.resetStream()
            assertEquals("", slot.accept(samples))
            awaitDraft(slot, "A1 draft")
            assertEquals("B0 draft", fork.accept(floatArrayOf()))
            assertEquals("B0", fork.finishSegment())
            assertEquals("A1", slot.finishSegment())
        } finally {
            slot.close()
            fork.close()
        }
        assertEquals(2, gateway.records().size)
    }

    @Test
    fun `cancelling while a draft awaits commit closes its socket without promoting the draft`() = runBlocking {
        val slot = slot(el, false)
        listen(object : ScribeServer() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!commit(text)) webSocket.send("""{"message_type":"partial_transcript","text":"Draft"}""")
            }
        })
        slot.startStream()
        try {
            slot.accept(samples)
            awaitDraft(slot, "Draft")
            val pending = launch(start = CoroutineStart.UNDISPATCHED) { slot.finishSegment() }
            pending.cancelAndJoin()
            assertTrue(pending.isCancelled)
            assertEquals("ASR_CLOSED", (slot.status() as? SlotStatus.Error)?.code)
        } finally {
            slot.close()
        }
    }

    @Test
    fun `Deepgram receives idle text keepalives on the open socket`() {
        val slot = slot(dg, false, tick = 40)
        val alive = CountDownLatch(1)
        listen(object : Peer() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text == """{"type":"KeepAlive"}""") alive.countDown()
            }
        })
        try {
            slot.startStream()
            runBlocking { slot.accept(samples) }
            assertTrue(alive.await(2, TimeUnit.SECONDS))
        } finally {
            slot.close()
        }
    }

    @Test
    fun `empty polls expose Scribe partials without transmitting spurious audio`() = runBlocking {
        val slot = slot(el, false)
        val frames = AtomicInteger()
        listen(object : ScribeServer() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (commit(text)) {
                    webSocket.send("""{"message_type":"committed_transcript","text":"Final."}""")
                } else if (frames.incrementAndGet() == 1) {
                    webSocket.send("""{"message_type":"partial_transcript","text":"Part"}""")
                }
            }
        })
        slot.startStream()
        try {
            slot.accept(samples)
            awaitDraft(slot, "Part")
            assertEquals("Final.", slot.finishSegment())
            assertEquals(1, frames.get())
            assertEquals("", slot.accept(floatArrayOf()))
        } finally {
            slot.close()
        }
    }

    @Test
    fun `Scribe does not upload before session started and audits zero if readiness never arrives`() {
        val slot = slot(el, false, timeout = 300)
        listen(Peer())
        assertThrows(ProviderTransportException::class.java) { runBlocking { slot.transcribe(samples, null) } }
        assertEquals(0L, gateway.records().single().bytesOut)
    }

    @Test
    fun `Scribe keeps committed words without guessing when delayed diarization is unavailable`() = runBlocking {
        val slot = slot(el, true, timeout = 350)
        listen(object : ScribeServer() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (commit(text)) webSocket.send(
                    """{"message_type":"committed_transcript","text":"Exact.","segment_index":2}"""
                )
            }
        })
        slot.startStream()
        try {
            slot.accept(samples)
            val line = slot.finishTurns(SpeechSpan("x", Stream.ME, 10, 13, 3)).single()
            assertEquals("Exact.", line.text)
            assertEquals(null, line.providerSpeaker)
        } finally {
            slot.close()
        }
    }

    @Test
    fun `Deepgram zero-duration flush at the next boundary preserves untimed words and unblocks the worker`() {
        val slot = slot(dg, true, timeout = 500)
        listen(object : Peer() {
            var index = 0
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!text.contains("Finalize")) return
                val start = index++ * 0.5
                webSocket.send("""{"type":"Results","is_final":true,"start":$start,"duration":0.25,
                    "channel":{"alternatives":[{"transcript":"All $index words",
                    "words":[{"word":"all","start":$start,"end":${start + 0.1},"speaker":0}]}]}}""")
                webSocket.send("""{"type":"Results","is_final":true,"start":$start,"duration":0,
                    "from_finalize":true,"channel":{"alternatives":[{"transcript":""}]}}""")
            }
        })
        slot.startStream()
        try {
            repeat(2) { index ->
                runBlocking {
                    slot.accept(FloatArray(8_000) { 0.25f })
                    val line = slot.finishTurns(SpeechSpan("x", Stream.ME, 0, 8000, 8000)).single()
                    assertEquals("All ${index + 1} words", line.text)
                    assertEquals(null, line.providerSpeaker)
                }
            }
        } finally {
            slot.close()
        }
    }

    @Test
    fun `Deepgram zero duration final words at a new window origin survive the stale frame check`() {
        val slot = slot(dg, true, timeout = 600)
        listen(object : Peer() {
            var index = 0
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!text.contains("Finalize")) return
                val start = index++ * 0.5
                if (index > 1) {
                    webSocket.send("""{"type":"Results","is_final":true,"start":0,"duration":0.5,
                        "channel":{"alternatives":[{"transcript":"old words"}]}}""")
                }
                webSocket.send("""{"type":"Results","is_final":true,"start":$start,"duration":0,
                    "from_finalize":true,"channel":{"alternatives":[{"transcript":"Utterance $index"}]}}""")
            }
        })
        slot.startStream()
        try {
            runBlocking {
                repeat(2) { index ->
                    slot.accept(FloatArray(8_000) { 0.15f })
                    assertEquals("Utterance ${index + 1}", slot.finishSegment())
                }
            }
        } finally {
            slot.close()
        }
    }

    @Test
    fun `the optional Deepgram flush acknowledgment may be absent after an already final result`() {
        val slot = slot(dg, false, timeout = 400)
        listen(object : Peer() {
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                webSocket.send("""{"type":"Results","is_final":true,"speech_final":true,
                    "start":0,"duration":0.24,"channel":{"alternatives":[{"transcript":"Done."}]}}""")
            }
        })
        assertEquals("Done.", runBlocking { slot.transcribe(FloatArray(4096) { 0.1f }, null) })
    }

    @Test
    fun `Scribe idle silence advances the socket clock but never shifts the recording tape`() = runBlocking {
        val slot = slot(el, true, tick = 60)
        val heartbeat = CountDownLatch(1)
        listen(object : ScribeServer() {
            var idleSamples = 0
            var first = -1
            override fun onMessage(webSocket: WebSocket, text: String) {
                val packet = JsonParser.parseString(text).asJsonObject
                val raw = Base64.getDecoder().decode(packet["audio_base_64"].asString)
                when {
                    commit(text) -> {
                        val origin = first / 16000.0
                        webSocket.send("""{"message_type":"committed_transcript","text":"Now.","segment_index":0}""")
                        webSocket.send("""{"message_type":"diarized_transcript","text":"Now.","segment_index":0,
                            "words":[{"type":"word","text":"Now.","speaker_id":"speaker_0",
                            "start":${origin + 0.05},"end":${origin + 0.1}}]}""")
                    }
                    raw.isNotEmpty() && raw.all { it == 0.toByte() } -> {
                        idleSamples += raw.size / 2
                        heartbeat.countDown()
                    }
                    else -> first = idleSamples
                }
            }
        })
        slot.startStream()
        try {
            assertTrue(heartbeat.await(2, TimeUnit.SECONDS))
            slot.accept(FloatArray(4096) { 0.15f })
            val line = slot.finishTurns(SpeechSpan("bound", Stream.THEM, 10_000, 14_096, 4096)).single()
            assertEquals(10_800L until 11_600L, line.span.sampleRange())
            assertEquals(0, line.providerSpeaker)
        } finally {
            slot.close()
        }
    }

    private open class Peer : WebSocketListener() {
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }
    }

    private open inner class ScribeServer : Peer() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send(ready)
        }
    }

    private fun commit(text: String) = JsonParser.parseString(text).asJsonObject["commit"].asBoolean

    private fun merge(from: Int, to: Int) =
        """{"message_type":"speakers_merged","from_speaker_id":"speaker_$from","to_speaker_id":"speaker_$to"}"""
}
