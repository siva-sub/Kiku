package com.kiku.app.files

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.kiku.pipeline.audio.PcmResampler
import com.kiku.pipeline.audio.PcmTape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The imported recording is mixed/unknown identity; its channels must never be labelled You by assumption. */
data class ImportedAudio(val file: File, val durationMs: Long, val originalRate: Int, val originalChannels: Int)

/** MediaExtractor/Codec decoder on a bounded IO worker, streaming into a crash-safe mono 16 kHz tape. */
class AudioImport(private val context: Context) {
    suspend fun decode(uri: Uri, target: File, progress: (Double) -> Unit): ImportedAudio =
        withContext(Dispatchers.IO) {
            val extractor = MediaExtractor()
            var decoder: MediaCodec? = null
            var started = false
            val temporary = File(target.parentFile, "${target.name}.part")
            check(temporary.parentFile?.isDirectory == true || temporary.parentFile?.mkdirs() == true)
            if (temporary.exists()) check(temporary.delete())
            val tape = PcmTape(temporary)
            try {
                extractor.setDataSource(context, uri, null)
                val track = (0 until extractor.trackCount).firstOrNull {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                } ?: error("The selected file has no audio track")
                extractor.selectTrack(track)
                val format = extractor.getTrackFormat(track)
                val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
                val inputRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val inputChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0
                val pcm = PcmConsumer(tape, inputRate, inputChannels)
                if (mime == "audio/raw") {
                    val data = ByteBuffer.allocateDirect(256 * 1024).order(ByteOrder.LITTLE_ENDIAN)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        data.clear()
                        val size = extractor.readSampleData(data, 0)
                        if (size < 0) break
                        data.position(0); data.limit(size)
                        pcm.consume(data, format)
                        progress(fraction(extractor.sampleTime, durationUs))
                        extractor.advance()
                    }
                } else {
                    val codec = MediaCodec.createDecoderByType(mime)
                    decoder = codec
                    codec.configure(format, null, null, 0)
                    codec.start(); started = true
                    val info = MediaCodec.BufferInfo()
                    var inputEnded = false
                    var outputEnded = false
                    var outputFormat = format
                    while (!outputEnded) {
                        currentCoroutineContext().ensureActive()
                        if (!inputEnded) {
                            val index = codec.dequeueInputBuffer(10_000)
                            if (index >= 0) {
                                val input = requireNotNull(codec.getInputBuffer(index))
                                val size = extractor.readSampleData(input, 0)
                                if (size < 0) {
                                    codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputEnded = true
                                } else {
                                    codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                                    extractor.advance()
                                }
                            }
                        }
                        val index = codec.dequeueOutputBuffer(info, 10_000)
                        when {
                            index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> outputFormat = codec.outputFormat
                            index >= 0 -> {
                                val output = requireNotNull(codec.getOutputBuffer(index))
                                output.position(info.offset); output.limit(info.offset + info.size)
                                if (info.size > 0) pcm.consume(output, outputFormat)
                                progress(fraction(info.presentationTimeUs, durationUs))
                                outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                                codec.releaseOutputBuffer(index, false)
                            }
                        }
                    }
                }
                pcm.finish()
                check(tape.sampleCount() > 0) { "The audio decoder returned no samples" }
                check(!target.exists()) { "Import target already exists" }
                check(temporary.renameTo(target)) { "Could not seal the imported audio" }
                progress(1.0)
                ImportedAudio(target, tapeDuration(target), inputRate, inputChannels)
            } finally {
                if (started) runCatching { decoder?.stop() }
                decoder?.release()
                extractor.release()
                if (temporary.exists()) temporary.delete()
            }
        }

    private fun fraction(atUs: Long, durationUs: Long): Double =
        if (durationUs <= 0) 0.0 else (atUs.toDouble() / durationUs).coerceIn(0.0, 1.0)
    private fun tapeDuration(file: File): Long = file.length() / 2 * 1000 / 16_000
}

private class PcmConsumer(private val tape: PcmTape, initialRate: Int, initialChannels: Int) {
    private var rate = initialRate
    private var channels = initialChannels
    private var resampler = PcmResampler(initialRate)
    private var wroteSamples = false

    fun consume(buffer: ByteBuffer, format: MediaFormat) {
        val newRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val newChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        if (newRate != rate) {
            check(!wroteSamples) { "The file changes sample rate mid-track; import was stopped instead of losing time alignment" }
            rate = newRate; resampler = PcmResampler(rate)
        }
        channels = newChannels
        val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) format.getInteger(MediaFormat.KEY_PCM_ENCODING)
            else AudioFormat.ENCODING_PCM_16BIT
        val bytes = when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> 2
            AudioFormat.ENCODING_PCM_FLOAT -> 4
            else -> error("Unsupported decoded PCM encoding $encoding")
        }
        val samples = monoFrames(buffer, channels, bytes)
        tape.append(resampler.accept(samples))
        wroteSamples = wroteSamples || samples.isNotEmpty()
    }

    fun finish() { tape.append(resampler.finish()) }
}

/** Keep both sides of stereo meetings. A strongly phase-cancelled block uses its loudest single channel. */
internal fun monoFrames(buffer: ByteBuffer, channels: Int, bytes: Int): ShortArray {
    require(channels in 1..64 && (bytes == 2 || bytes == 4))
    buffer.order(ByteOrder.LITTLE_ENDIAN)
    val start = buffer.position()
    val frames = ShortArray(buffer.remaining() / (bytes * channels))
    val energy = LongArray(channels)
    var mixedEnergy = 0L
    for (i in frames.indices) {
        var sum = 0
        for (channel in 0 until channels) {
            val sample = buffer.nextSample(bytes)
            energy[channel] += sample.toLong() * sample
            sum += sample
        }
        val average = sum / channels
        frames[i] = average.toShort()
        mixedEnergy += average.toLong() * average
    }
    val strongest = energy.indices.maxBy { energy[it] }
    if (channels > 1 && mixedEnergy * channels * channels < energy[strongest] / 8) {
        for (i in frames.indices) {
            buffer.position(start + (i * channels + strongest) * bytes)
            frames[i] = buffer.nextSample(bytes).toShort()
        }
        buffer.position(start + frames.size * channels * bytes)
    }
    return frames
}

private fun ByteBuffer.nextSample(bytes: Int) =
    if (bytes == 2) short.toInt() else (float.coerceIn(-1f, 1f) * 32767).toInt()
