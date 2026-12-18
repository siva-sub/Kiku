package com.kiku.app.files

import org.junit.Assert.assertArrayEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FileMixTest {
    @Test fun meetingMicrophoneAndRemoteAreBothAudibleAtTheirOwnTimes() {
        val stereo = shortArrayOf(12000, 0, 400, 0, -600, 0, 0, -10000, 0, 2500, 0, 600)
        assertArrayEquals(shortArrayOf(6000, 200, -300, -5000, 1250, 300), mono(stereo, 2))
        assertArrayEquals(stereo, mono(stereo, 1))
    }

    @Test fun invertedDuplicatedMicrophoneDoesNotCancelToSilence() {
        val stereo = shortArrayOf(500, -500, 3000, -3000, -10000, 10000, 5000, -5000)
        assertArrayEquals(shortArrayOf(500, 3000, -10000, 5000), mono(stereo, 2))
    }

    @Test fun floatStereoRetainsRightOnlySpeechAndClampsPeaks() {
        val floats = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        floats.putFloat(0f).putFloat(0.5f).putFloat(1.4f).putFloat(1.4f).flip()
        assertArrayEquals(shortArrayOf(8191, 32767), monoFrames(floats, 2, 4))
    }

    private fun mono(samples: ShortArray, channels: Int): ShortArray {
        val buffer = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        buffer.asShortBuffer().put(samples)
        return monoFrames(buffer, channels, 2)
    }
}
