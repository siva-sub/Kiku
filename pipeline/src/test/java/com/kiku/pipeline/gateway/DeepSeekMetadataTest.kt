package com.kiku.pipeline.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.notes.NoteTemplates
import com.kiku.pipeline.notes.NotesGenerator
import com.kiku.pipeline.notes.NotesOutcome
import com.kiku.pipeline.notes.NotesRung
import com.kiku.pipeline.session.MeetingEditor
import com.kiku.pipeline.session.MeetingFile
import com.kiku.pipeline.session.NotesStore
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.session.displayTags
import com.kiku.pipeline.text.ScriptedTextGenerator
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

/** Only the socket destination is replaced: route, consent, JSON mode, codec and notes validation are real. */
class DeepSeekMetadataTest {
    @get:Rule val tmp = TemporaryFolder()
    private val endpoint = "https://api.deepseek.com/v1"
    private val model = "deepseek-v4-flash"
    private val id = "private-meeting"
    private val task = "Maya will send the cost breakdown by Friday."
    private val turn = Utterance("private-turn", id, Stream.ME, SpeakerLabel.You, "private raw text",
        correctedText = "We approved the Singapore solar pilot for July. $task", startMs = 200, endMs = 900)

    @Test fun `one consented notes call titles and tags the saved meeting without leaking personal notes`() {
        MockWebServer().use { server ->
            val client = object : OpenAiCompatibleClient(readTimeoutMs = 2_000) {
                override fun networkConnection(target: URL): HttpURLConnection {
                    assertEquals("$endpoint/chat/completions", target.toString())
                    return server.url(target.file).toUrl().openConnection(Proxy.NO_PROXY) as HttpURLConnection
                }
            }
            val gateway = ProviderGateway(InMemoryProviderConfigStore(), InMemoryProviderSecretStore(), client = client)
            gateway.configure(Role.NOTES, ProviderClass.NETWORK, endpoint, model, "synthetic-key")
            val store = SessionStore(tmp.root)
            val notes = NotesStore(store)
            val hidden = turn.copy(id = "hidden", hiddenByUser = true, correctedText = "private extra")
            val transcript = listOf(turn, hidden)
            transcript.forEach { assertTrue(store.append(SessionEvent.Heard(it))) }
            store.writeMeeting(SessionMeta(id, 0, phase = SessionPhase.DONE), "Meeting", null, transcript)
            notes.saveMyNotes(id, "private memo")
            val input = MeetingEditor(store).snapshot(id)
            val remote = ScriptedTextGenerator { request ->
                val result = gateway.chat(Role.NOTES, id, request.system, request.prompt, request.maxTokens,
                    structuredNotes = request.structuredNotes)
                ScriptedTextGenerator.answer(result.text)
            }
            val generator = NotesGenerator(listOf(NotesRung("gateway:network", remote)),
                maxTokensPerChunk = 1_000, deadlineMsPerChunk = 150_000)
            fun generate() = runBlocking {
                generator.generate(input.transcript, NoteTemplates.generic, notes.read(id).myNotes, input.participants)
            }
            server.enqueue(MockResponse().setBody(reply()))
            server.start()
            gateway.grant(Role.NOTES, "different-meeting", 0)
            assertTrue(generate().outcome is NotesOutcome.TranscriptOnly)
            assertEquals(0, server.requestCount)
            val preview = requireNotNull(gateway.consentRequest(Role.NOTES, 100, "[excerpt]"))
            gateway.grant(preview, id)
            val result = generate()
            assertEquals(NotesOutcome.Generated("gateway:network"), result.outcome)
            assertEquals(1, server.requestCount)
            val request = server.takeRequest()
            assertEquals("Bearer synthetic-key", request.getHeader("Authorization"))
            val body = JsonParser.parseString(request.body.readUtf8()).asJsonObject
            assertEquals(model, body["model"].asString)
            assertEquals("json_object", body.getAsJsonObject("response_format")["type"].asString)
            val messages = body.getAsJsonArray("messages")
            val system = messages.first().asJsonObject["content"].asString
            assertTrue(system.contains("\"title\""))
            assertTrue(system.contains("\"tags\""))
            assertFalse(messages.toString().contains("private"))
            assertTrue(messages.toString().contains(turn.displayText))
            assertEquals(Role.NOTES, gateway.auditRecordsFor(id).single().role)
            notes.append(id, requireNotNull(result.version), result.metadata)
            val reloaded = SessionStore(tmp.root)
            val summary = reloaded.list().single()
            assertEquals("Singapore pilot approval", summary.title)
            assertTrue(summary.fileName.endsWith("-singapore-pilot-approval.md"))
            assertEquals(listOf("Singapore", "Pilot"), summary.tags)
            val parsed = MeetingFile.parse(requireNotNull(reloaded.fileFor(id)).readText())
            assertEquals(summary.title, parsed.title)
            assertEquals(summary.title, parsed.frontmatter["title"])
            assertEquals(summary.tags, parsed.displayTags())
            assertFalse("Maya" in parsed.participants)
            val saved = NotesStore(reloaded).read(id)
            val version = requireNotNull(saved.current)
            assertEquals(listOf(turn.id, turn.id), version.bullets.map { it.citations.single().utteranceId })
            assertEquals(task, version.actionItems.single().task)
            assertEquals(null, version.actionItems.single().owner)
            assertEquals("private memo", saved.myNotes)
            gateway.revokeAiConsent()
            assertTrue(generate().outcome is NotesOutcome.TranscriptOnly)
            assertEquals(1, server.requestCount)
        }
    }

    private fun reply(): String {
        val message = JsonObject().apply {
            addProperty("role", "assistant")
            addProperty("reasoning_content", "private reasoning")
            addProperty("content", """{"notes":[{"section":"Decisions","text":"Pilot approved","cites":["u1"]},
                {"section":"Action Items","text":"$task","cites":["u1"],"owner":"Maya","due":null}],
                "title":"Singapore pilot approval","tags":["#Singapore","Pilot","pilot"]}""")
        }
        return """{"choices":[{"finish_reason":"stop","message":$message}]}"""
    }
}
