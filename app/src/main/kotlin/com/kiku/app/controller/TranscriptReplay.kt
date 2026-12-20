package com.kiku.app.controller

import android.net.Uri
import com.kiku.app.audio.AudioVersion
import com.kiku.app.files.AudioImport
import com.kiku.core.CleanupStatus
import com.kiku.core.SlotName
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.asr.BufferedSpeechWorker
import com.kiku.pipeline.asr.LiveSegment
import com.kiku.pipeline.cleanup.EchoFilter
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.session.TranscriptHistory
import com.kiku.pipeline.transcript.MeetingFormatting157

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.UUID

/** Decode saved playback into private scratch space; never replace the original tape or edit its live journal. */
internal class TranscriptReplay(private val env: AppEnvironment, private val providers: ProviderActions) {
    suspend fun create(
        id: String, playback: File, target: ProviderClass, language: MeetingLanguage?, audio: AudioVersion? = null
    ) {
        check(env.store.isActive(id)) { "Choose a completed, unarchived meeting" }
        val before = env.store.transcript(id)
        val meta = checkNotNull(env.store.metadata(id))
        check(playback.canonicalFile.parentFile == env.store.audioDirectory(id).canonicalFile)
        val run = UUID.randomUUID().toString()
        val tape = File(env.context.cacheDir, "replay-$run.pcm")
        providers.revoke(id) // A previous version never grants permission to upload the next one.
        try {
            val retained = if (target == ProviderClass.ON_DEVICE) {
                retainedChannels(env.store.audioDirectory(id), meta.captureTier, playback, audio)
            } else null
            if (retained == null) {
                AudioImport(env.context).decode(Uri.fromFile(playback), tape) { fraction ->
                    env.update { it.copy(status = "Opening saved audio", finalProgress = 0.1 * fraction) }
                }
            }
            check(env.gateway.selected(Role.ASR).providerClass == target)
            val (model, rows) = if (target == ProviderClass.ON_DEVICE) {
                local(run, retained ?: mapOf(Stream.THEM to TapeAudioSource(tape)), language)
            } else {
                PrerecordedSpeech(env, providers).transcribe(meta, tape, target, staging = true)
            }
            val next = rows.filter { it.endMs > it.startMs && it.displayText.isNotBlank() }
                .mapIndexed { i, row -> row.copy(sessionId = id, id = "$run-$i") }
            check(next.isNotEmpty()) { "No transcript was returned" }
            val aligned = alignSpeakers(before, next)
            currentCoroutineContext().ensureActive()
            val source = if (audio == null) model else "$model · ${audio.label} audio"
            TranscriptHistory(env.store).publish(id, source, aligned, before)
        } finally {
            tape.delete()
            providers.revoke(id)
        }
    }

    private suspend fun local(
        run: String, sources: Map<Stream, AudioSource>, language: MeetingLanguage?
    ): Pair<String, List<Utterance>> = env.withModelStage(ModelStage.REPLAY) {
        val session = LiveSpeechStage {}
        session.transcribe({ null }, {}) {
            val observed = linkedSetOf<String>()
            val worker = BufferedSpeechWorker(this, onProgress = { step -> env.update { it.showProgress(step) } })
            val echo = PlaybackEchoes()
            val rows = linkedMapOf<String, Utterance>()
            env.update { it.copy(status = "Making a new transcript") }
            val speech = SpeechRuntimes(env, providers)
            val active = speech.live(run, sources, worker) { stream, id, text ->
                env.update { it.previewSpeech(stream, id, text) }
            }
            session.live = active
            val pack = active.routedPackId ?: checkNotNull(env.selectedPack(SlotName.LIVE_ASR)).id
            val voices = active.readyVoices(env, worker)
            session.voices = voices
            val identity = LiveSpeakerIdentity(voices)
            env.tailGrouped(sources, active, worker, { true }) { segment, last ->
                segment.decoderName?.let { observed += it }
                if (!echo.isPlaybackCopy(segment, sources, rows.values)) {
                    stage(segment, voices, identity, sources.getValue(segment.span.stream), rows, run,
                        echo.isCandidate(segment.span.id))
                }
                env.update { it.commitSpeech(rows.values.toList(), segment.span.id, last)
                    .copy(lastDecoder = segment.decoderName ?: it.lastDecoder) }
            }
            val lang = language?.label ?: "Auto"
            val used = observed.joinToString(" + ")
            val verifier = if (used.isBlank()) "" else " · $used"
            "$pack · $lang$verifier" to replayTurns(rows.values, echo)
        }
    }

    private suspend fun stage(
        segment: LiveSegment, voices: VoiceAttribution, identity: LiveSpeakerIdentity, audio: AudioSource,
        rows: MutableMap<String, Utterance>, run: String, possibleEcho: Boolean
    ) {
        val span = segment.span
        val vote = if (possibleEcho) null else voices.routed(segment)?.decision
        val label = if (possibleEcho) SpeakerLabel.Unknown else vote?.label ?: segment.cluster?.let {
            identity.label(span.stream, it, audio.read(span.startSample, span.sampleCount))
        } ?: SpeakerLabel.Unknown
        val line = Utterance(span.id, run, span.stream, label, segment.text,
            MeetingFormatting157.format(segment.text), CleanupStatus.COMPLETED, span.startMs, span.endMs,
            speechCues = segment.speechCues)
        if (vote != null) rows.promoteReplayVotes(line, vote)
        rows[span.id] = line
    }

    private fun replayTurns(rows: Collection<Utterance>, audio: PlaybackEchoes): List<Utterance> {
        val ordered = rows.sortedBy { it.startMs }
        val reference = ordered.filter { it.stream == Stream.THEM }
        val echo = EchoFilter()
        return ordered.filterNot { row ->
            row.stream == Stream.ME && audio.canCompareWords(row.id) && row.speaker !is SpeakerLabel.Named &&
                (reference.any { audio.confirmedBy(row, it) } ||
                    echo.decide(row, reference, null) is EchoFilter.Decision.Drop)
        }
    }
}
