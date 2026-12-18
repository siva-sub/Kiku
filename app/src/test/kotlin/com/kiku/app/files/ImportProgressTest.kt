@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.kiku.app.files

import com.kiku.app.controller.AppSnapshot
import com.kiku.core.SessionPhase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportProgressTest {
    private val active = AppSnapshot(
        importingAudio = true, importBatchId = "batch-a", importPosition = 2, importRemaining = 3,
        phase = SessionPhase.TRANSCRIBING, status = "Opening personal.m4a", provisional = "spoken words"
    )

    @Test fun `only the active batch can be stopped even if the next action is a microphone recording`() {
        val progress = ImportProgress.from(active)
        assertTrue(progress.matches("batch-a"))
        assertFalse(progress.matches("batch-b"))
        assertFalse(progress.matches(null))
        assertFalse(ImportProgress.from(active.copy(importBatchId = null)).matches(null))
        val recording = active.copy(importingAudio = false, phase = SessionPhase.RECORDING)
        assertFalse(ImportProgress.from(recording).matches("batch-a"))
        assertFalse(ImportProgress.from(null).matches("batch-a"))
    }

    @Test fun `a rerun or pending permission has a useful private status`() {
        val fresh = active.copy(reprocessing = true, importRemaining = 0, finalProgress = 0.2)
        assertEquals("New transcript · 20%", ImportProgress.from(fresh).text)
        val pending = fresh.copy(pendingEgressRole = com.kiku.pipeline.gateway.Role.ASR)
        assertEquals("Open Kiku to approve audio sharing", ImportProgress.from(pending).text)
    }

    @Test fun `only file counts and per-file progress are published`() {
        val opening = ImportProgress.from(active)
        assertEquals("File 2 of 5", opening.text)
        assertNull(opening.percent)
        val processing = ImportProgress.from(active.copy(finalProgress = 0.75))
        assertEquals("File 2 of 5 · 75%", processing.text)
        assertEquals(75, processing.percent)
        val last = active.copy(importPosition = 5, importRemaining = 0, finalProgress = 1.0)
        assertEquals("File 5 of 5 · 100%", ImportProgress.from(last).text)
    }

    @Test fun `coalesces changes including appends but releases immediately on failure`() = runTest {
        val state = MutableStateFlow(active)
        val updates = mutableListOf<ImportProgress>()
        val job = launch { ImportProgress.from(active).updates(state).toList(updates) }
        runCurrent()
        state.value = active.copy(finalProgress = 0.1)
        advanceTimeBy(500)
        state.value = active.copy(importRemaining = 4, finalProgress = 0.5)
        advanceTimeBy(499)
        assertTrue(updates.isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals("File 2 of 6 · 50%", updates.single().text)
        state.value = state.value.copy(status = "Writing personal.m4a")
        advanceTimeBy(1_100)
        assertEquals(1, updates.size)
        state.value = active.copy(importingAudio = false, phase = SessionPhase.FAILED)
        runCurrent()
        assertTrue(job.isCompleted)
        assertEquals(1, updates.size)
    }

    @Test fun `a replacement queue cannot inherit the previous foreground hold`() = runTest {
        val state = MutableStateFlow(active)
        val updates = mutableListOf<ImportProgress>()
        val job = launch { ImportProgress.from(active).updates(state).toList(updates) }
        runCurrent()
        state.value = active.copy(finalProgress = 0.25)
        advanceTimeBy(100)
        state.value = active.copy(importBatchId = "batch-b")
        runCurrent()
        assertTrue(job.isCompleted)
        assertTrue(updates.isEmpty())
    }
}
