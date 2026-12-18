package com.kiku.app.controller

import com.kiku.core.NameSource
import com.kiku.core.SlotName
import com.kiku.core.SpeakerCorrectionScope
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.SpeakerProfile
import com.kiku.pipeline.session.MeetingEditor
import java.util.UUID

internal fun AppEnvironment.startVoiceReview(id: String) {
    voiceOffers.clear()
    if (snapshot.value.aiEnabled) voiceOffers.begin(id)
    update { it.copy(voiceHints = emptyList()) }
}

internal fun AppEnvironment.dismissHint(hint: VoiceHint) {
    voiceOffers.take(hint, emptyList())
    update { it.copy(voiceHints = it.voiceHints - hint) }
}

/** The user has reviewed this voice, supplied the name and explicitly approved local biometric storage. */
internal fun AppEnvironment.saveVoice(
    hint: VoiceHint, name: String, owner: Boolean, sessions: SessionActions, onChange: () -> Unit
 ) = work("remember-voice") {
    val id = hint.sessionId
    val clean = name.trim()
    require(clean.length in 1..120 && clean.none { it in "*:[]\r\n" }) { "Enter a valid name" }
    check(store.isActive(id) && snapshot.value.document?.id == id && hint in snapshot.value.voiceHints &&
        snapshot.value.aiEnabled && !RuntimeBudget.anyCaptureActive(this)) { "Voice review has ended" }
    val editor = MeetingEditor(store)
    val known = voices.all()
    check(!owner || hint.speaker is SpeakerLabel.Local && known.none { it.profile.isOwner }) {
        "Use Speaker profiles to change the recording owner"
    }
    check(known.none { it.profile.displayName.equals(clean, true) } &&
        editor.participants(id).none { it.displayName.equals(clean, true) }) {
        "That name is already in use. Use Assign speaker to link an existing profile."
    }
    sessions.flushMyNotes(id)
    val candidate = voiceOffers.take(hint, store.transcript(id))
    update { it.copy(voiceHints = it.voiceHints - hint) }
    check(candidate != null) { "The speaker changed. Use Speaker profiles for a new voice sample." }
    check(selectedPack(SlotName.SPEAKER_EMBEDDING)?.artifacts?.firstOrNull()?.deliverable?.id == candidate.modelId) {
        "Speaker model changed. Enroll using a fresh recording."
    }
    val person = SpeakerId(UUID.randomUUID().toString())
    val now = System.currentTimeMillis()
    val print = candidate.quality.voiceprint(person, candidate.modelId, now)
    val profile = SpeakerProfile(person, clean, NameSource.TYPED, enrolledSegments = print.segmentCount,
        createdAtMs = now, isOwner = owner)
    voices.upsert(profile, print)
    onChange()
    sessions.refresh()
    // A label correction can be undone without erasing a separately approved profile.
    editor.assignNewParticipant(id, clean, SpeakerCorrectionScope.Speaker(hint.speaker.storageKey), person)
    sessions.reloadIfOpen(id)
    sessions.refresh()
    update { it.copy(status = "Saved $clean on this device", error = null) }
}
