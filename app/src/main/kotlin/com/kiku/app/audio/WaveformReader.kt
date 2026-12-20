package com.kiku.app.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

private const val MAX_WINDOW_MS = 90_000L
private const val MAX_BINS = 16_384
private const val CODEC_WAIT_US = 10_000L
private const val MAX_IDLE_POLLS = 200
private const val AAC_PREROLL_US = 128_000L
private val waveformWorker = Dispatchers.IO.limitedParallelism(1)

/**
 * Real, peak-normalized amplitudes in [startMs, endMs), or null for unreadable/unsupported audio,
 * an empty interval, more than 90 seconds or an invalid bin count. The shared serial IO worker
 * holds at most one extractor and codec, even when a scrub replaces an in-flight request.
 */
internal suspend fun readWaveform(file: File, startMs: Long, endMs: Long, bins: Int): FloatArray? {
    if (bins !in 1..MAX_BINS) return null
    return readWindow(file, startMs, endMs, MAX_WINDOW_MS) { start, end -> WaveformPeaks(start, end, bins) }
}

/** Signed mono, not peak-normalized: preserve the original speech level for recognition.
 * Accept only Kiku’s 16 kHz WAV and AAC/M4A recordings and at most 30 s per seek. */
internal suspend fun readClip16k(file: File, startMs: Long, endMs: Long): FloatArray? {
    if (!file.extension.equals("wav", true) && !file.extension.equals("m4a", true)) return null
    return readWindow(file, startMs, endMs, 30_000L, ::Clip16k)
}

@Suppress("TooGenericExceptionCaught") // Malformed containers and codec failures have no usable window.
private suspend fun readWindow(
    file: File, startMs: Long, endMs: Long, limitMs: Long, sink: (Long, Long) -> WindowPcm
): FloatArray? =
    withContext(waveformWorker) {
        ensureActive()
        if (startMs < 0 || endMs > Long.MAX_VALUE / 1000) return@withContext null
        if (endMs - startMs !in 1..limitMs) return@withContext null
        try {
            if (!file.isFile) return@withContext null
            val start = startMs * 1000
            val end = endMs * 1000
            val output = sink(start, end)
            if (RecordingDecoder(start, end, output).read(file)) output.finish() else null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            ensureActive()
            null
        } catch (_: RuntimeException) {
            ensureActive()
            null
        }
    }

/** Decode once, preserving packet timestamps and channel order; the caller owns cancellation and output. */
internal suspend fun decodeMeeting(file: File, sink: DecodedPcm) {
    check(RecordingDecoder(0, Long.MAX_VALUE, sink).read(file))
}

private class RecordingDecoder(private val startUs: Long, private val endUs: Long, private val sink: DecodedPcm) {

    suspend fun read(file: File): Boolean {
        val extractor = MediaExtractor()
        try {
            file.inputStream().use { extractor.setDataSource(it.fd) }
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return false
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return false
            if (sink !is WaveformPeaks && mime != MediaFormat.MIMETYPE_AUDIO_AAC &&
                mime != MediaFormat.MIMETYPE_AUDIO_RAW) return false
            val durationUs = format.getLong(MediaFormat.KEY_DURATION, 0L)
            if (durationUs > 0 && startUs >= durationUs) return false
            sink.begin(durationUs, format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            // Warm the AAC overlap state with two 1024-sample frames at Kiku’s 16 kHz.
            val seekUs = if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) startUs - AAC_PREROLL_US else startUs
            if (seekUs > 0) extractor.seekTo(seekUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            // A non-seekable source must not turn a scrub into a decode from the file’s beginning.
            if (extractor.sampleTrackIndex < 0 || extractor.sampleTime < startUs - 2_000_000L) return false
            if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) readPcm(extractor, format)
            else decode(extractor, format, mime)
            return true
        } finally {
            extractor.release()
        }
    }

    private suspend fun readPcm(extractor: MediaExtractor, format: MediaFormat) {
        val buffer = ByteBuffer.allocateDirect(256 * 1024)
        while (extractor.sampleTrackIndex >= 0 && extractor.sampleTime < endUs) {
            currentCoroutineContext().ensureActive()
            val pts = extractor.sampleTime
            buffer.clear()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            require(size > 0)
            buffer.position(0).limit(size)
            consume(buffer, pts, format)
            extractor.advance()
        }
    }

    private suspend fun decode(extractor: MediaExtractor, format: MediaFormat, mime: String) {
        val codec = MediaCodec.createDecoderByType(mime)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            pump(codec, extractor)
        } finally {
            codec.release()
        }
    }

    private suspend fun pump(codec: MediaCodec, extractor: MediaExtractor) {
        val info = MediaCodec.BufferInfo()
        var sentEnd = false
        var idle = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val input = if (sentEnd) -1 else codec.dequeueInputBuffer(0)
            if (input >= 0) sentEnd = queue(codec, input, extractor)
            val index = codec.dequeueOutputBuffer(info, if (input >= 0) 0 else CODEC_WAIT_US)
            if (index >= 0) {
                drain(codec, index, info)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            idle = if (input < 0 && index == MediaCodec.INFO_TRY_AGAIN_LATER) idle + 1 else 0
            check(idle < MAX_IDLE_POLLS) { "Audio decoder stalled" }
        }
    }

    /** Queue EOS at the visible boundary, then drain already queued frames using their output PTS. */
    private fun queue(codec: MediaCodec, index: Int, extractor: MediaExtractor): Boolean {
        if (extractor.sampleTrackIndex >= 0 && extractor.sampleTime < endUs) {
            val input = requireNotNull(codec.getInputBuffer(index))
            input.clear()
            val size = extractor.readSampleData(input, 0)
            if (size > 0) {
                codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                extractor.advance()
                return false
            }
        }
        val eof = if (endUs == Long.MAX_VALUE) 0L else endUs
        codec.queueInputBuffer(index, 0, 0, eof, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        return true
    }

    private fun drain(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
        try {
            if (info.size <= 0 || info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return
            val buffer = requireNotNull(codec.getOutputBuffer(index))
            buffer.position(info.offset).limit(info.offset + info.size)
            consume(buffer, info.presentationTimeUs, codec.getOutputFormat(index))
        } finally {
            codec.releaseOutputBuffer(index, false)
        }
    }

    private fun consume(buffer: ByteBuffer, ptsUs: Long, format: MediaFormat) {
        sink.add(
            buffer, ptsUs, format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
            format.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
            format.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        )
    }
}
