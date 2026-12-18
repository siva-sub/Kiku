package com.kiku.app.controller

import android.net.Uri
import com.kiku.app.files.AudioImport
import com.kiku.core.CleanupStatus
import com.kiku.core.SlotName
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.asr.BufferedSpeechWorker
import com.kiku.pipeline.asr.LiveSegment
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.session.TranscriptHistory
import com.kiku.pipeline.transcript.MeetingFormatting157
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.UUID

/** Decode saved playback into private scratch space; never replace the original tape or edit its live journal. */
internal class TranscriptReplay(private val env: AppEnvironment, private val providers: ProviderActions) {
    suspend fun create(id: String, playback: File, target: ProviderClass, language: MeetingLanguage?) {
        check(env.store.isActive(id)) { "Choose a completed, unarchived meeting" }
        val before = env.store.transcript(id)
        val meta = checkNotNull(env.store.metadata(id))
        check(playback.canonicalFile.parentFile == env.store.audioDirectory(id).canonicalFile)
        val run = UUID.randomUUID().toString()
        val tape = File(env.context.cacheDir, "replay-$run.pcm")
        providers.revoke(id) // A previous version never grants permission to upload the next one.
        try {
            AudioImport(env.context).decode(Uri.fromFile(playback), tape) { fraction ->
                env.update { it.copy(status = "Opening saved audio", finalProgress = 0.1 * fraction) }
            }
            check(env.gateway.selected(Role.ASR).providerClass == target)
            val (model, rows) = if (target == ProviderClass.ON_DEVICE) {
                local(run, TapeAudioSource(tape), language)
            } else {
                PrerecordedSpeech(env, providers).transcribe(meta, tape, target, staging = true)
            }
            val next = rows.filter { it.endMs > it.startMs && it.displayText.isNotBlank() }
                .mapIndexed { i, row -> row.copy(sessionId = id, id = "$run-$i") }
            check(next.isNotEmpty()) { "No transcript was returned" }
            val aligned = alignSpeakers(before, next)
            currentCoroutineContext().ensureActive()
            TranscriptHistory(env.store).publish(id, model, aligned, before)
        } finally {
            tape.delete()
            providers.revoke(id)
        }
    }

    private suspend fun local(
        run: String, audio: AudioSource, language: MeetingLanguage?
    ): Pair<String, List<Utterance>> = coroutineScope {
        val worker = BufferedSpeechWorker(this)
        val sources = mapOf(Stream.THEM to audio)
        val rows = linkedMapOf<String, Utterance>()
        env.update { it.copy(status = "Making a new transcript") }
        val speech = SpeechRuntimes(env, providers)
        speech.live(run, sources, worker) { _, id, text -> env.update { it.previewSpeech(id, text) } }.use { active ->
            val pack = active.routedPackId ?: checkNotNull(env.selectedPack(SlotName.LIVE_ASR)).id
            VoiceAttribution.open(env, trackAnonymous = active.routedPackId != null).use { voices ->
                val identity = LiveSpeakerIdentity(voices)
                env.tail(sources, active, worker, { true }) { segment ->
                    stage(segment, voices, identity, audio, rows, run)
                    env.update { it.commitSpeech(rows.values.toList(), segment.span.id) }
                }
            }
            val lang = language?.label ?: "Auto"
            val verifier = if (env.snapshot.value.krokoEnabled && active.routedPackId != null) " · Kroko enabled" else ""
            "$pack · $lang$verifier" to rows.values.sortedBy { it.startMs }
        }
    }

    private suspend fun stage(
        segment: LiveSegment, voices: VoiceAttribution, identity: LiveSpeakerIdentity, audio: AudioSource,
        rows: MutableMap<String, Utterance>, run: String
    ) {
        val span = segment.span
        val vote = voices.routed(segment)?.decision
        val label = vote?.label ?: segment.cluster?.let {
            identity.label(Stream.THEM, it, audio.read(span.startSample, span.sampleCount))
        } ?: SpeakerLabel.Unknown
        if (label is SpeakerLabel.Named) vote?.earlier?.forEach { (id, expected) ->
            val row = rows[id]
            if (row != null && row.speaker == expected && row.endMs <= span.startMs) rows[id] = row.copy(speaker = label)
        }
        rows[span.id] = Utterance(span.id, run, Stream.THEM, label, segment.text,
            MeetingFormatting157.format(segment.text), CleanupStatus.COMPLETED, span.startMs, span.endMs,
            speechCues = segment.speechCues)
    }
}
