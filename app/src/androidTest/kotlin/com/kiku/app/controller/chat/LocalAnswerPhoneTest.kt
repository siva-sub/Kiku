package com.kiku.app.controller.chat

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.BuildConfig
import com.kiku.app.KikuControllerHost
import com.kiku.app.controller.AppEnvironment
import com.kiku.app.controller.ChatProgress
import com.kiku.app.controller.MeetingEvidence
import com.kiku.app.controller.ModelUiState
import com.kiku.app.controller.ProviderActions
import com.kiku.app.controller.TextRuntimes
import com.kiku.app.controller.suggestionBudget
import com.kiku.app.models.OfflineSpeech
import com.kiku.core.Evidence
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.chat.ChatBudget
import com.kiku.pipeline.chat.ChatStore
import com.kiku.pipeline.chat.ChatTurnResult
import com.kiku.pipeline.chat.GroundedChatEngine
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.ThinkingLevel
import com.kiku.pipeline.query.GateScoreInput
import com.kiku.pipeline.query.GroundedIntent
import com.kiku.pipeline.query.GroundedQueryEngine
import com.kiku.pipeline.query.LlmGateScorer
import com.kiku.pipeline.query.QueryIntent
import com.kiku.pipeline.query.QueryOutcome
import com.kiku.pipeline.query.QueryRequest
import com.kiku.pipeline.query.RetrievedEvidence
import com.kiku.pipeline.query.Retriever
import com.kiku.pipeline.session.NotesStore
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.suggest.ConversationState
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in, isolated Full debug install. Only timings, result types and evidence checks leave this test. */
@RunWith(AndroidJUnit4::class)
class LocalAnswerPhoneTest {
    private val question = "When is the Atlas launch?"
    private val lines = List(12) { index ->
        val text = when (index) {
            8 -> "The Atlas launch is scheduled for May twelfth."
            else -> "The engineering team will review the remaining deployment tasks after lunch."
        }
        Utterance("line-$index", "fixture", Stream.ME, SpeakerLabel.Local(1), text,
            startMs = 4000L * index, endMs = 4000L * index + 3000)
    }

    @Test fun citedAnswers() = runBlocking(Dispatchers.IO) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(InstrumentationRegistry.getArguments().getString("kiku.answers") == "1")
        check(BuildConfig.DEBUG && BuildConfig.OFFLINE_EDITION == "full")
        check(context.packageName != "com.kiku.app.offline.full")
        val controller = checkNotNull(KikuControllerHost.controllerOrNull())
        withTimeout(240_000L) {
            controller.state.first { state ->
                check(state.models.none { it.state is ModelUiState.Failed })
                state.models.size == OfflineSpeech.packs(true).size && state.models.all { it.installed }
            }
        }
        val env = AppEnvironment(context.applicationContext)
        val folder = File(context.cacheDir, "answers-${UUID.randomUUID()}")
        val rows = mutableListOf<String>()
        try {
            check(listOf(Role.CHAT, Role.SUGGESTIONS).all {
                env.gateway.selected(it).providerClass == ProviderClass.ON_DEVICE
            })
            TextRuntimes(env, ProviderActions(env)).use { runtime ->
                chat(folder, runtime, rows)
                ask(runtime, rows)
                liveGate(runtime, rows)
            }
        } finally {
            File(context.filesDir, "answer-times.txt").writeText(rows.joinToString("\n"))
            folder.deleteRecursively()
            env.scope.cancel()
            env.models.close()
        }
        check(rows.size == 5 && rows.all { it.endsWith("pass") }) { rows.joinToString(";") }
    }

    private suspend fun chat(folder: File, runtime: TextRuntimes, rows: MutableList<String>) {
        val store = SessionStore(File(folder, "sessions"))
        store.writeMeeting(SessionMeta("fixture", 1000, 51_000, phase = SessionPhase.DONE),
            "Launch planning", null, lines)
        lines.forEach { check(store.append(SessionEvent.Heard(it))) }
        val slot = ChatGeneratorSlot()
        val engine = GroundedChatEngine(ChatStore(File(folder, "chat")), store, NotesStore(store), slot,
            budget = ChatBudget())
        val id = engine.createConversation(ChatScope.AllActive).id
        repeat(2) {
            val start = SystemClock.elapsedRealtime()
            val turn = (engine.prepare(id, question) as ChatTurnResult.Started).turn
            val stages = mutableListOf<ChatProgress>()
            slot.use(GrammarChatGenerator(runtime.chatGenerator(id), turn.request) { stages += it })
            val answer = (engine.answer(turn, LOCAL_CHAT_DEADLINE_MS) as ChatTurnResult.Finished)
                .turn.assistantMessage
            val observed = stages.toList()
            check(observed == listOf(ChatProgress.READING, ChatProgress.WRITING, ChatProgress.CHECKING)) {
                "Unexpected native progress stages: $observed"
            }
            val hasFact = answer.citations.any { it.excerpt.contains("May twelfth") }
            val pass = answer.status == ChatMessageStatus.ANSWERED && isCorrect(answer.text) && hasFact
            val result = if (isCorrect(answer.text)) "correct" else "incorrect"
            val cite = if (hasFact) "grounded" else "wrong_source"
            rows += "chat ${SystemClock.elapsedRealtime() - start} ${answer.status} $result $cite " +
                if (pass) "pass" else "fail"
        }
    }

    private suspend fun ask(runtime: TextRuntimes, rows: MutableList<String>) {
        val evidence = MeetingEvidence("fixture", lines, object : Retriever {
            override suspend fun retrieve(query: String, limit: Int, minScore: Double) = emptyList<Evidence>()
        })
        repeat(2) {
            val start = SystemClock.elapsedRealtime()
            val engine = GroundedQueryEngine(evidence, runtime.queryGenerator("fixture"), transcript = evidence,
                budget = suggestionBudget(false, ThinkingLevel.OFF, automatic = false))
            val answer = engine.query(QueryRequest(QueryIntent.ASK, question, transcriptWindow = lines.map { it.id }))
            val pass = answer is QueryOutcome.Answered && isCorrect(answer.result.text) &&
                answer.result.evidence.any { it.text.contains("May twelfth") }
            rows += "ask ${SystemClock.elapsedRealtime() - start} ${answer.javaClass.simpleName} " +
                if (pass) "pass" else "fail"
        }
    }

    private suspend fun liveGate(runtime: TextRuntimes, rows: MutableList<String>) {
        val budget = suggestionBudget(false, ThinkingLevel.OFF, automatic = true)
        val started = SystemClock.elapsedRealtime()
        val generator = runtime.queryGenerator("fixture")
        val scorer = LlmGateScorer(generator, budget.gateMaxTokens, budget.gateDeadlineMs, budget.localDecoding)
        val passage = Evidence("Meeting", "Planning", lines[8].text, 1.0, "turn-9")
        val input = GateScoreInput(QueryRequest(QueryIntent.ASK, question), GroundedIntent.SURFACE, question,
            listOf(RetrievedEvidence("turn-9", passage)), ConversationState(), "launch date")
        val valid = scorer.assess(input) != null
        rows += "gate ${SystemClock.elapsedRealtime() - started} scores " + if (valid) "pass" else "fail"
    }

    private fun isCorrect(text: String) = text.contains("May", ignoreCase = true) &&
        (text.contains("12") || text.contains("twelfth", ignoreCase = true))
}
