package com.kiku.app.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileQueueTest {
    @Test fun strictlySerialAndWholeBatchOrNothing() {
        val q = FileQueue<String>(limit = 3)
        assertFalse(q.add(emptyList()))
        assertTrue(q.add(listOf("A", "B")))
        assertEquals("A", q.next())
        assertFalse(q.add(listOf("B", "C")))
        assertFalse(q.add(listOf("A")))
        assertFalse(q.add(listOf("C", "D", "E")))
        assertTrue(q.add(listOf("C", "D")))
        assertEquals(3, q.remaining)
        assertEquals(listOf("B", "C", "D", null), List(4) { q.next() })
        assertEquals(4, q.position)
        assertFalse(q.add(listOf("late")))
    }

    @Test fun stopDiscardsWaitingFilesAndCannotRestartThisBatch() {
        val q = FileQueue<String>()
        assertFalse(q.add(listOf("A", "A")))
        assertTrue(q.add(listOf("A", "B")))
        assertEquals("A", q.next())
        q.stop()
        assertEquals(0, q.remaining)
        assertEquals(null, q.next())
        assertFalse(q.add(listOf("C")))
    }
}
