package com.kiku.app.capture

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import com.kiku.pipeline.audio.PcmTape
import java.io.File
import java.nio.ByteOrder

/**
 * Writes the session's AAC/M4A with MediaCodec + MediaMuxer, streaming the tapes in chunks so an hour-long
 * meeting never sits in memory. Stereo is microphone-left / other-side-right (the same rule as Mixdown and
 * ADR-0002); a mic-only session is mono rather than a fabricated second channel.
 *
 * The PCM tapes are the source of truth and are never deleted here: ADR-0004's final pass re-decodes them at
 * exact VAD spans. A failure deletes only the partial container and returns the reason.
 *
 * Runs on the service's named finalize worker; MediaCodec/MediaMuxer are not touched from a capture read thread.
 */
@Suppress("TooGenericExceptionCaught") // MediaCodec and OEM codecs throw runtime exceptions; all map to a reason.
class M4aMuxer : AudioFinalizer {

    override fun finalizeAudio(me: PcmTape, them: PcmTape?, output: File): MuxOutcome {
        val reader = PcmChunkReader(me, them)
        if (reader.totalFrames <= 0L) return MuxOutcome(null, "no audio captured")
        output.parentFile?.mkdirs()
        output.delete()
        var writer: MuxWriter? = null
        return try {
            val active = MuxWriter(reader, output)
            writer = active
            active.encodeAll()
            active.release()
            writer = null
            if (output.length() > 0L) MuxOutcome(output, null) else MuxOutcome(null, "MediaMuxer wrote no samples")
        } catch (failure: Exception) {
            output.delete()
            MuxOutcome(null, failure.message ?: failure.javaClass.simpleName)
        } finally {
            runCatching { writer?.release() }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private class MuxWriter(private val reader: PcmChunkReader, output: File) {

        private var codec: MediaCodec? = null
        private var muxer: MediaMuxer? = null
        private val info = MediaCodec.BufferInfo()
        private var trackIndex = -1
        private var muxerStarted = false
        private var wroteSample = false
        private var released = false

        init {
            try {
                muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                codec = encoder
                encoder.configure(encoderFormat(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                encoder.start()
            } catch (failure: Exception) {
                release()
                throw failure
            }
        }

        fun encodeAll() {
            var frameOffset = 0L
            while (true) {
                val chunk = reader.readChunk() ?: break
                val presentationUs = frameOffset * 1_000_000L / CaptureAudio.SAMPLE_RATE_HZ
                queue(chunk, presentationUs)
                frameOffset += chunk.size / reader.channels
                drain(endOfStream = false)
            }
            queueEndOfStream()
            drain(endOfStream = true)
            check(wroteSample) { "MediaCodec produced no AAC samples" }
        }

        fun release() {
            if (released) return
            released = true
            val encoder = codec
            codec = null
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            val container = muxer
            muxer = null
            runCatching { if (muxerStarted) container?.stop() }
            runCatching { container?.release() }
        }

        private fun encoderFormat(): MediaFormat {
            val channels = reader.channels
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                CaptureAudio.SAMPLE_RATE_HZ,
                channels
            )
            format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            format.setInteger(MediaFormat.KEY_BIT_RATE, if (channels == 2) STEREO_BITRATE else MONO_BITRATE)
            format.setInteger(
                MediaFormat.KEY_MAX_INPUT_SIZE,
                reader.chunkFrames * channels * CaptureAudio.BYTES_PER_SAMPLE
            )
            return format
        }

        private fun queue(chunk: ShortArray, presentationUs: Long) {
            val encoder = codec ?: error("encoder is released")
            queueAt(encoder, awaitInput(encoder), chunk, presentationUs)
        }

        // MediaCodec may hold all its input slots until we consume some output. This also applies
        // to the final empty input used to flush a partially filled AAC frame.
        private fun awaitInput(encoder: MediaCodec): Int {
            repeat(MAX_INPUT_ATTEMPTS) {
                val index = encoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                if (index >= 0) return index
                drain(endOfStream = false)
            }
            error("MediaCodec input stalled")
        }

        private fun queueAt(encoder: MediaCodec, index: Int, chunk: ShortArray, presentationUs: Long) {
            val input = encoder.getInputBuffer(index) ?: error("MediaCodec returned a null input buffer")
            input.clear()
            check(input.remaining() >= chunk.size * CaptureAudio.BYTES_PER_SAMPLE) {
                "MediaCodec input buffer is smaller than one PCM chunk"
            }
            input.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(chunk)
            encoder.queueInputBuffer(index, 0, chunk.size * CaptureAudio.BYTES_PER_SAMPLE, presentationUs, 0)
        }

        private fun queueEndOfStream() {
            val encoder = codec ?: error("encoder is released")
            val index = awaitInput(encoder)
            encoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        }

        private fun drain(endOfStream: Boolean) {
            val encoder = codec ?: error("encoder is released")
            var idleAttempts = 0
            while (true) {
                // Poll while feeding PCM. A missing packet is normal between input chunks; only
                // the final flush has to wait here for delayed frames and the end marker.
                val index = encoder.dequeueOutputBuffer(info, if (endOfStream) CODEC_TIMEOUT_US else 0L)
                if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!endOfStream) return
                    check(++idleAttempts <= MAX_EOS_ATTEMPTS) { "MediaCodec did not signal end-of-stream" }
                } else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    startMuxer(encoder)
                } else if (index >= 0) {
                    if (writeOutput(encoder, index)) return
                }
            }
        }

        private fun startMuxer(encoder: MediaCodec) {
            check(!muxerStarted) { "MediaCodec format changed after muxer start" }
            val container = muxer ?: error("muxer is released")
            trackIndex = container.addTrack(encoder.outputFormat)
            container.start()
            muxerStarted = true
        }

        /** Writes one encoded buffer; returns true when the encoder signalled end-of-stream. */
        private fun writeOutput(encoder: MediaCodec, index: Int): Boolean {
            val buffer = encoder.getOutputBuffer(index)
            val payload = buffer != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
            if (payload) {
                check(muxerStarted && trackIndex >= 0) { "encoded audio arrived before the muxer started" }
                buffer?.position(info.offset)
                buffer?.limit(info.offset + info.size)
                val container = muxer ?: error("muxer is released")
                container.writeSampleData(trackIndex, buffer ?: error("null output buffer"), info)
                wroteSample = true
            }
            encoder.releaseOutputBuffer(index, false)
            return info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
        }
    }

    private companion object {
        const val CODEC_TIMEOUT_US = 10_000L
        const val MAX_INPUT_ATTEMPTS = 100
        const val MAX_EOS_ATTEMPTS = 100

        /** 16 kHz stereo needs more than the 32 kbps a mono encode gets away with; 96 kbps is ample for speech. */
        const val STEREO_BITRATE = 96_000
        const val MONO_BITRATE = 64_000
    }
}
