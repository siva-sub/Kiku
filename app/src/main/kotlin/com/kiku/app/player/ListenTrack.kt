package com.kiku.app.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer

/** A temporary listening choice only. Never used by export, capture, or speech recognition. */
internal enum class ListenTrack(val label: String) {
    BOTH("Both inputs"), MIC("Microphone only"), PHONE("Phone audio only");

    fun audition(input: ByteBuffer, output: ByteBuffer) {
        if (this == BOTH) {
            output.put(input)
            return
        }
        while (input.remaining() >= 4) {
            val left = input.short
            val right = input.short
            val selected = if (this == MIC) left else right
            output.putShort(selected).putShort(selected)
        }
        if (input.hasRemaining()) output.put(input)
    }
}

/** Media3’s playback thread reuses one output buffer sized to the largest decoded block. */
@androidx.media3.common.util.UnstableApi
internal class AuditionProcessor : BaseAudioProcessor() {
    @Volatile var track: ListenTrack = ListenTrack.BOTH

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (inputAudioFormat.channelCount == 2 && inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) {
            inputAudioFormat
        } else AudioProcessor.AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        // Media3 polls before the first frame and after reset. Both buffers would be its shared
        // EMPTY_BUFFER then, and ByteBuffer.put rejects even an empty self-copy.
        if (!inputBuffer.hasRemaining()) return
        val out = replaceOutputBuffer(inputBuffer.remaining())
        track.audition(inputBuffer, out)
        out.flip()
    }
}

@androidx.media3.common.util.UnstableApi
internal class ListeningRenderers(context: Context, private val processor: AuditionProcessor) :
    DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean,
        enableAudioOutputPlaybackParameters: Boolean): AudioSink = DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(false)
        .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParameters)
        .setAudioProcessors(arrayOf(processor))
        .build()
}
