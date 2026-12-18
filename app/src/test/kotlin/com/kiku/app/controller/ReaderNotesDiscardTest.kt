package com.kiku.app.controller

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderNotesDiscardTest {
    @Test fun `permanent deletion forgets only that meetings pending notes`() = runTest {
        val writes = mutableListOf<Pair<String, String>>()
        val saver = ReaderNotesSaver(this,
            write = { id, text -> writes += id to text },
            onFailure = { throw AssertionError(it) },
            dispatcher = StandardTestDispatcher(testScheduler))
        saver.save("deleted", "Private draft")
        saver.save("kept", "Keep this draft exactly")
        saver.discard("deleted")
        advanceUntilIdle()
        saver.flushAll()
        assertNull(saver.pendingText("deleted"))
        assertEquals(listOf("kept" to "Keep this draft exactly"), writes)
    }
}
