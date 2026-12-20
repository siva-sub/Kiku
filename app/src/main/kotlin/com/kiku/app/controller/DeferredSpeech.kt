package com.kiku.app.controller

import com.kiku.app.audio.AudioVersion
import com.kiku.app.capture.CaptureRequest
import com.kiku.core.CaptureTier
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE_NEW

/** The queue follows archive, trash, restore and deletion. No paths or meeting data in preferences. */
internal class DeferredSpeech(private val directory: File) {
    private val marker = File(directory, "pending-speech")
    private val safe: Boolean get() = directory.canonicalFile == directory.absoluteFile
    val exists: Boolean get() = safe && Files.isRegularFile(marker.toPath(), NOFOLLOW_LINKS)

    fun queue(room: Boolean) {
        check(safe)
        Files.write(marker.toPath(), byteArrayOf(if (room) 1 else 0), CREATE_NEW)
    }

    fun requested(): AudioVersion {
        check(exists && marker.length() == 1L) { "This recording is no longer queued" }
        return if (marker.inputStream().use { it.read() } == 1) AudioVersion.ROOM else AudioVersion.ORIGINAL
    }

    fun clear(): Boolean = exists && marker.delete()
}

/** Never stack a room reference canceller with a device or close-talk filter. */
internal fun CaptureRequest.forMeeting(local: Boolean, room: Boolean, recordOnly: Boolean): CaptureRequest {
    val recover = local && room && tier != CaptureTier.MIC_ONLY
    return copy(roomRecovery = recover, deferSpeech = recordOnly,
        communicationEffects = communicationEffects && !recover,
        noiseSuppression = noiseSuppression && !recover && !recordOnly && !personalMic,
        personalMic = personalMic && !recover && !recordOnly)
}
