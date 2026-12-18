// Platform boundaries catch OEM-thrown runtime exceptions and map them to named CaptureErrors; Error is not caught.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.capture

import com.kiku.core.Stream
import java.io.IOException

/**
 * One source's blocking read loop on its own named thread. It writes every chunk to the aligned tape at the
 * session sample position, then hands it to the dispatcher. A read returning after stop is not retained:
 * pause, mute and revocation also use stop. The per-run diagnostic counts these samples separately.
 *
 * Levels and the once-per-second `KikuCapture: rms=` marker are produced from the same buffer that was written,
 * so the meter and the recording cannot disagree. A stream that returns digital silence for ten seconds raises
 * one silent event, with the platform's own silenced flag included — never a silent gap without a report.
 */
class PcmStreamReader(
    private val source: PcmSource,
    private val clock: SessionTimebase,
    private val tape: AlignedPcmTape,
    private val onChunk: (Stream, ShortArray, Long, Float) -> Unit,
    private val onRms: (Stream, Double, Long) -> Unit,
    private val onSilence: (Stream, Boolean, Boolean) -> Unit,
    private val onFailure: (Stream, Throwable) -> Unit,
    private val onTiming: (String) -> Unit = {}
) {

    private var thread: Thread? = null
    private var nextSample = -1L
    private var lastRmsMs = -1L
    private var zeroRunSamples = 0L
    private var silentReported = false

    @Volatile
    private var running = false

    val stream: Stream get() = source.stream

    @Synchronized
    fun start() {
        if (thread?.isAlive == true) {
            check(running) { "previous capture reader is still stopping" }
            return
        }
        source.start()
        running = true
        val worker = Thread({
            val timing = ReadTiming()
            try {
                runLoop(timing)
            } finally {
                onTiming(timing.summary(stream))
            }
        }, "KikuCapture-${stream.name.lowercase()}")
        worker.isDaemon = true
        thread = worker
        worker.start()
    }

    /** Stops the source first, which unblocks [PcmSource.read]; a self-call from the read loop does not join. */
    fun stop() {
        val worker = synchronized(this) {
            running = false
            // Keep ownership until exit. A stuck read must not resume on a later start's running flag.
            thread
        }
        runCatching { source.stop() }.onFailure { if (worker?.isAlive == true) onFailure(stream, it) }
        if (worker != null && worker !== Thread.currentThread()) {
            worker.join(JOIN_TIMEOUT_MS)
            if (worker.isAlive) onFailure(stream, IllegalStateException("capture reader did not stop"))
        }
    }

    private fun runLoop(timing: ReadTiming) {
        val buffer = ShortArray(CaptureAudio.CHUNK_SAMPLES)
        while (running) {
            val read = try {
                source.read(buffer)
            } catch (failure: Exception) {
                if (running) onFailure(stream, failure)
                return
            }
            if (!running) {
                timing.afterStop = read.coerceAtLeast(0)
                return
            }
            if (read < 0) {
                onFailure(stream, IllegalStateException("${source.stream} read returned $read"))
                return
            }
            if (read == 0) {
                java.lang.Thread.sleep(READ_RETRY_MS)
                continue
            }
            val atSample = samplePosition(read)
            try {
                val appended = tape.append(atSample, buffer, read)
                timing.record(atSample, read, appended)
            } catch (failure: IOException) {
                onFailure(stream, failure)
                return
            }
            nextSample = atSample + read
            val peak = AudioLevels.peak(buffer, 0, read)
            onChunk(stream, buffer.copyOf(read), atSample, peak)
            reportLevels(buffer, read, peak)
        }
    }

    private fun samplePosition(read: Int): Long {
        val fromClock = (clock.samples() - read).coerceAtLeast(0L)
        return if (nextSample < 0) fromClock else maxOf(nextSample, fromClock)
    }

    /** Only consecutive reads of this run count as clock gaps. Do not count late starts or mute intervals. */
    private class ReadTiming {
        var afterStop = 0
        private var captured = 0L
        private var skipped = 0L
        private var end = 0L
        private var gaps = 0L
        private var total = 0L
        private var maximum = 0L

        fun record(start: Long, read: Int, appended: Long) {
            if (captured > 0 && start > end) {
                gaps++
                total += start - end
                maximum = maxOf(maximum, start - end)
            }
            end = start + read
            captured += read
            skipped += read - appended
        }

        fun summary(stream: Stream) = "readClock=${stream.name} samples=$captured gaps=$gaps " +
            "gapSamples=$total maxGapSamples=$maximum overlapSkipped=$skipped afterStopSamples=$afterStop"
    }

    private fun reportLevels(buffer: ShortArray, read: Int, peak: Float) {
        val elapsedMs = clock.elapsedMs()
        if (elapsedMs - lastRmsMs >= RMS_INTERVAL_MS) {
            lastRmsMs = elapsedMs
            onRms(stream, AudioLevels.rmsDb(buffer, read), elapsedMs / 1000)
        }
        if (peak <= 0f) {
            zeroRunSamples += read
            if (!silentReported && zeroRunSamples >= SILENCE_SAMPLES) {
                silentReported = true
                onSilence(stream, true, source.silenced)
            }
        } else {
            zeroRunSamples = 0
            if (silentReported) {
                silentReported = false
                onSilence(stream, false, false)
            }
        }
    }

    private companion object {
        const val JOIN_TIMEOUT_MS = 2_000L
        const val READ_RETRY_MS = 2L
        const val RMS_INTERVAL_MS = 1_000L
        /** Ten seconds of digital silence is a wiring problem, not a quiet room. */
        const val SILENCE_SAMPLES = 10L * CaptureAudio.SAMPLE_RATE_HZ
    }
}
