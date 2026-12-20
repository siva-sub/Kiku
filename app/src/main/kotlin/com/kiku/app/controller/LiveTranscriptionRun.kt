package com.kiku.app.controller

import com.kiku.app.audio.AudioCopies
import com.kiku.app.audio.LiveAudioInput
import com.kiku.app.audio.LiveRoomRecovery
import com.kiku.app.audio.liveCleanup
import com.kiku.app.audio.openMicDenoiser
import com.kiku.app.audio.openPersonalDenoiser
import com.kiku.app.capture.CapturePhase
import com.kiku.app.capture.CaptureRequest
import com.kiku.core.CleanupStatus
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.asr.BufferedSpeechWorker
import com.kiku.pipeline.asr.LiveSegment
import com.kiku.pipeline.asr.SpeechSpan
import com.kiku.pipeline.cleanup.EchoFilter
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.SpeechProviders
import com.kiku.pipeline.gateway.speechEndpoint
import com.kiku.pipeline.transcript.MeetingFormatting157
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.speaker.OwnerMatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/**
 * Tails the durable PCM on one named IO worker. Capture never waits for inference: lag costs latency, not
 * audio or an unbounded buffer. Both live and final passes use the exact saved sample-indexed VAD spans.
 */
internal class LiveTranscriptionRun(
    private val env: AppEnvironment,
    private val sessions: SessionActions,
    private val providers: ProviderActions,
    private val assistance: IntelligenceActions,
    private val turn: CaptureTurn? = null
) {
    private val runtimes = SpeechRuntimes(env, providers)
    private val echo = EchoFilter()
    private val echoAudio = PlaybackEchoes()
    private val providerTurns = ProviderTurns()
    private val provider = env.gateway.configuration(Role.ASR)
    private val online = provider.providerClass.speechEndpoint != null

    suspend fun capture(request: CaptureRequest, startedAtMs: Long) {
        val directory = env.store.audioDirectory(request.sessionId)
        val files = linkedMapOf<Stream, AudioSource>()
        if (request.tier != com.kiku.core.CaptureTier.MIC_ONLY) {
            files[Stream.THEM] = TapeAudioSource(File(directory, "them.pcm"))
        }
        val meta = SessionMeta(request.sessionId, startedAtMs, captureTier = request.tier,
            liveModelId = env.selectedPack(com.kiku.core.SlotName.LIVE_ASR)?.id, phase = SessionPhase.RECORDING)
        val copies = AudioCopies(File(directory, "${request.baseName}.m4a"))
        try {
            copies.recordSettings(request.communicationEffects, request.noiseSuppression, request.personalMic)
        } catch (_: java.io.IOException) {
            env.update { it.copy(error = "Could not save microphone processing settings for this recording.") }
        }
        val context = currentCoroutineContext()
        val filter = if (request.personalMic) "Personal mic" else "Noise suppression"
        var cleanup: LiveAudioInput? = null
        run(meta, files, recording = true, openInput = {
            cleanup = if (request.roomRecovery) LiveRoomRecovery(copies,
                onFailure = { env.update { it.copy(error = "Room recovery unavailable. Original audio retained.") } },
                checkActive = { context.ensureActive() }
            ) else request.liveCleanup(
                copies, standard = { openMicDenoiser(env.context) }, personal = { openPersonalDenoiser(env.context) },
                checkActive = { context.ensureActive() },
                onFailure = { env.update { it.copy(error = "$filter unavailable. Original audio retained.") } }
            )
            files[Stream.ME] = cleanup ?: TapeAudioSource(File(directory, "me.pcm"))
            cleanup
        }, complete = {
            val state = env.capture.state.value
            val stopped = state.sessionId != request.sessionId || state.phase in setOf(
                CapturePhase.FINISHED, CapturePhase.FAILED, CapturePhase.IDLE)
            cleanup?.update(stopped) ?: stopped
        }, finalMeta = {
            val result = env.capture.state.value.result?.takeIf { it.sessionId == request.sessionId }
            meta.copy(startedAtMs = result?.startedAtEpochMs ?: startedAtMs,
                endedAtMs = result?.endedAtEpochMs ?: System.currentTimeMillis())
        })
    }

    suspend fun imported(meta: SessionMeta, audio: AudioSource) {
        run(meta, linkedMapOf(Stream.THEM to audio), recording = false, complete = { true }, finalMeta = { meta })
    }

    @Suppress("CyclomaticComplexMethod", "NestedBlockDepth", "TooGenericExceptionCaught", "ThrowsCount")
    private suspend fun run(
        meta: SessionMeta,
        sources: Map<Stream, AudioSource>,
        recording: Boolean,
        openInput: () -> AutoCloseable? = { null },
        complete: () -> Boolean,
        finalMeta: () -> SessionMeta
    ) {
        var capturing = recording
        fun stopCapture() {
            if (capturing && turn?.deferred != true) env.capture.stop()
            capturing = false
        }
        val stage = LiveSpeechStage(assistance::endSession)
        val spans = mutableListOf<SpeechSpan>()
        val ownerMatches = linkedMapOf<String, OwnerMatch?>()
        val heard = linkedMapOf<String, Utterance>()
        try {
            env.store.writeMeeting(meta, "Meeting", null, emptyList())
            val initialPhase = if (recording) SessionPhase.RECORDING else SessionPhase.TRANSCRIBING
            phase(meta.id, initialPhase, "Loading speech models")
            val routedPack = env.withModelStage(ModelStage.LIVE) {
                stage.transcribe(openInput, ::stopCapture) {
                    if (recording) assistance.beginSession(meta.id)
                    val worker = BufferedSpeechWorker(this, liveCapture = recording, onProgress = { step ->
                        env.update { if (it.liveSessionId == meta.id) it.showProgress(step) else it }
                    })
                    val active = runtimes.live(meta.id, sources, worker) { stream, id, text ->
                        env.update { if (it.liveSessionId == meta.id) it.previewSpeech(stream, id, text) else it }
                    }
                    stage.live = active
                    val attribution = active.readyVoices(env, worker, online && provider.diarize)
                    stage.voices = attribution
                    val identity = LiveSpeakerIdentity(attribution)
                    val status = if (recording) "Recording" else "Transcribing imported audio"
                    env.update { if (it.phase == SessionPhase.STOPPING) it
                        else it.copy(status = status, provisional = "") }
                    env.tailGrouped(sources, active, worker, complete) { segment, last ->
                        accept(segment, sources, attribution, identity, spans, ownerMatches, heard, meta, last)
                    }
                    active.routedPackId
                }
            }
            currentCoroutineContext().ensureActive()
            val finalizer = RecordingFinalizer(env, sessions, providers, assistance, turn)
            // The socket already delivered final text. Never send the same recording a second time.
            val readyModel = if (!online) routedPack else SpeechProviders.liveModel(
                provider.providerClass, provider.model, provider.diarize)
            if (readyModel != null) finalizer.save(finalMeta().copy(liveModelId = readyModel), readyModel)
            else finalizer.finish(finalMeta(), sources, spans, ownerMatches)
        } catch (cancelled: CancellationException) {
            if (!recording || turn?.deferred == true) throw cancelled
            stopCapture()
            phase(meta.id, SessionPhase.FAILED, "Interrupted; captured audio retained for recovery")
            throw cancelled
        } catch (failure: Exception) {
            if (!recording) throw failure
            if (turn?.deferred == true) throw CancellationException("Queued")
            val message = if (online) "Online transcription stopped. Check sharing permission and service access."
                else failure.message
            stopCapture()
            env.update { it.copy(liveSessionId = null, importingAudio = false, phase = SessionPhase.FAILED,
                error = message, provisional = "") }
            val retained = env.store.transcript(meta.id)
            env.store.writeMeeting(finalMeta().copy(phase = SessionPhase.FAILED), "Meeting", null, retained)
            phase(meta.id, SessionPhase.FAILED, "Transcription failed; captured audio retained")
            env.update { it.copy(liveSessionId = null, error = message, provisional = "") }
            sessions.refresh(); sessions.showIfIdle(meta.id)
        } finally {
            env.update {
                if (it.liveSessionId == meta.id) it.copy(provisional = "", provisionalId = null,
                    pendingSpeech = emptyList()) else it
            }
            if (env.snapshot.value.phase == SessionPhase.FAILED) env.voiceOffers.clear()
            try { stage.close() } finally {
                try { providers.persistAudit(meta.id) } finally { providers.revoke(meta.id) }
            }
        }
    }

    @Suppress("CyclomaticComplexMethod") // stream/owner/remote-label attribution in one place
    private suspend fun accept(
        segment: LiveSegment,
        sources: Map<Stream, AudioSource>,
        voices: VoiceAttribution,
        identity: LiveSpeakerIdentity,
        spans: MutableList<SpeechSpan>,
        owners: MutableMap<String, OwnerMatch?>,
        heard: MutableMap<String, Utterance>,
        meta: SessionMeta,
        lastForSpan: Boolean
    ) {
        spans += segment.span
        val span = segment.span
        val diarized = online && provider.diarize
        if (diarized) {
            providerTurns.reconcile(env.store, meta.id, span.stream, segment.providerSpeakerMerges, heard)
        }
        val routed = if (diarized) null else voices.routed(segment)
        val owner = if (span.stream == Stream.ME && routed == null && !diarized) {
            voices.owner(sources.getValue(Stream.ME).read(span.startSample, span.sampleCount))
        } else routed?.owner
        val ownerMatch = owner?.match
        owners[span.id] = ownerMatch
        val clusterLabel = segment.cluster?.takeIf { routed == null }?.let { cluster ->
            val source = sources[span.stream]
            if (source == null) null else {
                identity.label(span.stream, cluster, source.read(span.startSample, span.sampleCount))
            }
        }
        val speaker = when {
            diarized -> providerTurns.live(span.stream, segment.providerSpeaker)
            routed != null -> SpeakerLabel.Unknown // wait for the echo filter before voting
            span.stream == Stream.THEM -> clusterLabel ?: SpeakerLabel.Them
            clusterLabel == SpeakerLabel.You -> clusterLabel
            clusterLabel is SpeakerLabel.Named -> clusterLabel
            ownerMatch is OwnerMatch.Owner -> SpeakerLabel.You
            ownerMatch is OwnerMatch.Uncertain && voices.ownerEnrolled -> SpeakerLabel.UncertainYou
            else -> clusterLabel ?: SpeakerLabel.MicrophoneOther
        }
        // Meeting speech is not a dictation command. Keep every recognized word on both live and final paths.
        var line = Utterance(span.id, meta.id, span.stream, speaker, segment.text,
            MeetingFormatting157.format(segment.text),
            CleanupStatus.COMPLETED, span.startMs, span.endMs, speechCues = segment.speechCues)
        // `Uncertain` covers both "the owner print disagreed" and "no owner print exists". Only the former is
        // evidence against dropping a duplicate; with no print the documented text+timing rule applies.
        // Acoustic gate first: it catches echo whose ASR text differs from the playback line.
        if (echoAudio.isPlaybackCopy(segment, sources, heard.values)) {
            line = line.copy(droppedReason = PLAYBACK_ECHO)
        }
        val echoOwner = if (ownerMatch is OwnerMatch.Uncertain && !voices.ownerEnrolled) null else ownerMatch
        if (span.stream == Stream.ME && echoAudio.canCompareWords(span.id)) {
            line = echo.markDropped(line, heard.values.toList(), echoOwner)
        }
        val eligible = line.droppedReason == null && !echoAudio.isCandidate(line.id)
        val attribution = if (eligible) routed?.decision else null
        if (attribution != null) line = line.copy(speaker = attribution.label)
        check(env.store.append(SessionEvent.Heard(line))) { "Could not persist the captured transcript" }
        heard[line.id] = line
        if (attribution != null) reidentifyEarlier(env.store, heard, line, attribution)
        // The playback line can arrive after the microphone echo it caused. Retroactively drop the mic copy so
        // the transcript shows one attributed turn instead of an unattributed duplicate plus a speaker turn.
        if (span.stream == Stream.THEM && line.droppedReason == null) {
            val enrolled by lazy(LazyThreadSafetyMode.NONE) { voices.ownerEnrolled }
            val echoes = heard.values.filter {
                it.stream == Stream.ME && it.droppedReason == null && echoAudio.canCompareWords(it.id)
            }
                .mapNotNull { mic ->
                    val stored = owners[mic.id]
                    val micOwner = if (stored is OwnerMatch.Uncertain && !enrolled) null else stored
                    val reason = echo.match(mic, line, micOwner)?.reason
                        ?: PLAYBACK_ECHO.takeIf { echoAudio.confirmedBy(mic, line) }
                    reason?.let { mic to it }
                }
            for ((mic, reason) in echoes) {
                val dropped = mic.copy(droppedReason = reason)
                check(env.store.append(SessionEvent.Heard(dropped))) {
                    "Could not persist the echo decision"
                }
                heard[mic.id] = dropped
                voices.discard(mic.id)
            }
        }
        val timeline = heard.values.sortedBy { it.startMs }
        env.update { if (it.liveSessionId == meta.id) it.commitSpeech(timeline, span.id, lastForSpan)
            .copy(lastDecoder = segment.decoderName ?: it.lastDecoder) else it }
        if (!env.snapshot.value.importingAudio && line.text.isNotBlank() && eligible) {
            assistance.onUtterance(line, ownerMatch, owner?.profileId)
        }
        if (heard.size % 5 == 0) env.store.writeMeeting(meta, "Meeting", null, heard.values.toList())
    }

    private fun phase(id: String, phase: SessionPhase, detail: String) {
        check(env.store.append(SessionEvent.Phase(id, System.currentTimeMillis(), phase, detail)))
        env.update { if (phase == SessionPhase.RECORDING && it.phase == SessionPhase.STOPPING) it
            else it.copy(phase = phase, status = detail) }
    }
}
