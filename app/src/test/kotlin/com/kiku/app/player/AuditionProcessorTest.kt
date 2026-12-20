package com.kiku.app.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor
import com.google.common.collect.ImmutableList
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AuditionProcessorTest {
    private val processor = AuditionProcessor()
    private val pipeline = AudioProcessingPipeline(ImmutableList.of(processor))
    private val stereo = AudioProcessor.AudioFormat(16_000, 2, C.ENCODING_PCM_16BIT)

    @Test fun `polling a fresh or reset stereo sink before its first sample keeps both inputs playable`() {
        repeat(2) {
            assertEquals(stereo, pipeline.configure(stereo))
            pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
            assertFalse(pipeline.output.hasRemaining())
            pipeline.queueInput(frame())
            val output = pipeline.output
            assertEquals(143.toShort(), output.short)
            assertEquals((-592).toShort(), output.short)
            pipeline.queueEndOfStream()
            assertTrue(pipeline.isEnded)
            pipeline.reset()
        }
    }

    @Test fun `switching inputs flushes queued frames and keeps the new choice after a mono source`() {
        pipeline.configure(stereo)
        pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
        for (track in listOf(ListenTrack.MIC, ListenTrack.PHONE, ListenTrack.BOTH)) {
            pipeline.queueInput(frame())
            processor.track = track
            pipeline.configure(AudioProcessor.AudioFormat(16_000, 1, C.ENCODING_PCM_16BIT))
            pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
            assertFalse(pipeline.isOperational)
            pipeline.configure(stereo)
            pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
            assertFalse(pipeline.output.hasRemaining())
            pipeline.queueInput(frame())
            val output = pipeline.output
            assertEquals((if (track == ListenTrack.PHONE) -592 else 143).toShort(), output.short)
            assertEquals((if (track == ListenTrack.MIC) 143 else -592).toShort(), output.short)
            assertFalse(output.hasRemaining())
        }
    }

    private fun frame() = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).apply {
        putShort(143).putShort(-592).flip()
    }

    @Test fun `mono and unsupported formats bypass audition even after stereo playback`() {
        for (format in listOf(
            AudioProcessor.AudioFormat(16_000, 1, C.ENCODING_PCM_16BIT),
            AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)
        )) {
            pipeline.configure(stereo)
            pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
            assertEquals(format, pipeline.configure(format))
            pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
            assertFalse(pipeline.isOperational)
        }
    }
}
