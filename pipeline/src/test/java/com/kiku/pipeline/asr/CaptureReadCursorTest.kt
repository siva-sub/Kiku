package com.kiku.pipeline.asr

import org.junit.Assert.*
import org.junit.Test

class CaptureReadCursorTest {
    @Test fun `live reads wait for a complete block but stop drains the tail`() {
        val cursor = CaptureReadCursor(4096)
        assertNull(cursor.next(4095, terminal = false))
        assertEquals(SampleRead(0, 4096), cursor.next(5000, terminal = false))
        cursor.advance(SampleRead(0, 4096))
        assertNull(cursor.next(5000, terminal = false))
        assertEquals(SampleRead(4096, 904), cursor.next(5000, terminal = true))
        cursor.advance(SampleRead(4096, 904))
        assertNull(cursor.next(5000, terminal = true))
    }

    @Test fun `streams have independent cursors and cannot advance over missing audio`() {
        val me = CaptureReadCursor(4096)
        val them = CaptureReadCursor(4096)
        me.advance(requireNotNull(me.next(4096, terminal = false)))
        assertEquals(4096L, me.offset)
        assertEquals(0L, them.offset)
        assertThrows(IllegalArgumentException::class.java) { me.advance(SampleRead(8192, 4096)) }
        assertThrows(IllegalArgumentException::class.java) { me.next(4095, terminal = true) }
    }
}
