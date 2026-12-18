package com.kiku.app.ui.now

import com.kiku.app.AUDIO_IMPORT_LIMIT
import com.kiku.app.controller.AppSnapshot
import com.kiku.core.SessionPhase

internal enum class ImportGate { SETUP, BUSY, LIMIT, READY }

internal val AppSnapshot.importSlots: Int
    get() = AUDIO_IMPORT_LIMIT - importRemaining.coerceIn(0, AUDIO_IMPORT_LIMIT)

/** Only a file import can share the live session slot. The current file does not occupy a waiting slot. */
internal fun AppSnapshot.importGate(count: Int = 1): ImportGate = when {
    !setupComplete || !consentAccepted -> ImportGate.SETUP
    reprocessing || enrolment != null || phase == SessionPhase.RECORDING || phase == SessionPhase.STOPPING ->
        ImportGate.BUSY
    !importingAudio && (liveSessionId != null || phase == SessionPhase.TRANSCRIBING || phase == SessionPhase.SAVING) ->
        ImportGate.BUSY
    modelChecks.runningPackId != null || notesProgress != null -> ImportGate.BUSY
    count !in 1..importSlots -> ImportGate.LIMIT
    else -> ImportGate.READY
}
