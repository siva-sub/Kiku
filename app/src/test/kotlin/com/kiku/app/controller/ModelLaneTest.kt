package com.kiku.app.controller

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelLaneTest {
    @Test fun `cleanup then notes then chat and no opportunistic loading during the queue`() = runBlocking {
        val trace = mutableListOf<String>()
        val lane = ModelLane { trace += "drain $it" }
        val release = CompletableDeferred<Unit>()
        val first = async(start = UNDISPATCHED) {
            lane.run(ModelStage.CLEANUP) {
                trace += "cleanup"
                release.await()
                trace += "closed"
            }
        }
        val notes = async(start = UNDISPATCHED) { lane.run(ModelStage.NOTES) { trace += "notes" } }
        val chat = async(start = UNDISPATCHED) { lane.run(ModelStage.CHAT) { trace += "chat" } }
        assertNull(lane.whenIdle { "should not warm" })
        assertEquals(listOf("drain CLEANUP", "cleanup"), trace)
        release.complete(Unit)
        first.await()
        notes.await()
        chat.await()
        assertEquals(listOf("drain CLEANUP", "cleanup", "closed", "drain NOTES", "notes",
            "drain CHAT", "chat"), trace)
        assertEquals("warm", lane.whenIdle { "warm" })
    }

    @Test fun `cancel a waiter without opening and do not overtake a native close`() = runBlocking {
        val lane = ModelLane {}
        val release = CompletableDeferred<Unit>()
        val owner = async(start = UNDISPATCHED) {
            lane.run(ModelStage.AUDIO) {
                try { awaitCancellation() } finally { withContext(NonCancellable) { release.await() } }
            }
        }
        val skip = async(start = UNDISPATCHED) { lane.run(ModelStage.CLEANUP) { error("opened cancelled work") } }
        skip.cancelAndJoin()
        owner.cancel()
        val next = async(start = UNDISPATCHED) { lane.run(ModelStage.NOTES) { true } }
        assertFalse(next.isCompleted)
        release.complete(Unit)
        assertTrue(next.await())
        assertFalse(lane.busy)
    }

    @Test fun `a preparation error or processing failure always frees the next slot`() = runBlocking {
        val lane = ModelLane { if (it == ModelStage.CHAT) error("cannot prepare") }
        assertTrue(runCatching { lane.run(ModelStage.CHAT) { false } }.isFailure)
        assertTrue(runCatching { lane.run(ModelStage.NOTES) { error("bad engine") } }.isFailure)
        val dictation = lane.acquire(ModelStage.DICTATION)
        assertTrue(lane.busy)
        dictation.close()
        dictation.close()
        assertEquals("ok", lane.run(ModelStage.CLEANUP) { "ok" })
    }
}
