package com.kiku.app.controller

import com.kiku.core.Evidence
import com.kiku.core.Perspective
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.SuggestionKind
import com.kiku.core.Utterance
import com.kiku.pipeline.gateway.ChatPayload
import com.kiku.pipeline.gateway.ChatResult
import com.kiku.pipeline.gateway.ClientResult
import com.kiku.pipeline.gateway.InMemoryProviderConfigStore
import com.kiku.pipeline.gateway.InMemoryProviderSecretStore
import com.kiku.pipeline.gateway.OnChatConnect
import com.kiku.pipeline.gateway.OpenAiCompatibleClient
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderGateway
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.ThinkingLevel
import com.kiku.pipeline.query.GroundedQueryEngine
import com.kiku.pipeline.query.LlmGateScorer
import com.kiku.pipeline.query.Retriever
import com.kiku.pipeline.query.TranscriptAccess
import com.kiku.pipeline.suggest.LiveSuggestionEngine
import com.kiku.pipeline.suggest.SuggestionOutcome
import com.kiku.pipeline.text.GeneratedText
import com.kiku.pipeline.text.GenerationRequest
import com.kiku.pipeline.text.TextGenerator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fictional meeting, real gate and citation checks. The provider client never opens a socket. */
class PromptChainTest {
    private val blocker = Utterance("u1", "meeting", Stream.THEM, SpeakerLabel.Them, "private raw text",
        startMs = 0, endMs = 3_000, correctedText = "Security blocked release until the external audit is signed.")
    private val nextMove = "Who can confirm the external audit sign-off before we commit to Friday?"

    @Test
    fun `an unverified mic question gets a cited next move without assuming the reader spoke`() = runBlocking {
        verifyNextMove(Stream.ME)
    }

    @Test
    fun `a remote decision question can cite the blocker alongside a document`() = runBlocking {
        verifyNextMove(Stream.THEM, listOf(Evidence("guide", "Shipping", "Ship on Friday.", 0.8, "k1")))
    }

    private suspend fun verifyNextMove(stream: Stream, sources: List<Evidence> = emptyList()) {
        val speaker = if (stream == Stream.ME) SpeakerLabel.You else SpeakerLabel.Them
        val question = Utterance("u2", "meeting", stream, speaker, "Can we still ship Friday?",
            startMs = 4_000, endMs = 5_000)
        val turns = mutableListOf(blocker)
        val knowledge = object : Retriever {
            override suspend fun retrieve(query: String, limit: Int, minScore: Double) = sources
        }
        val evidence = object : Retriever, TranscriptAccess {
            private fun snapshot() = MeetingEvidence("meeting", turns, knowledge)
            override suspend fun retrieve(query: String, limit: Int, minScore: Double) =
                snapshot().retrieve(query, limit, minScore)
            override fun byIds(ids: List<String>) = snapshot().byIds(ids)
        }
        val client = DeepSeekReplay(nextMove)
        val gateway = ProviderGateway(InMemoryProviderConfigStore(), InMemoryProviderSecretStore(), client = client)
        gateway.configure(Role.SUGGESTIONS, ProviderClass.NETWORK, "https://api.deepseek.com/v1",
            "deepseek-v4-flash", "synthetic-key")
        gateway.grant(Role.SUGGESTIONS, "meeting", 0)
        val generator = Suggestions(gateway)
        val budget = suggestionBudget(true, ThinkingLevel.OFF, automatic = true)
        val query = GroundedQueryEngine(retriever = evidence, transcript = evidence, generator = generator,
            budget = budget, gateScorer = LlmGateScorer(generator, budget.gateMaxTokens, budget.gateDeadlineMs))
        val live = LiveSuggestionEngine(query, evidence, window = { turns.map { it.id } })
        assertTrue(live.onUtterance(blocker) is SuggestionOutcome.Suppressed)
        assertFalse(client.calls.single().prompt.contains(question.displayText))

        turns += blocker.copy(id = "hidden", hiddenByUser = true, correctedText = "private note")
        turns += blocker.copy(id = "foreign", sessionId = "other", correctedText = "private meeting")
        turns += question

        val outcome = live.onUtterance(question)
        assertEquals(3, client.calls.size)
        val (_, gate, answer) = client.calls
        assertEquals(160, gate.maxTokens)
        assertTrue(gate.prompt.startsWith("TRIGGER: SURFACE"))
        assertTrue(answer.prompt.startsWith("INTENT: SURFACE"))
        listOf(gate, answer).forEach {
            val passages = it.prompt.substringAfter("EVIDENCE:").substringBefore("TRANSCRIPT WINDOW:")
            assertTrue(passages.contains("[turn-1]"))
            assertTrue(passages.contains(blocker.displayText))
            sources.forEach { source -> assertTrue(passages.contains(source.text)) }
            assertTrue(it.prompt.contains(question.displayText))
            assertFalse(it.prompt.contains("private"))
            assertFalse(it.prompt.contains("The reader spoke"))
        }
        assertEquals(3, gateway.auditRecordsFor("meeting").size)
        assertTrue(outcome.toString(), outcome is SuggestionOutcome.Answered)
        val card = (outcome as SuggestionOutcome.Answered).suggestion
        assertEquals(SuggestionKind.SURFACE, card.kind)
        assertEquals(Perspective.AMBIENT, card.perspective)
        assertEquals(question.id, card.subjectUtteranceId)
        assertEquals(nextMove, card.text)
        assertEquals(listOf(blocker.displayText, question.displayText), card.evidence.map { it.text })
        assertEquals(0.93, card.decision.helpfulness, 0.0001)
    }

    private class Suggestions(private val gateway: ProviderGateway) : TextGenerator {
        override val providerId = gateway.selected(Role.SUGGESTIONS).id.value
        override suspend fun generate(request: GenerationRequest): GeneratedText {
            val result = gateway.chat(Role.SUGGESTIONS, "meeting", request.system, request.prompt, request.maxTokens)
            return GeneratedText(result.text, providerId, result.completionTokens, durationMs = 350)
        }
        override fun close() = Unit
    }

    private class DeepSeekReplay(private val nextMove: String) : OpenAiCompatibleClient() {
        val calls = mutableListOf<ChatPayload>()
        override fun chat(
            baseUrl: String, apiKey: String, model: String, payload: ChatPayload, providerClass: ProviderClass,
            onConnect: OnChatConnect?
        ): ClientResult<ChatResult> {
            calls += payload
            val response = when (calls.size) {
                1 -> ChatResult("RELEVANCE: 0.88\nHELPFULNESS: 0.75\nTIMING: 0.21\nNOVELTY: 0.65", model, 317, 35)
                2 -> ChatResult("RELEVANCE: 0.97\nHELPFULNESS: 0.93\nTIMING: 0.95\nNOVELTY: 0.87", model, 391, 35)
                else -> ChatResult("STATUS: answered\nANSWER: $nextMove\nCITES: turn-1, turn-2", model, 572, 42)
            }
            check(response.completionTokens <= payload.maxTokens)
            return ClientResult(response, (payload.system + payload.prompt).toByteArray().size.toLong())
        }
    }
}
