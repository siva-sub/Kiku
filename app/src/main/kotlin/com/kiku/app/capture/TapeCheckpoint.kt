package com.kiku.app.capture

import com.kiku.core.Stream
import java.io.Closeable
import java.io.FileDescriptor
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * One named worker and one fixed-delay task per committed session. A slow sync cannot queue more work or
 * hold either reader lock. A pause or a stopped remote still gets its last dirty prefix synced.
 */
internal class TapeCheckpoint(
    me: AlignedPcmTape?,
    them: AlignedPcmTape?,
    private val diagnostics: CaptureDiagnostics,
    intervalMs: Long = 1_000L,
    private val sync: (FileDescriptor) -> Unit = FileDescriptor::sync
) : Closeable {
    private val microphone = Track(Stream.ME, me)
    private val remote = Track(Stream.THEM, them)
    private val worker = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "KikuTapeCheckpoint").apply { isDaemon = true }
    }

    init {
        worker.scheduleWithFixedDelay(::checkpoint, intervalMs, intervalMs, TimeUnit.MILLISECONDS)
    }

    @Synchronized
    private fun checkpoint() {
        if (worker.isShutdown) return
        microphone.save()
        remote.save()
    }

    /** Drain any active sync before finalization or cancellation can close the descriptors. */
    @Synchronized
    override fun close() {
        worker.shutdown()
    }

    private inner class Track(private val stream: Stream, private val tape: AlignedPcmTape?) {
        private var savedSamples = 0L
        private var reportedFailure = false

        fun save() {
            val samples = try {
                tape?.checkpoint(savedSamples, sync) ?: return
            } catch (_: IOException) {
                // Keep this prefix dirty for retry, but do not block the other stream or flood diagnostics.
                if (!reportedFailure) diagnostics.info("checkpoint=FAILED stream=${stream.name}")
                reportedFailure = true
                return
            }
            if (savedSamples == 0L) diagnostics.info("checkpoint=SYNCED stream=${stream.name}")
            savedSamples = samples
        }
    }
}
