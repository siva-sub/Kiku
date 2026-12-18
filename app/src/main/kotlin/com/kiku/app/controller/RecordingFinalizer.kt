package com.kiku.app.controller

import com.kiku.app.BuildConfig
import com.kiku.app.detection.CalendarNames
import com.kiku.core.CleanupStatus
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SlotName
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.ml.diarize.LiteRtDiarization
import com.kiku.ml.diarize.LiteRtWeSpeaker
import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.asr.AsrSlot
import com.kiku.pipeline.asr.FinalPass
import com.kiku.pipeline.asr.TimedAsrSlot
import com.kiku.pipeline.asr.SpeechSpan
import com.kiku.pipeline.asr.StreamAudio
import com.kiku.pipeline.cleanup.EchoAudioGate
import com.kiku.pipeline.cleanup.EchoFilter
import com.kiku.pipeline.transcript.MeetingFormatting157
import com.kiku.pipeline.transcript.TurnDiarizer
import com.kiku.pipeline.diarize.ChunkedTurnProjection161
import com.kiku.pipeline.diarize.DiarizationSlot
import com.kiku.pipeline.diarize.SpeakerSpan
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.speaker.OwnerMatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Runs only after the live/VAD models have closed. Failure keeps the auditable live text and original PCM. */
/** 60 minutes of 16 kHz mono remote audio; Who takes the stream as one array and this bounds the copy. */
private const val MAX_WHO_SAMPLES = 60L * 60L * 16_000L

/** Five minutes per chunk past the whole-stream bound: about 19 MB of FloatArray. */
private const val WHO_CHUNK_SAMPLES = 5 * 60 * 16_000

/** Keep speaker IDs from one diarizer. Explicit overlap carries no identity and can cross that boundary. */
internal fun selectPlaybackLabels(
    diarized: List<SpeakerSpan>,
    liveRemote: List<SpeakerSpan>,
    preferFinalDiarization: Boolean
): List<SpeakerSpan> {
    val finalOwnsLabels = preferFinalDiarization && diarized.any { it.speaker.isPlaybackCluster() }
    if (liveRemote.isEmpty() || finalOwnsLabels) return diarized
    return liveRemote + diarized.filter { it.speaker == SpeakerLabel.Overlap }
}

private fun SpeakerLabel.isPlaybackCluster(): Boolean = this == SpeakerLabel.Them || this is SpeakerLabel.Remote

/** Exclude explicitly mixed audio from the evidence used to name a playback cluster. */
internal fun playbackNamingCandidates(lines: List<Utterance>, labels: List<SpeakerSpan>): List<Utterance> {
    val clusterSpans = labels.filter { it.speaker.isPlaybackCluster() }
    val overlaps = labels.filter { it.speaker == SpeakerLabel.Overlap }
    return lines.filter { line ->
        if (line.stream != Stream.THEM || line.droppedReason != null) return@filter false
        when (line.speaker) {
            is SpeakerLabel.LocalParticipant, SpeakerLabel.Unknown, SpeakerLabel.Overlap -> false
            else -> clusterSpans.any { it.intersects(line) } && overlaps.none { it.intersects(line) }
        }
    }
}

private fun SpeakerSpan.intersects(line: Utterance): Boolean = startMs < line.endMs && endMs > line.startMs

internal class RecordingFinalizer(
    private val env: AppEnvironment,
    private val sessions: SessionActions,
    private val providers: ProviderActions,
    private val assistance: IntelligenceActions
) {
    suspend fun finish(
        original: SessionMeta,
        sources: Map<Stream, AudioSource>,
        spans: List<SpeechSpan>,
        owners: Map<String, OwnerMatch?>
    ) {
        phase(original.id, SessionPhase.TRANSCRIBING, "Refining the captured transcript")
        env.update { it.copy(finalProgress = 0.0) }
        val diarized = diarize(sources[Stream.THEM], spans.filter { it.stream == Stream.THEM })
        val live = env.store.transcript(original.id)
        val micLabels = if (MicSpeakerLabels.appliesTo(original.captureTier, sources.keys)) {
            // Only the installed local pack is used on the mic. Its sample indices are not playback indices.
            val micSpans = spans.filter { it.stream == Stream.ME }
            MicSpeakerLabels(installedDiarize(sources.getValue(Stream.ME), micSpans), live, owners)
        } else null
        // Live and final diarizers number their clusters independently.
        val liveRemote = live.filter {
            it.stream == Stream.THEM && it.speaker is SpeakerLabel.Remote
        }.map { SpeakerSpan(it.startMs, it.endMs, it.speaker) }
        // A dedicated final ASR (Qwen3-ASR) runs with the final diarizer, so prefer its clean speaker
        // boundaries; the live Moonshine labels remain the fallback when no final diarizer is available.
        val finalModelRuntime = env.selectedPack(com.kiku.core.SlotName.FINAL_ASR)?.runtime
        val preferFinalDiarization = finalModelRuntime ==
            com.kiku.pipeline.model.ModelRuntime.LITERT_LM_ASR
        val labels = selectPlaybackLabels(diarized, liveRemote, preferFinalDiarization)
        var finalModel: String? = null
        var finalSaved = false
        // Debug experiment only: full saved playback PCM must never enter an external provider or an
        // unverified optional engine. Raw capture is already retained even when this experiment is off.
        val requestUntrimmedPlayback = BuildConfig.DEBUG && BuildConfig.UNTRIMMED_PLAYBACK_DIAGNOSTIC &&
            (sources[Stream.THEM]?.sampleCount ?: 0L) > 0L &&
            env.gateway.selected(Role.ASR).providerClass == ProviderClass.ON_DEVICE
        if (spans.isNotEmpty() || requestUntrimmedPlayback) {
            var runtime: FinalRuntime? = null
            try {
                runtime = SpeechRuntimes(env, providers).final(original.id)
                val (slot, lease) = runtime
                finalModel = lease?.pack?.id ?: env.gateway.selected(Role.ASR).id.value
                val untrimmedPlayback = requestUntrimmedPlayback && lease != null && slot is TimedAsrSlot
                val old = env.store.transcript(original.id, includeHidden = true).associateBy { it.id }
                // No invalid clip may reach echo analysis or the fallback decode. In the debug playback path
                // VAD does not define the playback windows, but the classic fallback still needs valid spans.
                require(spans.all { span ->
                    val limit = sources[span.stream]?.sampleCount ?: return@all false
                    span.startSample >= 0 && span.startSample < span.endSample && span.endSample <= limit
                }) { "Capture spans extend outside saved PCM" }
                // Do not spend final-ASR time on mic spans that the synchronized playback reference proves are echo.
                val decodeSpans = spans.filterNot { span -> isAudioEchoSpan(span, sources) }
                val decoded = finalLines(slot, sources, decodeSpans, labels, owners, original.id, old, micLabels,
                    untrimmedPlayback)
                val lines = markAudioEcho(
                    CleanupStage(env).apply(decoded.lines)
                        .filter { it.text.isNotBlank() && it.displayText.isNotBlank() },
                    sources
                )
                val echo = EchoFilter()
                val remote = lines.filter { it.stream == Stream.THEM }
                val cleaned = lines.map { line ->
                    val owner = owners[line.id]
                    val echoOwner = if (owner is OwnerMatch.Uncertain) null else owner
                    if (line.stream == Stream.ME) echo.markDropped(line, remote, echoOwner) else line
                }
                val context = currentCoroutineContext()
                LiveFinalCoverage146.persist(old, cleaned, decoded.evidence) { line ->
                    context.ensureActive()
                    env.store.append(SessionEvent.Heard(line))
                }
                finalSaved = true
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                // A missing final pack must not turn a captured meeting into a failed one. The live transcript
                // (including Moonshine speaker labels and echo decisions) is already durable.
                finalModel = finalModel ?: env.selectedPack(com.kiku.core.SlotName.LIVE_ASR)?.id
                env.update { it.copy(error = "Final pass skipped; live transcript kept: ${failure.message}") }
            } finally { runtime?.close() }
        }
        if (!finalSaved && micLabels != null) attributeRetainedMic(original.id, micLabels)
        if (labels.isNotEmpty()) try {
            attribute(original.id, sources, spans, labels)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { env.update { it.copy(error = "Name matching unavailable: ${failure.message}") } }
        save(original, finalModel)
    }

    suspend fun save(original: SessionMeta, finalModel: String?) {
        env.update { it.copy(finalProgress = 1.0) }
        phase(original.id, SessionPhase.SAVING, "Saving the meeting")
        val speech = CompletedSpeech(env.store, original, env.snapshot.value)
        val transcript = speech.transcript
        val end = speech.end
        val calendar = if (speech.imported) null else try {
            CalendarNames(env.context).current(original.startedAtMs + (end - original.startedAtMs) / 2)
                ?.takeIf { it.endMs > original.startedAtMs && it.startMs < end }
        } catch (failure: RuntimeException) {
            env.update { it.copy(error = "Calendar context unavailable: ${failure.message}") }
            null
        }
        val meta = speech.save(finalModel, calendar?.title, assistance::topic)
        val hints = env.voiceOffers.finish(meta.id, speech.visible)
        providers.persistAudit(meta.id)
        phase(meta.id, SessionPhase.DONE, if (transcript.any { it.text.isNotBlank() }) "Meeting saved" else
            "Audio saved, but no speech was recognized; keep it for recovery")
        if (speech.imported) {
            env.update { it.copy(voiceHints = if (it.aiEnabled) hints else emptyList()) }
            return // The batch owns navigation and lifetime. Never auto-send a file for cloud notes.
        }
        env.update {
            it.copy(liveSessionId = null, transcript = transcript, provisional = "", paused = false,
                importingAudio = false, voiceHints = if (it.aiEnabled) hints else emptyList(),
                muted = false, micLevel = 0f, remoteLevel = 0f, finalProgress = null)
        }
        sessions.refresh()
        // After the accurate pass, open the saved meeting instead of leaving the reader on the Now screen:
        // the timestamped speaker-attributed transcript is the result they just waited for.
        sessions.open(meta.id)
        env.update {
            it.copy(navigation = AppNavigation(
                ticket = System.nanoTime(),
                destination = AppDestination.SESSIONS,
                sessionId = meta.id
            ))
        }
        if (speech.shouldGenerateNotes(env.snapshot.value, env.notes) &&
            (BuildConfig.OFFLINE_EDITION != "speech" || env.gateway.selected(Role.NOTES).providerClass.mayEgress)) {
            // The processing foreground hold outlives this job, not merely its asynchronous launch.
            assistance.generateNotes(meta.id, "generic")?.join()
        }
    }

    /**
     * Prefer the whole-stream word-timed pass (ADR-0031); fall back to the span re-decode when the backend has
     * no word times, returns nothing, or fails. A failure of the timed path must never cost the meeting its
     * transcript: the live text is already stored, and the span pass is the previous behaviour.
     */
    /**
     * Who (Desert Ant) when the reader selected and downloaded it.
     *
     * Up to an hour of remote audio goes to the SDK in one call, because its own cross-section matching is
     * better than anything Kiku can do after the fact. A longer meeting is diarized in five-minute chunks and
     * merged by voice (CrossChunkSpeakers), which keeps the audio array bounded.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun whoDiarize(source: AudioSource, spans: List<SpeechSpan>): List<SpeakerSpan>? {
        val optional = OptionalEngineSelection(env.context)
        if (!optional.usable("who")) return null
        val engine = optional.engine("who") ?: return null
        try {
            val slot = engine.diarizationSlot() ?: return null
            if (source.sampleCount <= MAX_WHO_SAMPLES) {
                val samples = source.read(0, source.sampleCount.toInt())
                return slot.labelSession(samples, spans.map { it.sampleRange() })
            }
            return chunkedWho(slot, source, spans)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            env.update { it.copy(error = "Who diarization unavailable: ${failure.message}") }
            return null
        } finally {
            engine.close()
        }
    }

    private suspend fun chunkedWho(
        slot: DiarizationSlot,
        source: AudioSource,
        spans: List<SpeechSpan>
    ): List<SpeakerSpan>? {
        val turnDiarizer = slot as? TurnDiarizer ?: return null
        val runtime = openSpeakerEmbedder()
        val embed: (suspend (FloatArray) -> FloatArray?)? = runtime?.first?.let { model ->
            { pcm -> embedChunkSpeaker(model, pcm) }
        }
        try {
            return ChunkedTurnProjection161.project(
                source, spans.map { it.sampleRange() }, WHO_CHUNK_SAMPLES, turnDiarizer, embed
            )
        } finally {
            runtime?.let { (embedder, lease) ->
                runCatching { embedder.close() }
                runCatching { lease.close() }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun embedChunkSpeaker(embedder: LiteRtWeSpeaker, samples: FloatArray): FloatArray? = try {
        embedder.embed(samples)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        // A failed embedding has no identity vote; Who's overlap and exclusive timing remain usable.
        null
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun openSpeakerEmbedder(): Pair<LiteRtWeSpeaker, ModelPackLease>? {
        val pack = env.selectedPack(SlotName.DIARIZATION) ?: return null
        val lease = env.models.lease(pack.id) ?: return null
        val file = lease.files.entries.firstOrNull { it.key.contains("wespeaker") }?.value
        if (file == null) {
            lease.close()
            return null
        }
        val modelId = pack.artifacts.firstOrNull { it.name.contains("wespeaker") }?.deliverable?.id ?: pack.id
        val embedder = LiteRtWeSpeaker(file, modelId)
        return try {
            embedder.prepare({}, {})
            embedder to lease
        } catch (failure: Exception) {
            runCatching { embedder.close() }
            runCatching { lease.close() }
            if (failure is CancellationException) throw failure
            null
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun finalLines(
        slot: AsrSlot,
        sources: Map<Stream, AudioSource>,
        spans: List<SpeechSpan>,
        labels: List<SpeakerSpan>,
        owners: Map<String, OwnerMatch?>,
        sessionId: String,
        old: Map<String, Utterance>,
        micLabels: MicSpeakerLabels?,
        untrimmedPlayback: Boolean
    ): LiveFinalCoverage146.Batch {
        if (spans.isEmpty() && !untrimmedPlayback) return LiveFinalCoverage146.Batch(emptyList(), emptyMap())
        if (slot is TimedAsrSlot) {
            val timed = try {
                slot.prepare({ detail -> env.update { it.copy(status = detail) } }, {})
                TimedFinalPass(
                    slot,
                    onPhase = { detail -> env.update { it.copy(status = detail) } },
                    onProgress = { progress ->
                        env.update {
                            it.copy(
                                finalProgress = progress,
                                status = "Refining the captured transcript · ${(progress * 100).toInt()}%"
                            )
                        }
                    }
                ).decode(sources.map { StreamAudio(it.key, it.value) }, spans, labels, micLabels?.wordSplitter(),
                    untrimmedPlayback = untrimmedPlayback)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                env.update { it.copy(error = "Whole-stream pass failed; decoding spans: ${failure.message}") }
                null
            } finally {
                slot.close()
            }
            if (!timed.isNullOrEmpty()) {
                val lines = timed.map { line ->
                    val utterance = Utterance(line.id, sessionId, line.stream, line.speaker, line.text,
                        MeetingFormatting157.format(line.text), CleanupStatus.COMPLETED,
                        line.startMs, line.endMs, rawWordTimings = line.rawWordTimings,
                        partialRawWordTimings = line.partialRawWordTimings)
                    if (line.micSpeakerResolvedByWords) utterance else micLabels?.annotate(utterance) ?: utterance
                }
                // Window-level raw text is useful to persist, but cannot certify replacement of live words.
                val windowOnlyIds = timed.filterNot { it.hasVerifiedWordAlignment }
                    .mapTo(mutableSetOf()) { it.id }
                return LiveFinalCoverage146.timedBatch(lines, spans, windowOnlyIds,
                    allowPlaybackSupersession = !untrimmedPlayback)
            }
        }
        // The diagnostic is additive even when its timed decoder fails or abstains. Classic playback
        // span IDs can overwrite live entries, so only the unchanged mic fallback may run in this case.
        val fallbackSpans = if (untrimmedPlayback) spans.filter { it.stream == Stream.ME } else spans
        if (fallbackSpans.isEmpty()) return LiveFinalCoverage146.Batch(emptyList(), emptyMap())
        val decoded = FinalPass(
            slot,
            onPhase = { detail -> env.update { it.copy(status = detail) } },
            onProgress = { progress ->
                env.update {
                    it.copy(
                        finalProgress = progress,
                        status = "Refining the captured transcript · ${(progress * 100).toInt()}%"
                    )
                }
            }
        ).decode(sources.map { StreamAudio(it.key, it.value) }, fallbackSpans, labels)
        val lines = decoded.map { item ->
            val span = item.span
            val owner = owners[span.id]
            val speaker = when {
                span.stream == Stream.THEM -> item.speaker
                owner is OwnerMatch.Owner -> SpeakerLabel.You
                else -> old[span.id]?.speaker ?: SpeakerLabel.MicrophoneOther
            }
            Utterance(span.id, sessionId, span.stream, speaker, item.text, MeetingFormatting157.format(item.text),
                CleanupStatus.COMPLETED, span.startMs, span.endMs)
        }
        return LiveFinalCoverage146.Batch(
            micLabels?.apply(lines) ?: lines,
            lines.associate { it.id to LiveFinalCoverage146.Evidence.SPAN }
        )
    }

    private suspend fun diarize(source: AudioSource?, spans: List<SpeechSpan>): List<SpeakerSpan> {
        if (source == null || source.sampleCount == 0L || spans.isEmpty()) return emptyList()
        return whoDiarize(source, spans) ?: installedDiarize(source, spans)
    }

    /** The after-stop worker borrows verified files only; LiteRT reads bounded windows from this source. */
    private suspend fun installedDiarize(source: AudioSource, spans: List<SpeechSpan>): List<SpeakerSpan> {
        if (source.sampleCount == 0L || spans.isEmpty()) return emptyList()
        try {
            val pack = env.selectedPack(SlotName.DIARIZATION) ?: return emptyList()
            val lease = env.models.lease(pack.id) ?: return emptyList()
            lease.use {
                val model = lease.files.entries.firstOrNull { it.key.contains("pyannote") && it.key.endsWith(".tflite") }
                    ?.value ?: error("The installed diarization pack does not contain compatible LiteRT segmentation")
                val speaker = lease.files.entries.first { it.key.contains("wespeaker") }.value
                val diarizer = LiteRtDiarization(model, speaker)
                try {
                    diarizer.prepare({ text -> env.update { it.copy(status = text) } }, {})
                    currentCoroutineContext().ensureActive()
                    return diarizer.labelSource(
                        source, spans.map { it.startSample until it.endSample }, includeOverlap = true
                    )
                } finally { diarizer.close() }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            env.update { it.copy(error = "Speaker labels unavailable: ${failure.message}") }
            return emptyList()
        }
    }

    private suspend fun attributeRetainedMic(id: String, labels: MicSpeakerLabels) {
        val retained = env.store.transcript(id)
        for ((old, updated) in retained.zip(labels.apply(retained))) {
            currentCoroutineContext().ensureActive()
            if (old.speaker != updated.speaker && !env.store.append(SessionEvent.Heard(updated))) {
                env.update { it.copy(error = "Could not save microphone speaker labels") }
                return
            }
        }
    }

    private suspend fun attribute(id: String, sources: Map<Stream, AudioSource>, spans: List<SpeechSpan>,
        labels: List<SpeakerSpan>) {
        if (env.voices.all().isEmpty()) return
        val remote = sources[Stream.THEM] ?: return
        val eligible = playbackNamingCandidates(env.store.transcript(id), labels)
        if (eligible.isEmpty()) return
        val voice = VoiceAttribution.open(env)
        try {
            for ((label, lines) in eligible.groupBy { it.speaker }) {
                currentCoroutineContext().ensureActive()
                identifyLabel(id, label, lines, remote, voice)
            }
        } finally { voice.close() }
    }

    private suspend fun identifyLabel(
        id: String,
        label: SpeakerLabel,
        lines: List<Utterance>,
        remote: AudioSource,
        voice: VoiceAttribution
    ) {
        val samples = lines.take(3).mapNotNull { line -> UtteranceAudio.samples(line, remote) }
        val identified = voice.identify(label, samples)
        if (identified !is SpeakerLabel.Named) return
        // The map is durable on its own: a later re-decode can recompute labels, and the projected transcript
        // still knows who the cluster was, without depending on these Heard copies.
        check(
            env.store.append(
                SessionEvent.Named(
                    sessionId = id,
                    atMs = System.currentTimeMillis(),
                    label = label.storageKey,
                    name = identified.name,
                    personId = identified.person.value
                )
            )
        )
        for (line in lines) {
            check(env.store.append(SessionEvent.Heard(line.copy(speaker = identified))))
        }
    }

    private fun phase(id: String, phase: SessionPhase, message: String) {
        check(env.store.append(SessionEvent.Phase(id, System.currentTimeMillis(), phase, message)))
        env.update { it.copy(phase = phase, status = message) }
    }

    /**
     * The transcript matcher sees words; this gate sees the synchronized mic and playback energy as well, so a
     * playback-only meeting does not keep an "In-room" line just because the two recognisers disagreed about the
     * echo's words. Timestamps and samples are untouched; only the derived line is marked dropped.
     */
    private fun markAudioEcho(lines: List<Utterance>, sources: Map<Stream, AudioSource>): List<Utterance> {
        val mic = sources[Stream.ME] ?: return lines
        val playback = sources[Stream.THEM] ?: return lines
        val gate = EchoAudioGate()
        return lines.map { line ->
            if (line.stream != Stream.ME || line.droppedReason != null) return@map line
            val start = (line.startMs * VAD_RATE / 1_000L).toInt()
            val count = ((line.endMs - line.startMs) * VAD_RATE / 1_000L).toInt()
            if (start < 0 || count <= 0) return@map line
            val micSamples = runCatching { mic.read(start.toLong(), count) }.getOrNull() ?: return@map line
            val playbackSamples = runCatching { playback.read(start.toLong(), count) }.getOrNull() ?: return@map line
            if (gate.isEcho(micSamples, playbackSamples, correlate = true)) {
                line.copy(droppedReason = "echo: microphone dominated by the playback reference")
            } else line
        }
    }

    private companion object {
        const val VAD_RATE = 16_000L
    }

    /** Pre-decode echo filter: skip mic spans whose energy envelope is dominated by the playback reference. */
    private fun isAudioEchoSpan(span: SpeechSpan, sources: Map<Stream, AudioSource>): Boolean {
        if (span.stream != Stream.ME || span.sampleCount < 1_600) return false
        val mic = sources[Stream.ME] ?: return false
        val playback = sources[Stream.THEM] ?: return false
        val micSamples = runCatching { mic.read(span.startSample, span.sampleCount) }.getOrNull() ?: return false
        val playbackSamples = runCatching {
            playback.read(span.startSample, span.sampleCount)
        }.getOrNull() ?: return false
        return EchoAudioGate().isEcho(micSamples, playbackSamples, correlate = true)
    }
}
