package com.kiku.app.ui.now

import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.EnrolmentProgress
import com.kiku.core.SessionPhase
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioImportPolicyTest {
    private val ready = AppSnapshot(setupComplete = true, consentAccepted = true)

    @Test fun `setup and consent must both be complete before offering an import`() {
        assertEquals(ImportGate.SETUP, ready.copy(setupComplete = false).importGate())
        assertEquals(ImportGate.SETUP, ready.copy(consentAccepted = false).importGate())
    }

    @Test fun `recording and finalization phases block competing imports even during transitions`() {
        for (phase in SessionPhase.entries) {
            val idle = phase in setOf(SessionPhase.IDLE, SessionPhase.DONE, SessionPhase.FAILED)
            val expected = if (idle) ImportGate.READY else ImportGate.BUSY
            assertEquals(phase.name, expected, ready.copy(phase = phase).importGate())
        }
        assertEquals(ImportGate.BUSY, ready.copy(liveSessionId = "recording").importGate())
        assertEquals(ImportGate.BUSY, ready.copy(enrolment = EnrolmentProgress("Read aloud")).importGate())
        assertEquals(ImportGate.BUSY, ready.copy(notesProgress = "Writing notes").importGate())
        val checking = ready.copy(modelChecks = ready.modelChecks.copy(runningPackId = "speech"))
        assertEquals(ImportGate.BUSY, checking.importGate())
    }

    @Test fun `queue has twenty waiting slots not counting the active file`() {
        val active = ready.copy(importingAudio = true, liveSessionId = "import", phase = SessionPhase.TRANSCRIBING)
        assertEquals(ImportGate.READY, ready.importGate(20))
        assertEquals(ImportGate.LIMIT, ready.importGate(21))
        assertEquals(ImportGate.READY, active.importGate(20))
        val almostFull = active.copy(importRemaining = 18)
        assertEquals(ImportGate.READY, almostFull.importGate(2))
        assertEquals(ImportGate.LIMIT, almostFull.importGate(3))
        assertEquals(ImportGate.LIMIT, active.copy(importRemaining = 20).importGate())
        assertEquals(ImportGate.BUSY, active.copy(phase = SessionPhase.RECORDING).importGate())
        assertEquals(ImportGate.BUSY, active.copy(enrolment = EnrolmentProgress("Read aloud")).importGate())
    }
}
