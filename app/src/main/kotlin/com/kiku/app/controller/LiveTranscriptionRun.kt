package com.kiku.app.controller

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
import com.kiku.pipeline.asr.CaptureReadCursor
import com.kiku.pipeline.asr.LiveSegment
import com.kiku.pipeline.asr.SpeechSpan
import com.kiku.pipeline.cleanup.EchoAudioGate
import com.kiku.pipeline.cleanup.EchoFilter
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.SpeechProviders
import com.kiku.pipeline.gateway.speechEndpoint
import com.kiku.pipeline.transcript.MeetingFormatting157
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.speaker.OwnerMatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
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
    private val assistance: IntelligenceActions
) {
    private val runtimes = SpeechRuntimes(env, providers)
    private val echo = EchoFilter()
    private val echoAudio = EchoAudioGate()
    private val providerTurns = ProviderTurns()
    private val provider = env.gateway.configuration(Role.ASR)
    private val online = provider.providerClass.speechEndpoint != null

    suspend fun capture(request: CaptureRequest, startedAtMs: Long) {
        val directory = env.store.audioDirectory(request.sessionId)
        val files = linkedMapOf<Stream, AudioSource>()
        if (request.tier != com.kiku.core.CaptureTier.MIC_ONLY) {
            files[Stream.THEM] = TapeAudioSource(File(directory, "them.pcm"))
        }
        files[Stream.ME] = TapeAudioSource(File(directory, "me.pcm"))
        val meta = SessionMeta(request.sessionId, startedAtMs, captureTier = request.tier,
            liveModelId = env.selectedPack(com.kiku.core.SlotName.LIVE_ASR)?.id, phase = SessionPhase.RECORDING)
        run(meta, files, recording = true, complete = {
            val state = env.capture.state.value
            state.sessionId != request.sessionId || state.phase in setOf(CapturePhase.FINISHED, CapturePhase.FAILED,
                CapturePhase.IDLE)
        }, finalMeta = {
            val result = env.capture.state.value.result?.takeIf { it.sessionId == request.sessionId }
            meta.copy(startedAtMs = result?.startedAtEpochMs ?: startedAtMs,
                endedAtMs = result?.endedAtEpochMs ?: System.currentTimeMillis())
        })
    }

    suspend fun imported(meta: SessionMeta, audio: AudioSource) {
        run(meta, linkedMapOf(Stream.THEM to audio), recording = false, complete = { true }, finalMeta = { meta })
    }

    @Suppress("CyclomaticComplexMethod", "NestedBlockDepth", "TooGenericExceptionCaught")
    private suspend fun run(
        meta: SessionMeta,
        sources: Map<Stream, AudioSource>,
        recording: Boolean,
        complete: () -> Boolean,
        finalMeta: () -> SessionMeta
    ) {
        var live: LiveRuntimes? = null
        var voices: VoiceAttribution? = null
        val spans = mutableListOf<SpeechSpan>()
        val ownerMatches = linkedMapOf<String, OwnerMatch?>()
        val heard = linkedMapOf<String, Utterance>()
        try {
            env.store.writeMeeting(meta, "Meeting", null, emptyList())
            phase(
                meta.id,
                if (recording) SessionPhase.RECORDING else SessionPhase.TRANSCRIBING,
                "Loading speech models"
            )
            if (recording) assistance.beginSession(meta.id)
            val routedPack = coroutineScope {
                val worker = BufferedSpeechWorker(this, onProgress = { step ->
                    env.update { if (it.liveSessionId == meta.id) it.showProgress(step) else it }
                })
                val active = runtimes.live(meta.id, sources, worker) { _, id, text ->
                    env.update { it.previewSpeech(id, text) }
                }
                live = active
                val attribution = VoiceAttribution.open(env, trackAnonymous = active.routedPackId != null)
                voices = attribution
                val identity = LiveSpeakerIdentity(attribution)
                val status = if (recording) "Recording" else "Transcribing imported audio"
                env.update { it.copy(status = status, provisional = "") }
                env.tail(sources, active, worker, complete) { segment ->
                    accept(segment, sources, attribution, identity, spans, ownerMatches, heard, meta)
                }
                active.routedPackId
            }
            live?.close(); live = null
            voices?.close(); voices = null
            assistance.endSession()
            val finalizer = RecordingFinalizer(env, sessions, providers, assistance)
            // The socket already delivered final text. Never send the same recording a second time.
            val readyModel = if (!online) routedPack else SpeechProviders.liveModel(
                provider.providerClass, provider.model, provider.diarize)
            if (readyModel != null) finalizer.save(finalMeta().copy(liveModelId = readyModel), readyModel)
            else finalizer.finish(finalMeta(), sources, spans, ownerMatches)
        } catch (cancelled: CancellationException) {
            if (!recording) throw cancelled
            env.capture.stop()
            phase(meta.id, SessionPhase.FAILED, "Interrupted; captured audio retained for recovery")
            throw cancelled
        } catch (failure: Exception) {
            if (!recording) throw failure
            val message = if (online) "Online transcription stopped. Check sharing permission and service access."
                else failure.message
            env.capture.stop()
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
            try { live?.close() } finally {
                try { voices?.close() } finally {
                    try { assistance.endSession() } finally {
                        try { providers.persistAudit(meta.id) } finally { providers.revoke(meta.id) }
                    }
                }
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
        meta: SessionMeta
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
        if (span.stream == Stream.ME && segment.sourceIndex == null && line.droppedReason == null) {
            val mic = sources[Stream.ME]?.read(span.startSample, span.sampleCount)
            val playback = sources[Stream.THEM]?.read(span.startSample, span.sampleCount)
            if (mic != null && playback != null && echoAudio.isEcho(mic, playback, correlate = true)) {
                line = line.copy(droppedReason = "echo: microphone dominated by the playback reference")
            }
        }
        val echoOwner = if (ownerMatch is OwnerMatch.Uncertain && !voices.ownerEnrolled) null else ownerMatch
        if (span.stream == Stream.ME) line = echo.markDropped(line, heard.values.toList(), echoOwner)
        val attribution = if (line.droppedReason == null) routed?.decision else null
        if (attribution != null) line = line.copy(speaker = attribution.label)
        check(env.store.append(SessionEvent.Heard(line))) { "Could not persist the captured transcript" }
        heard[line.id] = line
        if (attribution != null) reidentifyEarlier(env.store, heard, line, attribution)
        // The playback line can arrive after the microphone echo it caused. Retroactively drop the mic copy so
        // the transcript shows one attributed turn instead of an unattributed duplicate plus a speaker turn.
        if (span.stream == Stream.THEM && line.droppedReason == null) {
            val echoes = heard.values.filter { it.stream == Stream.ME && it.droppedReason == null }
                .mapNotNull { mic ->
                    val stored = owners[mic.id]
                    val micOwner = if (stored is OwnerMatch.Uncertain && !voices.ownerEnrolled) null else stored
                    echo.match(mic, line, micOwner)?.let { mic to it }
                }
            for ((mic, decision) in echoes) {
                val dropped = mic.copy(droppedReason = decision.reason)
                check(env.store.append(SessionEvent.Heard(dropped))) {
                    "Could not persist the echo decision"
                }
                heard[mic.id] = dropped
                voices.discard(mic.id)
            }
        }
        val timeline = heard.values.sortedBy { it.startMs }
        env.update { it.commitSpeech(timeline, span.id) }
        if (!env.snapshot.value.importingAudio && line.text.isNotBlank() && line.droppedReason == null) {
            assistance.onUtterance(line, ownerMatch, owner?.profileId)
        }
        if (heard.size % 5 == 0) env.store.writeMeeting(meta, "Meeting", null, heard.values.toList())
    }

    private fun phase(id: String, phase: SessionPhase, detail: String) {
        check(env.store.append(SessionEvent.Phase(id, System.currentTimeMillis(), phase, detail)))
        env.update { it.copy(phase = phase, status = detail) }
    }
}

internal suspend fun AppEnvironment.tail(
    sources: Map<Stream, AudioSource>,
    live: LiveRuntimes,
    worker: BufferedSpeechWorker,
    complete: () -> Boolean,
    commit: suspend (LiveSegment) -> Unit
) {
    val cursors = sources.keys.associateWith { CaptureReadCursor() }
    while (true) {
        currentCoroutineContext().ensureActive()
        val terminal = complete()
        var readAny = false
        for ((stream, source) in sources) {
            val cursor = cursors.getValue(stream)
            val read = cursor.next(source.sampleCount, terminal) ?: continue
            val samples = source.read(read.startSample, read.sampleCount)
            require(samples.size == read.sampleCount) { "Capture tape could not supply its saved samples" }
            val completed = live.passes.getValue(stream).accept(samples, read.startSample)
            cursor.advance(read)
            if (snapshot.value.importingAudio) {
                val done = read.startSample + read.sampleCount
                val percent = done * 100L / source.sampleCount.coerceAtLeast(1L)
                val overall = 0.12 + percent * 0.87 / 100.0
                if (overall != snapshot.value.finalProgress) {
                    update { it.copy(elapsedMs = done / 16L, finalProgress = overall) }
                }
            }
            for (segment in completed) commit(segment)
            readAny = true
        }
        if (terminal && !readAny) break
        if (!readAny) {
            for (segment in worker.poll()) commit(segment)
            delay(60)
        }
    }
    for (pass in live.passes.values) for (segment in pass.finish()) commit(segment)
}
