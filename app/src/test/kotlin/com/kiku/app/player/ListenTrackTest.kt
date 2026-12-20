package com.kiku.app.player

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ListenTrackTest {
    @Test fun `stereo audition duplicates only the chosen source without changing length or input`() {
        val samples = shortArrayOf(321, -791, -9, 12, 0, Short.MAX_VALUE)
        for ((choice, expected) in listOf(
            ListenTrack.BOTH to samples,
            ListenTrack.MIC to shortArrayOf(321, 321, -9, -9, 0, 0),
            ListenTrack.PHONE to shortArrayOf(-791, -791, 12, 12, Short.MAX_VALUE, Short.MAX_VALUE)
        )) {
            val input = ByteBuffer.allocate(14).order(ByteOrder.nativeOrder())
            input.putShort(42)
            samples.forEach { input.putShort(it) }
            input.flip().position(2)
            val output = ByteBuffer.allocate(12).order(ByteOrder.nativeOrder())
            choice.audition(input, output)
            assertFalse(input.hasRemaining())
            assertEquals(12, output.position())
            assertArrayEquals(expected, ShortArray(6) { output.getShort(it * 2) })
            assertArrayEquals(samples, ShortArray(6) { input.getShort(it * 2 + 2) })
        }
    }
}
