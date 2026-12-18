package com.kiku.app.controller

import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.Utterance
import com.kiku.pipeline.audio.Mixdown
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.speechEndpoint
import com.kiku.pipeline.session.SessionEvent
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.RandomAccessFile

/** 10 minutes of 16 kHz mono PCM. The input file can be hours long without a full-file heap allocation. */
private const val CHUNK_BYTES = 10 * 60 * 16_000 * 2

internal class PrerecordedSpeech(private val env: AppEnvironment, private val providers: ProviderActions) {
    suspend fun transcribe(
        meta: SessionMeta, pcm: File, target: ProviderClass, staging: Boolean = false
    ): Pair<String, List<Utterance>> {
        require(target.speechEndpoint != null && env.gateway.selected(Role.ASR).providerClass == target)
        val role = Role.ASR
        val size = pcm.length()
        check(size > 0 && size % 2 == 0L)
        val parts = (size + CHUNK_BYTES - 1) / CHUNK_BYTES
        env.update { it.copy(status = "Waiting for audio sharing permission") }
        check(providers.ensureConsent(role, meta.id, size + 44 * parts)) { "Audio sharing was declined" }
        if (!staging) env.store.writeMeeting(meta, "Imported recording", null, emptyList())
        val lines = mutableListOf<Utterance>()
        val turns = ProviderTurns()
        try {
            RandomAccessFile(pcm, "r").use { reader ->
                while (reader.filePointer < size) {
                    currentCoroutineContext().ensureActive()
                    val start = reader.filePointer
                    val count = minOf(size - start, CHUNK_BYTES.toLong()).toInt()
                    val data = ByteArray(count + 44)
                    Mixdown.wavHeader(count, channels = 1).copyInto(data)
                    reader.readFully(data, 44, count)
                    val part = start / CHUNK_BYTES + 1
                    env.update { it.copy(status = "Transcribing online · part $part of $parts",
                        finalProgress = 0.12 + 0.86 * start / size) }
                    currentCoroutineContext().ensureActive()
                    check(env.gateway.hasSessionConsent(role, meta.id))
                    val result = env.gateway.transcribe(role, meta.id, data, expectedProvider = target)
                    currentCoroutineContext().ensureActive()
                    val batch = turns.file(meta.id, start / 32, (reader.filePointer + 31) / 32, result)
                    if (!staging) for (line in batch) check(env.store.append(SessionEvent.Heard(line)))
                    lines += batch
                    val progress = reader.filePointer
                    env.update { it.copy(transcript = lines.toList(), elapsedMs = progress / 32,
                        finalProgress = 0.12 + 0.86 * progress / size) }
                }
            }
        } finally {
            // If the provider failed mid-file, retain the audit and already paid-for partial result.
            if (!staging) {
                env.store.writeMeeting(meta.copy(phase = SessionPhase.FAILED), "Imported recording", null, lines)
            }
            providers.persistAudit(meta.id)
        }
        return (env.gateway.model(role) ?: target.name) to lines
    }
}
