package com.kiku.app.controller

import com.kiku.app.specialists.SpecialistStore
import com.kiku.ml.text.CleanupGenerator
import com.kiku.ml.text.HorizonPunctuator
import com.kiku.ml.text.TextFailure
import com.kiku.ml.text.TextGenerationException
import com.kiku.pipeline.session.CleanupPass
import com.kiku.pipeline.session.CleanupPreview
import com.kiku.pipeline.session.CleanupRequest
import com.kiku.pipeline.session.TranscriptHistory
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

interface TranscriptCleanupActions {
    /** The caller owns cancellation. Progress is reported on the inference worker, one turn at a time. */
    suspend fun preview(sessionId: String, request: CleanupRequest, progress: (Int, Int) -> Unit): CleanupPreview
    suspend fun save(preview: CleanupPreview, approved: Set<String>)
}

private fun TextGenerationException.reviewFailure(model: String): String = when (failure) {
    TextFailure.DEADLINE -> "$model timed out. Try again when your device is less busy."
    TextFailure.MODEL_FILE_MISSING, TextFailure.MODEL_SIZE_MISMATCH ->
        "$model files need to be verified. Check the specialist pack in Settings → Models."
    TextFailure.MODEL_LOAD_FAILED, TextFailure.CONTEXT_INIT_FAILED, TextFailure.BACKEND_INIT_FAILED ->
        "$model could not start. Close other large apps and retry. The transcript is unchanged."
    else -> "$model stopped before the preview was ready. The transcript is unchanged."
}

/** Only these content-free failures are safe to show to the reader. Never surface native or file errors. */
internal class CleanupUnavailable(val reason: String, cause: Throwable? = null) : IllegalStateException(reason, cause)

/**
 * A single text slot bounds native sessions across diagnostics, chat, notes and transcript review.
 * All file access, model open/close, inference and journal projection run on named IO coroutines.
 */
internal class OfflineCleanupActions(
    private val env: AppEnvironment,
    private val sessions: SessionActions,
    private val texts: TextRuntimes
) : TranscriptCleanupActions {
    private val history = TranscriptHistory(env.store)

    override suspend fun preview(
        sessionId: String,
        request: CleanupRequest,
        progress: (Int, Int) -> Unit
    ): CleanupPreview = withContext(Dispatchers.IO + CoroutineName("kiku-transcript-preview")) {
        checkReady(sessionId)
        if (env.modelLane.busy) progress(0, -1)
        env.withModelStage(ModelStage.CLEANUP) {
            checkReady(sessionId)
            progress(0, 0)
            try {
                review(sessionId, request, progress)
            } catch (error: TextGenerationException) {
                throw CleanupUnavailable(error.reviewFailure(request.pass.label), error)
            }
        }
    }

    private suspend fun review(
        sessionId: String, request: CleanupRequest, progress: (Int, Int) -> Unit
    ): CleanupPreview {
        check(env.store.isActive(sessionId))
        val files = verifiedFiles(request.pass)
        return texts.withDiagnosticSlot {
            currentCoroutineContext().ensureActive()
            checkReady(sessionId)
            val bytes = files.sumOf { it.length() }
            val slot = when (val admission = RuntimeBudget.specialist(env, bytes)) {
                is RuntimeAdmission.Granted -> admission.reservation
                is RuntimeAdmission.Refused -> throw CleanupUnavailable(admission.reason)
            }
            slot.use {
                when (request.pass) {
                    CleanupPass.HORIZON -> HorizonPunctuator(files.first(), files.last()).use { model ->
                        history.previewCleanup(sessionId, request, progress) { text, _ ->
                            checkReady(sessionId)
                            runInterruptible { model.punctuate(text) }
                        }
                    }
                    CleanupPass.SPOKENLY, CleanupPass.LECTIO -> {
                        val generator = if (request.pass == CleanupPass.LECTIO) {
                            CleanupGenerator.lectio(files.first(), files.last())
                        } else CleanupGenerator.spokenly(files.single())
                        generator.use { model ->
                            history.previewCleanup(sessionId, request, progress) { text, vocabulary ->
                                checkReady(sessionId)
                                model.cleanForReview(text, vocabulary)
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun verifiedFiles(pass: CleanupPass): List<File> {
        val store = SpecialistStore(env.context)
        val ids = when (pass) {
            CleanupPass.SPOKENLY -> listOf("spokenly")
            CleanupPass.HORIZON -> listOf("horizon", "tokenizer")
            CleanupPass.LECTIO -> listOf("qwen35", "lectio")
        }
        return try {
            ids.map { store.requireFile(it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IllegalStateException) {
            throw CleanupUnavailable("Import the verified specialist pack in Settings → Models, then try again.")
        }
    }

    override suspend fun save(preview: CleanupPreview, approved: Set<String>) {
        withContext(Dispatchers.IO + CoroutineName("kiku-transcript-cleanup-save")) {
            val id = preview.sessionId
            checkReady(id)
            sessions.flushMyNotes(id)
            val context = currentCoroutineContext()
            synchronized(env.store) {
                context.ensureActive()
                checkReady(id)
                history.acceptCleanup(preview, approved)
            }
            sessions.reloadIfOpen(id)
            sessions.refresh()
            env.update { it.copy(status = "${preview.pass.label} version saved · restore in Transcript versions") }
        }
    }

    private fun checkReady(id: String) {
        val state = env.snapshot.value
        val audioBusy = RuntimeBudget.anyCaptureActive(env) || state.importingAudio || state.reprocessing

        if (!state.aiEnabled || state.document?.id != id) throw CleanupUnavailable("Open a meeting with AI enabled.")
        if (audioBusy) throw CleanupUnavailable("Finish recording or transcription before cleaning up text.")
    }
}
