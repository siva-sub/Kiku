package com.kiku.app.controller

import com.kiku.app.audio.CleanWave
import com.kiku.app.capture.PcmChunkReader
import com.kiku.core.CaptureTier
import com.kiku.core.SessionPhase
import com.kiku.pipeline.audio.Mixdown
import com.kiku.pipeline.audio.PcmTape
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.session.SessionStore
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

/**
 * Runs on the sessions IO worker, under the same lock as trash and archive. Never scan audio directories:
 * a pre-roll without a committed meeting is not permission to save it. Yield between bounded PCM blocks
 * if another capture starts. Recovery publishes audio and an offer to transcribe, never starts inference.
 */
internal fun recoverInterruptedMeetings(store: SessionStore, busy: () -> Boolean): List<String> =
    synchronized(store) {
        if (busy()) return@synchronized emptyList()
        store.recoverable().filter { id ->
            try {
                !busy() && store.finishInterrupted(id, busy)
            } catch (_: IOException) {
                false // Full storage or a missing tape: keep the existing recovery card for a retry.
            } catch (_: IllegalStateException) {
                false // A failed seal or existing invalid queue marker must not hide other meetings.
            }
        }
    }

private fun SessionStore.finishInterrupted(id: String, busy: () -> Boolean): Boolean {
    val meta = metadata(id) ?: return false
    // A finished recording can have an older phase in its journal. Never requeue an opt-out.
    if (meta.phase != SessionPhase.RECORDING && meta.phase != SessionPhase.STOPPING) return false
    val directory = audioDirectory(id)
    val trail = jsonl(id)
    if (directory.canonicalFile != directory.absoluteFile || !trail.regularOrMissing()) return false
    val reader = interruptedTapes(directory, meta.captureTier) ?: return false
    if (!reader.publishRecording(directory, busy) || busy()) return false

    val queue = DeferredSpeech(directory)
    if (queue.exists) queue.requested() else queue.queue(room = false)
    val end = meta.startedAtMs + reader.totalFrames * 1000 / PcmTape.SAMPLE_RATE_HZ
    val lines = transcript(id)
    trail.terminateRecord()
    val done = SessionEvent.Phase(id, System.currentTimeMillis(), SessionPhase.DONE,
        "Recovered recording · queued for on-device transcription")
    check(append(done))
    writeMeeting(meta.copy(endedAtMs = end, phase = SessionPhase.DONE), meta.title?.text ?: "Meeting", null, lines)
    return true
}

private fun File.terminateRecord() {
    // A killed append can leave the last complete event without its line separator.
    if (length() > 0) RandomAccessFile(this, "rw").use { file ->
        file.seek(file.length() - 1)
        if (file.read() != '\n'.code) file.write('\n'.code)
    }
}

private fun interruptedTapes(directory: File, tier: CaptureTier): PcmChunkReader? {
    val mic = File(directory, "me.pcm")
    val phone = File(directory, "them.pcm")
    if (!mic.regularOrMissing() || !phone.regularOrMissing()) return null
    val remote = PcmTape(phone).takeIf { tier != CaptureTier.MIC_ONLY && it.sampleCount() > 0 }
    return PcmChunkReader(PcmTape(mic), remote)
}

private fun File.regularOrMissing() =
    Files.notExists(toPath(), NOFOLLOW_LINKS) || Files.isRegularFile(toPath(), NOFOLLOW_LINKS)

/** A crash during AAC mux can leave an unplayable m4a alongside the sealed WAV. Keep both. */
internal fun recoveredPlayback(directory: File): File? = File(directory, "meeting.wav").takeIf {
    Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS) && it.length() > 44
}

private fun PcmChunkReader.publishRecording(directory: File, busy: () -> Boolean): Boolean {
    val size = totalFrames * channels * PcmTape.BYTES_PER_SAMPLE
    if (size !in 1..(0xffffffffL - 36)) return false
    val target = File(directory, "meeting.wav")
    if (!Files.notExists(target.toPath(), NOFOLLOW_LINKS)) {
        // A previous recovery may have been killed between the atomic move and the markdown save.
        if (recoveredPlayback(directory) == null || target.length() != size + 44) return false
        val header = ByteArray(44)
        RandomAccessFile(target, "r").use { it.readFully(header) }
        return header.contentEquals(Mixdown.wavHeader(size.toInt(), channels))
    }
    val partial = File(directory, ".meeting.wav.part")
    if (!partial.regularOrMissing()) return false
    try {
        RandomAccessFile(partial, "rw").use { file ->
            file.setLength(0)
            val wave = CleanWave(file)
            while (!busy()) {
                val chunk = readChunk() ?: break
                wave.append(chunk, channels)
            }
            if (busy() || file.length() != size + 44) return false
            wave.seal()
        }
        Files.move(partial.toPath(), target.toPath(), ATOMIC_MOVE)
        return true
    } finally {
        partial.delete()
    }
}
