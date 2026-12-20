package com.kiku.app.controller

import android.net.Uri
import com.kiku.app.audio.AudioVersion
import com.kiku.app.capture.M4aMuxer
import com.kiku.app.files.AudioImport
import com.kiku.app.files.ImportProgressService
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.pipeline.audio.PcmTape
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderReadiness
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.speechEndpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.UUID

/** A single process-owned reader, even when a second share arrives while the first is saving. */
internal class AudioBatch(
    private val env: AppEnvironment,
    private val sessions: SessionActions,
    private val providers: ProviderActions,
    private val assistance: IntelligenceActions
) {
    private class Batch(val language: MeetingLanguage?, val target: ProviderClass, val replay: Boolean = false) {
        val token = UUID.randomUUID().toString()
        val files = FileQueue<Uri>()
        var worker: Job? = null
        var saved = 0
        var lastSaved: String? = null
        var failures = 0
    }

    private var active: Batch? = null

    @Synchronized fun offer(uris: List<Uri>, language: MeetingLanguage?) {
        if (uris.any { it.scheme != "content" || it.authority.isNullOrEmpty() }) return reject("Choose audio files")
        val previous = active
        if (previous?.replay == true) return reject("Finish the new transcript first")
        val target = env.gateway.selected(Role.ASR).providerClass
        if (previous != null && previous.target != target) return reject("Speech service changed; select again")
        if (previous == null) {
            if (RuntimeBudget.anyCaptureActive(env)) return reject("Finish recording before importing")
            val s = env.snapshot.value
            if (s.modelChecks.runningPackId != null || s.notesProgress != null) return reject("Wait for processing to finish")
            if (target == ProviderClass.ON_DEVICE) {
                SpeechRuntimes(env, providers).readiness()?.let { return reject(it) }
            } else {
                if (target.speechEndpoint == null) return reject("Choose on-device, Deepgram or ElevenLabs for files")
                if (env.gateway.readiness(Role.ASR) != ProviderReadiness.Ready) {
                    return reject("Finish setting up the selected speech provider first")
                }
            }
        }
        if (previous != null && previous.language != language) return reject("Import language changed. Select files again.")
        val batch = previous ?: Batch(language, target)
        val firstId = UUID.randomUUID().toString()
        val accepted = try {
            batch.files.add(uris) {
                if (previous == null) begin(batch, firstId, 1, uris.size - 1)
                ImportProgressService.start(env.context, uris)
            }
        } catch (_: RuntimeException) {
            if (previous == null) reset(batch, false)
            return reject("Could not start in the background. Open Kiku and select the files again.")
        }
        if (!accepted) return reject("Select up to 20 different files not already queued")
        if (previous != null) {
            env.update { it.copy(importRemaining = batch.files.remaining, error = null) }
            return
        }
        active = batch
        batch.worker = env.work("import-audio") { drain(batch, firstId) }.also { worker ->
            worker.invokeOnCompletion { cause -> finished(batch, cause) }
        }
    }

    private fun replayRefusal(id: String, state: AppSnapshot, queued: Boolean): String? = when {
        state.archivedMeetings.any { it.sessionId == id } || id in state.recoverySessionIds ->
            "Choose a completed, unarchived meeting"
        state.modelChecks.runningPackId != null || state.notesProgress != null -> "Finish processing first"
        queued && env.gateway.selected(Role.ASR).providerClass != ProviderClass.ON_DEVICE ->
            "Select on-device speech to process queued meetings"
        else -> null
    }

    @Synchronized fun replay(
        id: String, language: MeetingLanguage?, audio: AudioVersion?, queued: Boolean = false
    ) {
        if (active != null || RuntimeBudget.anyCaptureActive(env)) return reject("Finish the active job first")
        val state = env.snapshot.value
        replayRefusal(id, state, queued)?.let { return reject(it) }
        val original = if (queued) File(env.store.audioDirectory(id), "meeting.m4a")
            else state.document?.takeIf { it.id == id }?.audioFile
            ?: return reject("Saved recording not available")
        val target = if (queued) ProviderClass.ON_DEVICE else env.gateway.selected(Role.ASR).providerClass
        replayUnavailable(target, audio)?.let { return reject(it) }
        val batch = Batch(language, target, replay = true)
        begin(batch, id, 1, 0)
        try {
            ImportProgressService.start(env.context, emptyList())
        } catch (_: RuntimeException) {
            reset(batch, false)
            return reject("Open Kiku to start a new transcript")
        }
        active = batch
        batch.worker = env.work("replay-transcript") {
            sessions.flushMyNotes(id)
            val playback = if (queued) recoveredPlayback(env.store.audioDirectory(id)) ?: original else original
            val selected = if (queued) env.queuedAudio(id, playback) else audio
            TranscriptReplay(env, providers).create(id, playback, target, language, selected)
            DeferredSpeech(env.store.audioDirectory(id)).clear()
            batch.saved++
            batch.lastSaved = id
            sessions.load(id)
        }.also { job -> job.invokeOnCompletion { cause -> finished(batch, cause) } }
    }

    private fun replayUnavailable(target: ProviderClass, audio: AudioVersion?): String? = when {
        target == ProviderClass.ON_DEVICE -> SpeechRuntimes(env, providers).readiness()
        audio != null && audio != AudioVersion.ORIGINAL -> "Choose on-device speech to transcribe a processed copy"
        target.speechEndpoint == null || env.gateway.readiness(Role.ASR) != ProviderReadiness.Ready ->
            "Choose on-device speech or set up Deepgram or ElevenLabs first"
        else -> null
    }

    @Synchronized fun cancel() {
        active?.files?.stop()
        active?.worker?.cancel()
    }

    private fun begin(batch: Batch, id: String, position: Int, waiting: Int) {
        env.startVoiceReview(id)
        env.update { it.copy(phase = SessionPhase.TRANSCRIBING, liveSessionId = id, transcript = emptyList(),
            promptStatus = null, lastDecoder = null,
            navigation = AppNavigation(System.nanoTime(), AppDestination.NOW), importingAudio = true,
            importPosition = position, importRemaining = waiting, importBatchId = batch.token,
            importLanguage = batch.language, reprocessing = batch.replay,
            suggestions = emptyList(), queryMessage = null, provisional = "", finalProgress = 0.0, elapsedMs = 0,
            status = "Opening audio", error = null) }
    }

    private suspend fun drain(batch: Batch, firstId: String) {
        sessions.flushAllMyNotes()
        while (true) {
            currentCoroutineContext().ensureActive()
            val uri = batch.files.next() ?: break
            val id = if (batch.files.position == 1) firstId else UUID.randomUUID().toString()
            synchronized(this) { begin(batch, id, batch.files.position, batch.files.remaining) }
            if (transcribeFile(id, uri, batch.target)) {
                batch.saved++
                batch.lastSaved = id
            } else {
                batch.failures++
                env.voiceOffers.clear()
            }
        }
        batch.lastSaved?.let { sessions.load(it) }
    }

    @Synchronized private fun finished(batch: Batch, cause: Throwable?) {
        if (active !== batch) return
        active = null
        if (cause != null) env.voiceOffers.clear()
        reset(batch, cause is CancellationException)
        sessions.refresh()
    }

    private fun reset(batch: Batch, cancelled: Boolean) {
        val last = batch.lastSaved.takeUnless { cancelled }
        val message = when {
            batch.replay && batch.saved > 0 -> "New transcript saved · previous versions kept"
            batch.replay -> "No new transcript saved · previous versions kept"
            cancelled -> "Import cancelled · ${batch.saved} saved · originals unchanged"
            batch.failures > 0 && batch.target.speechEndpoint != null ->
                "${batch.saved} saved · ${batch.failures} skipped or failed. Check access, consent and speech service."
            batch.failures > 0 -> "${batch.saved} saved · ${batch.failures} failed. Check file access and audio format."
            else -> if (batch.saved == 1) "Meeting saved" else "${batch.saved} meetings saved"
        }
        env.update { s -> s.copy(liveSessionId = null, importBatchId = null, importingAudio = false,
            importPosition = 0, importRemaining = 0, importLanguage = null, finalProgress = null,
            provisional = "", status = message, reprocessing = false,
            phase = if (last != null) SessionPhase.DONE else SessionPhase.IDLE,
            error = if (batch.failures > 0) message else s.error,
            navigation = if (last == null) s.navigation else AppNavigation(System.nanoTime(), AppDestination.SESSIONS,
                sessionId = last)) }
    }

    @Suppress("TooGenericExceptionCaught") // Isolate codec and content-provider failures to a single queue item.
    private suspend fun transcribeFile(id: String, uri: Uri, target: ProviderClass): Boolean {
        val directory = env.store.audioDirectory(id)
        try {
            val imported = AudioImport(env.context).decode(uri, File(directory, "them.pcm")) { fraction ->
                val percent = (fraction * 100).toInt()
                env.update { it.copy(status = "Reading audio · $percent%", finalProgress = percent / 1000.0) }
            }
            env.update { it.copy(status = "Preparing playback", finalProgress = 0.10) }
            val muxed = M4aMuxer().finalizeAudio(PcmTape(imported.file), null, File(directory, "meeting.m4a"))
            check(muxed.failureReason == null) { "Cannot prepare playback" }
            currentCoroutineContext().ensureActive()
            val start = System.currentTimeMillis()
            val meta = SessionMeta(id, start, start + imported.durationMs, phase = SessionPhase.TRANSCRIBING)
            if (target == ProviderClass.ON_DEVICE) {
                LiveTranscriptionRun(env, sessions, providers, assistance).imported(meta, TapeAudioSource(imported.file))
            } else {
                val (model, _) = PrerecordedSpeech(env, providers).transcribe(meta, imported.file, target)
                RecordingFinalizer(env, sessions, providers, assistance).save(meta, model)
            }
            return true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return false
        } finally {
            providers.revoke(id)
            // Only this randomly allocated meeting’s derivatives. Never modify the shared original.
            if (env.store.metadata(id)?.phase == SessionPhase.DONE ||
                target.speechEndpoint != null && env.store.fileFor(id) != null) {
                File(directory, "them.pcm").delete()
            } else {
                if (env.store.fileFor(id) != null) env.store.delete(id)
                else if (directory.name == id) directory.deleteRecursively()
            }
        }
    }

    private fun reject(message: String) { env.update { it.copy(error = message) } }
}
