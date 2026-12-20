package com.kiku.app.controller

import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.model.KikuCatalogue

internal const val AI_PREFERENCE = "assistance-enabled"
internal const val KROKO_PREFERENCE = "kroko-2.1-accepted"

internal fun AppSnapshot.withAssistance(enabled: Boolean): AppSnapshot =
    copy(aiEnabled = enabled).withoutDisabledPrompts()

/** Suppress already queued results too. A pending audio-provider decision is independent of text AI. */
internal fun AppSnapshot.withoutDisabledPrompts(): AppSnapshot {
    if (aiEnabled) return this
    val speech = pendingEgressRole == Role.ASR
    val stale = status.startsWith("Suggestion") || status.startsWith("Notes generation")
    val noEgress = speech || (pendingEgressRole == null && egressDescription.isEmpty())
    val noOutput = suggestions.isEmpty() && queryMessage == null && notesProgress == null
    if (noOutput && noEgress && !stale && voiceHints.isEmpty()) return this
    return copy(
        status = if (stale) "Ready" else status, voiceHints = emptyList(),
        suggestions = emptyList(), queryMessage = null, notesProgress = null,
        pendingEgressRole = if (speech) Role.ASR else null,
        egressDescription = if (speech) egressDescription else ""
    )
}

/** The downloadable verified pack does not include Kroko or its offline licence. */
internal val AppSnapshot.offersKroko: Boolean
    get() = models.any { row ->
        row.pack.id == KikuCatalogue.VERIFIED_FINAL && row.pack.artifacts.any { it.name == "kroko-encoder.onnx" }
    }

/** In-app acceptance covers this release only. No registration or telemetry. */
internal fun AppEnvironment.setEnglishFinals(enabled: Boolean) {
    if (RuntimeBudget.anyCaptureActive(this) || (enabled && !snapshot.value.offersKroko)) return
    val edit = preferences.edit().putBoolean(KROKO_PREFERENCE, enabled)
    if (enabled) {
        val key = "kroko.2.1.ed4e1293ec57ee878b493420f63d92fca5d4d998.dates"
        val times = preferences.getStringSet(key, null).orEmpty() + java.time.Instant.now().toString()
        edit.putStringSet(key, times)
    }
    edit.apply()
    update { it.copy(krokoEnabled = enabled) }
}
