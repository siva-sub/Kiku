package com.kiku.app.capture

import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.io.RandomAccessFile

/**
 * One stream's raw PCM tape, indexed by the session's common 16 kHz sample position.
 *
 * A capture stream rarely starts at session sample zero, and it stops and restarts across pause/resume. Writing
 * each chunk at its own [startSample] makes both cases honest: a late stream gets leading silence, and a resume
 * leaves the gap in place instead of pulling every later sample forward.
 *
 * One writer thread per tape (the stream's reader); [sampleCount] and [close] are called after that reader has
 * been joined. The file is not truncated on open, so a recovered prepare directory can be inspected as-is.
 */
class AlignedPcmTape(private val file: File) : Closeable {

    private var out: RandomAccessFile? = null
    private var writtenSamples = 0L
    private val writeBlock = ByteArray(WRITE_BLOCK_SAMPLES * CaptureAudio.BYTES_PER_SAMPLE)

    val path: File get() = file

    @Synchronized
    fun open() {
        if (out != null) return
        file.parentFile?.mkdirs()
        val stream = RandomAccessFile(file, "rw")
        writtenSamples = stream.length() / CaptureAudio.BYTES_PER_SAMPLE
        out = stream
    }

    @Synchronized
    fun sampleCount(): Long = writtenSamples

    /**
     * Writes [samples] at common index [startSample]. A gap is zero-padded; an overlap keeps what is already
     * on the tape and writes only the new tail. Returns the number of *audio* samples appended (padding is not
     * counted), so a caller can tell a real append from a wholly stale one.
     */
    @Synchronized
    fun append(startSample: Long, samples: ShortArray, count: Int = samples.size): Long {
        if (count <= 0) return 0
        val stream = out ?: error("AlignedPcmTape is not open")
        val required = startSample.coerceAtLeast(0)
        var from = 0
        if (required < writtenSamples) {
            val skipped = writtenSamples - required
            if (skipped >= count) return 0
            from = skipped.toInt()
            startSampleAt(stream, writtenSamples)
        } else if (required > writtenSamples) {
            padTo(stream, required)
        } else {
            startSampleAt(stream, writtenSamples)
        }
        writeSamples(stream, samples, from, count)
        val appended = count - from
        writtenSamples += appended
        return appended.toLong()
    }

    /**
     * Return the newly synced prefix, or null if unchanged. Only [TapeCheckpoint] uses the descriptor
     * outside the writer lock; the session stops that worker before closing the tape. Appends racing
     * sync are deliberately outside this prefix and will be covered by a later checkpoint.
     */
    internal fun checkpoint(savedSamples: Long, sync: (FileDescriptor) -> Unit): Long? {
        val (descriptor, samples) = synchronized(this) {
            val stream = out ?: return null
            if (writtenSamples <= savedSamples) return null
            stream.fd to writtenSamples
        }
        sync(descriptor)
        return samples
    }

    @Synchronized
    fun flush() {
        out?.fd?.sync()
    }

    @Synchronized
    override fun close() {
        val stream = out ?: return
        out = null
        runCatching { stream.fd.sync() }
        stream.close()
    }

    private fun padTo(stream: RandomAccessFile, targetSamples: Long) {
        startSampleAt(stream, writtenSamples)
        var remaining = targetSamples - writtenSamples
        while (remaining > 0) {
            val take = minOf(remaining, PAD_BLOCK_SAMPLES.toLong()).toInt()
            stream.write(SILENCE, 0, take * CaptureAudio.BYTES_PER_SAMPLE)
            writtenSamples += take
            remaining -= take
        }
    }

    private fun startSampleAt(stream: RandomAccessFile, sample: Long) {
        stream.seek(sample * CaptureAudio.BYTES_PER_SAMPLE)
    }

    private fun writeSamples(stream: RandomAccessFile, samples: ShortArray, from: Int, until: Int) {
        var index = from
        while (index < until) {
            val take = minOf(until - index, WRITE_BLOCK_SAMPLES)
            for (i in 0 until take) {
                val value = samples[index + i].toInt()
                writeBlock[i * 2] = (value and 0xFF).toByte()
                writeBlock[i * 2 + 1] = ((value shr 8) and 0xFF).toByte()
            }
            stream.write(writeBlock, 0, take * CaptureAudio.BYTES_PER_SAMPLE)
            index += take
        }
    }

    private companion object {
        const val WRITE_BLOCK_SAMPLES = 8_192
        const val PAD_BLOCK_SAMPLES = 8_192
        val SILENCE = ByteArray(PAD_BLOCK_SAMPLES * CaptureAudio.BYTES_PER_SAMPLE)
    }
}
