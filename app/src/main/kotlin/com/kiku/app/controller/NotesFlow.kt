// Model, file and native boundaries throw runtime exceptions that become a named UI outcome.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.controller

import com.kiku.app.controller.TextRuntimes.NotesPlan
import com.kiku.core.DerivedTitle
import com.kiku.core.SessionMeta
import com.kiku.core.TitleSource
import com.kiku.core.Utterance
import com.kiku.pipeline.gateway.ThinkingLevel
import com.kiku.pipeline.gateway.ThinkingOverride
import com.kiku.pipeline.meeting.TitleDeriver
import com.kiku.pipeline.meeting.TitleTopicExtractor
import com.kiku.pipeline.notes.NoteTemplates
import com.kiku.pipeline.notes.NotesGenerator
import com.kiku.pipeline.notes.NotesOutcome
import com.kiku.pipeline.notes.NotesResult
import com.kiku.pipeline.session.SessionStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/** Recheck on the IO worker before each notes chunk and after any provider consent wait. */
internal fun SessionStore.canGenerateNotes(id: String, state: AppSnapshot): Boolean =
    state.aiEnabled && state.liveSessionId != id && isActive(id)

/**
 * One notes generation run (ADR-0010/0027) with a single cancellable job.
 *
 * The previous result is passed back so edited bullets survive regeneration, and persisted action items are
 * reloaded because `NoteBullet` cannot carry an owner or due date. The title is derived here, after the
 * transcript and the participants exist, and a manual title always wins.
 */
internal class NotesFlow(
    private val env: AppEnvironment,
    private val sessions: SessionActions,
    private val texts: TextRuntimes
) {
    private var job: Job? = null
    private var owner: String? = null
    private var automatic = false
    val autoRunning: Boolean @Synchronized get() = automatic && job?.isActive == true

    private fun skipAutomatic(auto: Boolean) = auto && (job?.isActive == true || !env.snapshot.value.autoNotes)

    @Synchronized fun yieldAuto() {
        if (autoRunning) cancel()
    }
    private val runs = AtomicInteger(0)

    @Synchronized
    fun generate(
        sessionId: String, templateId: String, thinking: ThinkingLevel? = null, auto: Boolean = false
    ): Job? {
        if (skipAutomatic(auto)) return null
        if (!env.snapshot.value.aiEnabled) return null
        refusal(sessionId)?.let { message ->
            env.update { if (it.aiEnabled) it.copy(notesProgress = null, error = message) else it }
            return null
        }
        val previous = job
        previous?.cancel()
        val run = runs.incrementAndGet()
        val context = Dispatchers.IO + CoroutineName("kiku-notes") + ThinkingOverride(thinking)
        val created = env.scope.launch(context) {
            fun stopped() = !isActive || runs.get() != run || !env.store.canGenerateNotes(sessionId, env.snapshot.value)
            previous?.cancelAndJoin()
            try {
                if (!stopped()) {
                    val message = if (env.modelLane.busy) "Notes queued · waiting for the current model…"
                        else "Preparing notes…"
                    publish(run) { it.copy(notesProgress = message, error = null) }
                    env.withModelStage(ModelStage.NOTES) {
                        if (!stopped()) runNotes(run, sessionId, templateId, ::stopped)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                publish(run) { it.copy(error = "Could not prepare the notes model. Try again.") }
            } finally {
                publish(run) { it.copy(notesProgress = null) }
            }
        }
        automatic = auto
        job = created
        owner = sessionId
        return created
    }

    private suspend fun runNotes(run: Int, sessionId: String, templateId: String, stopped: () -> Boolean) {
        publish(run) { it.copy(notesProgress = "Preparing notes…", error = null) }
        val plan = try {
            // The reader's debounced save may still be in flight; regenerate from the text they can see.
            sessions.flushMyNotes(sessionId)
            if (stopped()) return
            texts.notesPlan(sessionId)
        } catch (cancelledRun: CancellationException) {
            throw cancelledRun
        } catch (error: Exception) {
            publish(run) { it.copy(notesProgress = null, error = "Notes engine unavailable: ${error.describe()}") }
            return
        }
        try {
            if (stopped()) return
            val input = com.kiku.pipeline.session.MeetingEditor(env.store).snapshot(sessionId)
            val transcript = input.transcript
            check(transcript.all { it.sessionId == sessionId }) { "Transcript belongs to another meeting" }
            if (transcript.isEmpty()) {
                publish(run) { it.copy(notesProgress = null, error = "There is no transcript to summarise") }
                return
            }
            val stored = env.notes.read(sessionId)
            val meta = env.store.metadata(sessionId)
            val participants = input.participants
            val names = participants.filterNot { it in setOf("You", "You?", "Them", "Unknown") ||
                it.startsWith("Speaker ") }
            // Derive and apply the title before the model runs: a notes failure must not strand "Meeting".
            val title = deriveTitle(meta, names, transcript)
            if (stopped()) return
            applyTitle(run, sessionId, title)
            plan.rungs.firstOrNull()?.generator?.useAdapter("tidy")
            val result = NotesGenerator(
                plan.rungs,
                maxTokensPerChunk = 1_000,
                // Allow the transport's connect + read timeouts to elapse even for reasoning providers.
                deadlineMsPerChunk = deadline(plan)
            ).generate(
                transcript = transcript,
                template = NoteTemplates.byId(templateId) ?: NoteTemplates.generic,
                myNotes = stored.myNotes,
                participants = participants,
                previous = stored.current,
                previousActionItems = NotesPersistence.readActionItems(env.store, sessionId),
                onProgress = { progress ->
                    publish(run) {
                        it.copy(
                            notesProgress = "Summarising ${progress.completedChunks} of " +
                                "${progress.totalChunks} chunks (${progress.engineId})"
                        )
                    }
                },
                shouldCancel = stopped
            )
            if (result.outcome == NotesOutcome.Cancelled || stopped()) {
                publish(run) { it.copy(status = "Notes generation cancelled") }
                return
            }
            NotesPersistence.persist(env, sessionId, result, title, plan.unavailableReason)
            sessions.reloadIfOpen(sessionId)
            sessions.refresh()
            publish(run) {
                it.copy(
                    notesProgress = null,
                    status = notesStatus(result, plan.unavailableReason),
                    error = null
                )
            }
        } catch (cancelledRun: CancellationException) {
            throw cancelledRun
        } catch (error: Exception) {
            publish(run) { it.copy(notesProgress = null, error = "Notes failed: ${error.describe()}") }
        } finally {
            plan.close()
        }
    }

    private fun refusal(sessionId: String): String? = when {
        env.enrolmentActive.get() -> "Notes cannot run while speaker enrolment owns the microphone"
        env.snapshot.value.liveSessionId == sessionId ->
            "Notes cannot be generated while this meeting is still recording; stop it first"
        RuntimeBudget.anyCaptureActive(env) -> "Finish voice capture before generating notes"
        else -> null
    }

    @Synchronized
    fun cancelFor(sessionId: String) {
        if (owner == sessionId && job?.isActive == true) cancel()
    }

    @Synchronized
    fun cancel() {
        val running = job?.isActive == true
        runs.incrementAndGet()
        job?.cancel()
        texts.cancelNotes()
        env.update {
            if (it.aiEnabled && running) it.copy(notesProgress = null, status = "Notes generation cancelled")
            else it.copy(notesProgress = null)
        }
    }

    private fun publish(run: Int, block: (AppSnapshot) -> AppSnapshot) {
        env.update { if (it.aiEnabled && runs.get() == run) block(it) else it }
    }

    private fun applyTitle(run: Int, sessionId: String, title: DerivedTitle) {
        val warning = runCatching { NotesPersistence.applyTitle(env.store, sessionId, title) }
            .getOrElse { "The title could not be updated" }
        warning?.let { message -> publish(run) { it.copy(error = message) } }
    }

    private fun deriveTitle(
        meta: SessionMeta?,
        participants: List<String>,
        transcript: List<Utterance>
    ): DerivedTitle {
        // The most recent live topic may belong to another meeting. Use only this meeting's own title and turns.
        meta?.title?.let {
            if (it.source == TitleSource.USER || it.source == TitleSource.CALENDAR || it.source == TitleSource.TOPIC) {
                return it
            }
        }
        return TitleDeriver.derive(
            TitleDeriver.Inputs(
                transcriptTopic = TitleTopicExtractor.from(transcript, exclude = participants.toSet()),
                participants = participants
            )
        )
    }

    // Per-chunk upper bound. Native calls remain cancellable, including warm-up on the larger model.
    private fun deadline(plan: NotesPlan): Long = when {
        plan.rungs.any { it.external } -> 150_000L
        plan.rungs.any { it.generator.providerId == com.kiku.ml.text.GemmaNotesGenerator.ID } -> 360_000L
        else -> 120_000L
    }

    private fun notesStatus(result: NotesResult, unavailableReason: String?): String {
        val base = when (val outcome = result.outcome) {
            is NotesOutcome.Generated -> "Notes generated with ${outcome.engineId}"
            is NotesOutcome.TranscriptOnly -> listOfNotNull(
                "Notes weren't generated on this device — transcript is saved",
                outcome.reason,
                unavailableReason
            ).joinToString(": ")
            NotesOutcome.Cancelled -> "Notes generation cancelled"
        }
        val failed = result.stats.attempts.filter { !it.success }
        if (failed.isEmpty()) return base
        return "$base; ${failed.joinToString { attempt -> "${attempt.engineId} failed: ${attempt.reason}" }}"
    }
}
