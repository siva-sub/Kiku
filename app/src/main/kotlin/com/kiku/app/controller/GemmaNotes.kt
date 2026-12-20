package com.kiku.app.controller

import com.kiku.app.controller.TextRuntimes.NotesPlan
import com.kiku.app.models.OfflineSpeech
import com.kiku.app.specialists.SpecialistStore
import com.kiku.ml.text.GemmaNotesGenerator
import com.kiku.pipeline.notes.NotesRung

/**
 * The dedicated Attune notes instance is never shared with chat or adapters. Only on-device notes
 * can opt in. NotesFlow owns the request Job; its cancellation propagates to the JNI stop flag.
 */
internal suspend fun AppEnvironment.attunePlan(cache: TextRuntimeCache): NotesPlan? {
    if (!useAttune()) return null
    val store = SpecialistStore(context)
    cache.beginNotes()?.let { error(it) }
    var reservation: ModelReservation? = null
    var opened = false
    try {
        val file = store.requireFile("attune")
        val slot = when (val admission = RuntimeBudget.specialist(this, file.length(), ModelOwner.NOTES)) {
            is RuntimeAdmission.Granted -> admission.reservation
            is RuntimeAdmission.Refused -> error(admission.reason)
        }
        reservation = slot
        val generator = GemmaNotesGenerator.open(file)
        opened = true
        return NotesPlan(listOf(NotesRung(generator.providerId, generator)), null) {
            try {
                generator.close()
            } finally {
                slot.close()
                cache.endNotes()
            }
        }
    } finally {
        if (!opened) {
            reservation?.close()
            cache.endNotes()
        }
    }
}

/** Chat and notes use separate lifetimes and the same exclusive text-model admission rules. */
internal suspend fun AppEnvironment.attuneChat(): OpenedTextRuntime {
    val file = SpecialistStore(context).requireFile("attune")
    val slot = when (val admission = RuntimeBudget.specialist(this, file.length(), ModelOwner.QUERY)) {
        is RuntimeAdmission.Granted -> admission.reservation
        is RuntimeAdmission.Refused -> error(admission.reason)
    }
    var opened = false
    try {
        val generator = GemmaNotesGenerator.open(file)
        opened = true
        return OpenedTextRuntime(generator) { slot.close() }
    } finally {
        if (!opened) slot.close()
    }
}

internal fun AppEnvironment.useAttune(): Boolean =
    OfflineSpeech.privateFull && SpecialistStore(context).attuneSelected()

internal fun AppEnvironment.useAttuneChat(): Boolean =
    OfflineSpeech.privateFull && SpecialistStore(context).chatSelected()
