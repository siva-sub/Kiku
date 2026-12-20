package com.kiku.app.audio

import android.content.Context
import com.kiku.app.controller.TapeAudioSource
import com.kiku.pipeline.audio.PcmTape
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

private val cleanupWorker = Dispatchers.IO.limitedParallelism(1) + CoroutineName("kiku-audio-cleanup")

/** One serial worker. Always process original audio, never a previously processed copy. */
internal suspend fun cleanSavedAudio(
    context: Context, original: File, version: AudioVersion = AudioVersion.CLEANED, progress: (Int) -> Unit
): AudioVersions =
    withContext(cleanupWorker) {
        require(version != AudioVersion.ORIGINAL)
        val copies = AudioCopies(original)
        val existing = copies.versions()
        if (existing.file(version) != null) return@withContext existing
        val job = currentCoroutineContext()
        val checkActive = { job.ensureActive() }
        if (version == AudioVersion.ROOM) {
            copies.recoverRoom(checkActive, progress)
        } else copies.publish(checkActive, version) { wave ->
            checkActive()
            val model = if (version == AudioVersion.ENHANCED) openEnhancedDenoiser(context)
                else openMicDenoiser(context)
            model.use { filter ->
                val sink = CleanedPcm(wave, filter, checkActive, onSize = { bytes ->
                    check(copies.directory.usableSpace > bytes)
                }, progress = progress)
                decodeMeeting(original, sink)
                checkActive()
                sink.finish()
                check(version != AudioVersion.ENHANCED || !filter.degraded)
            }
        }
        copies.versions().also { checkNotNull(it.file(version)) }
    }

internal fun AudioCopies.recoverRoom(checkActive: () -> Unit = {}, progress: (Int) -> Unit = {}) {
    val speech = RoomSpeech(TapeAudioSource(micTape), TapeAudioSource(phoneTape), checkActive)
    publishRoom(checkActive, progress, speech::readPcm)
}

/** Both serial workers use the same stereo writer, padding only the shorter tape at its end. */
internal fun AudioCopies.publishRoom(
    checkActive: () -> Unit, progress: (Int) -> Unit = {}, readMic: (Long, Int) -> ShortArray
) {
    publish(checkActive, AudioVersion.ROOM) { wave ->
        checkActive()
        val phone = PcmTape(phoneTape)
        val micFrames = PcmTape(micTape).sampleCount()
        val phoneFrames = phone.sampleCount()
        val total = maxOf(micFrames, phoneFrames)
        check(directory.usableSpace > total * 4 + 44)
        var at = 0L
        var reported = -1
        while (at < total) {
            checkActive()
            val count = minOf(RoomSpeech.HOP.toLong(), total - at).toInt()
            val left = readMic(at, count)
            val right = phone.read(at, count)
            check(left.size == (micFrames - at).coerceIn(0, count.toLong()).toInt())
            check(right.size == (phoneFrames - at).coerceIn(0, count.toLong()).toInt())
            val stereo = ShortArray(count * 2)
            for (i in left.indices) stereo[i * 2] = left[i]
            for (i in right.indices) stereo[i * 2 + 1] = right[i]
            wave.append(stereo, 2)
            at += count
            val percent = minOf(at * 100 / total, 99L).toInt()
            if (percent != reported) {
                reported = percent
                progress(percent)
            }
        }
    }
}
