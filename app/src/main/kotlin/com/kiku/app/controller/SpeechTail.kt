package com.kiku.app.controller

import com.kiku.core.Stream
import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.asr.BufferedSpeechWorker
import com.kiku.pipeline.asr.CaptureReadCursor
import com.kiku.pipeline.asr.LiveSegment
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal suspend fun AppEnvironment.tail(
    sources: Map<Stream, AudioSource>,
    live: LiveRuntimes,
    worker: BufferedSpeechWorker,
    complete: () -> Boolean,
    commit: suspend (LiveSegment) -> Unit
) = tailGrouped(sources, live, worker, complete) { segment, _ -> commit(segment) }

internal suspend fun AppEnvironment.tailGrouped(
    sources: Map<Stream, AudioSource>,
    live: LiveRuntimes,
    worker: BufferedSpeechWorker,
    complete: () -> Boolean,
    commit: suspend (LiveSegment, Boolean) -> Unit
) {
    val cursors = sources.keys.associateWith { CaptureReadCursor() }
    while (true) {
        currentCoroutineContext().ensureActive()
        val terminal = complete()
        var readAny = false
        for ((stream, source) in sources) {
            val cursor = cursors.getValue(stream)
            val available = source.sampleCount
            val read = cursor.next(available, terminal) ?: continue
            worker.setReadAhead(available - read.startSample - read.sampleCount, terminal)
            val samples = source.read(read.startSample, read.sampleCount)
            require(samples.size == read.sampleCount) { "Capture tape could not supply its saved samples" }
            val completed = live.passes.getValue(stream).accept(samples, read.startSample)
            cursor.advance(read)
            if (snapshot.value.importingAudio) showReadProgress(read.startSample + read.sampleCount, available)
            completed.publishSpeech(commit)
            readAny = true
        }
        if (terminal && !readAny) break
        if (!readAny) {
            worker.poll().publishSpeech(commit)
            delay(60)
        }
    }
    for (pass in live.passes.values) pass.finish().publishSpeech(commit)
}

private fun AppEnvironment.showReadProgress(done: Long, available: Long) {
    val percent = done * 100L / available.coerceAtLeast(1L)
    val overall = 0.12 + percent * 0.87 / 100.0
    if (overall != snapshot.value.finalProgress) {
        update { it.copy(elapsedMs = done / 16L, finalProgress = overall) }
    }
}
