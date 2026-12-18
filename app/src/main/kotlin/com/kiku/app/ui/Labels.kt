package com.kiku.app.ui

import com.kiku.app.controller.ModelStorageSummary
import com.kiku.app.controller.ModelUiState
import com.kiku.app.controller.ProviderSetting
import com.kiku.core.BulletKind
import com.kiku.core.CaptureTier
import com.kiku.core.NameSource
import com.kiku.core.Perspective
import com.kiku.core.SessionPhase
import com.kiku.core.SlotName
import com.kiku.core.SuggestionKind
import com.kiku.core.TriggerKind
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.SpeechProviders
import com.kiku.pipeline.gateway.speechEndpoint

fun captureTierLabel(tier: CaptureTier): String = when (tier) {
    CaptureTier.MIC_ONLY -> "Microphone"
    CaptureTier.PLAYBACK -> "Microphone + playback"
    CaptureTier.PRIVILEGED -> "Privileged (Shizuku)"
}

/** The consequence, not the mechanism: this is the sentence the reader decides with (recording-ux.md). */
fun captureTierConsequence(tier: CaptureTier): String = when (tier) {
    CaptureTier.MIC_ONLY -> "Records the microphone. The other side is not captured."
    CaptureTier.PLAYBACK -> "Captures app audio. Stops if you lock the screen."
    CaptureTier.PRIVILEGED -> "Experimental microphone + cellular downlink. VoIP and uplink are not implemented."
}

fun captureTierRequirement(tier: CaptureTier): String = when (tier) {
    CaptureTier.MIC_ONLY -> "No setup."
    CaptureTier.PLAYBACK -> "Android asks for screen-capture consent once per session."
    CaptureTier.PRIVILEGED -> "Shizuku shell access; if it is absent, the start reports that reason."
}

fun roleLabel(role: Role): String = when (role) {
    Role.ASR -> "Speech recognition"
    Role.NOTES -> "Notes"
    Role.SUGGESTIONS -> "Suggestions"
    Role.EMBEDDINGS -> "Embeddings"
    Role.CHAT -> "Chat"
}

fun providerClassLabel(providerClass: ProviderClass): String = when (providerClass) {
    ProviderClass.ON_DEVICE -> "On device"
    ProviderClass.SYSTEM_RECOGNIZER -> "Android system recogniser"
    ProviderClass.LOCAL_SERVER -> "OpenAI-compatible · local server"
    ProviderClass.NETWORK -> "OpenAI-compatible · cloud endpoint"
    ProviderClass.DEEPGRAM -> "Deepgram · cloud speech"
    ProviderClass.ELEVENLABS -> "ElevenLabs · cloud speech"
}

/** The profile stores the file model; show the actual live model before the user consents. */
internal fun speechModelLabel(service: ProviderClass, model: String, diarize: Boolean): String {
    val live = SpeechProviders.liveModel(service, model, diarize)
    return if (live == model) "Live and files: $model" else "Live: $live\nFiles: $model"
}

internal fun ProviderSetting.cloudSpeechDetails(): String? {
    if (providerClass.speechEndpoint == null) return null
    val models = speechModelLabel(providerClass, model.ifBlank { "not set" }, diarize)
    val labels = if (diarize) "on" else "off"
    return "$models\nSpeaker labels: $labels\n${endpoint.ifBlank { "no endpoint" }}"
}

/**
 * ADR-0022's honesty rule: only [ProviderClass.ON_DEVICE] promises the audio never leaves. The platform
 * recogniser is a caution, not a success, because Android does not promise it is offline.
 */
fun providerClassCaution(providerClass: ProviderClass): String? = when (providerClass) {
    ProviderClass.ON_DEVICE -> null
    ProviderClass.SYSTEM_RECOGNIZER ->
        "Android's recogniser may use the network; it is not labelled on-device unless the device reports an " +
            "offline engine."
    ProviderClass.LOCAL_SERVER ->
        "Text leaves this phone for your explicitly configured private-IP server. " +
            "HTTP is unencrypted and requires a separate endpoint opt-in."
    ProviderClass.NETWORK ->
        "Text leaves this phone for the OpenAI-compatible cloud endpoint you configure. Kiku asks for " +
            "consent for each meeting or chat scope and records the egress."
    ProviderClass.DEEPGRAM -> cloudSpeechCaution("Deepgram")
    ProviderClass.ELEVENLABS -> cloudSpeechCaution("ElevenLabs")
}

private fun cloudSpeechCaution(name: String): String =
    "Kiku asks for consent for each meeting or imported file. While you record, audio streams to $name " +
        "including pauses around speech. Long files upload in chunks. Provider charges may apply."

private fun downloadDetail(state: ModelUiState.Downloading): String {
    if (state.bytesPerSecond <= 0 || state.bytes <= 0) return "Connecting to the download host…"
    val remaining = (state.totalBytes - state.bytes).coerceAtLeast(0)
    val seconds = remaining / state.bytesPerSecond
    val eta = when {
        seconds >= 3600 -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
        seconds >= 60 -> "${seconds / 60}m ${seconds % 60}s"
        else -> "${seconds}s"
    }
    return "About $eta left · the bar follows the real transfer, not a timer."
}

fun modelStateLabel(state: ModelUiState): String = when (state) {
    ModelUiState.NotDownloaded -> "Not downloaded"
    is ModelUiState.Downloading -> {
        val percent = ((state.progressFraction ?: 0.0) * 100).toInt()
        val speed = if (state.bytesPerSecond > 0) "${formatBytes(state.bytesPerSecond)}/s" else "connecting…"
        "Downloading $percent% · ${formatBytes(state.bytes)} / ${formatBytes(state.totalBytes)} · " +
            "$speed · file ${state.fileIndex} of ${state.fileCount}"
    }
    ModelUiState.Verifying -> "Checking the download against its sha256"
    is ModelUiState.Installed -> "Downloaded and digest-checked · ${formatBytes(state.bytes)}"
    is ModelUiState.Partial ->
        "Incomplete · ${state.missingCount} of ${state.missingCount + state.installedCount} files missing"
    is ModelUiState.Corrupt ->
        "Digest mismatch for ${state.artifactId}" + if (state.quarantined) " · quarantined copy kept" else ""
    is ModelUiState.Failed ->
        "Failed (${state.code})" + if (state.retryable) " · retry is safe" else " · cannot run here"
    ModelUiState.Cancelled -> "Download cancelled"
}

fun modelStateDetail(state: ModelUiState): String? = when (state) {
    ModelUiState.NotDownloaded -> null
    is ModelUiState.Downloading -> downloadDetail(state)
    ModelUiState.Verifying -> "Verification is required before a pack is used."
    is ModelUiState.Installed -> null
    is ModelUiState.Partial -> "Download the missing files; no installed file is deleted."
    is ModelUiState.Corrupt -> "The installed pack is not used until it is downloaded again."
    is ModelUiState.Failed -> if (state.retryable) "Nothing was left half-written." else null
    ModelUiState.Cancelled -> "The downloaded portion is kept for a resume."
}


fun storageLabel(storage: ModelStorageSummary): String =
    "${formatBytes(storage.installedBytes)} in ${storage.installedFiles} files · " +
        "${formatBytes(storage.quarantinedBytes)} quarantined · ${formatBytes(storage.freeBytes)} free"

fun slotLabel(slot: SlotName): String = when (slot) {
    SlotName.LIVE_ASR -> "Live speech"
    SlotName.FINAL_ASR -> "Final speech"
    SlotName.MULTILINGUAL_ASR -> "Multilingual speech"
    SlotName.DIARIZATION -> "Diarization"
    SlotName.SPEAKER_EMBEDDING -> "Speaker voiceprint"
    SlotName.EMBEDDING -> "Embeddings"
    SlotName.NOTES -> "Notes"
    SlotName.VAD -> "Voice activity"
    SlotName.DICTATION -> "Transcript cleanup"
}

fun phaseLabel(phase: SessionPhase): String = when (phase) {
    SessionPhase.IDLE -> "Ready"
    SessionPhase.RECORDING -> "Recording"
    SessionPhase.STOPPING -> "Stopping"
    SessionPhase.TRANSCRIBING -> "Finalising transcript"
    SessionPhase.SAVING -> "Saving transcript"
    SessionPhase.DONE -> "Transcript saved"
    SessionPhase.FAILED -> "Failed"
}

fun suggestionKindLabel(kind: SuggestionKind): String = when (kind) {
    SuggestionKind.SURFACE -> "surface"
    SuggestionKind.PUSHBACK -> "pushback"
    SuggestionKind.RECALL -> "recall"
}

fun triggerLabel(trigger: TriggerKind): String = when (trigger) {
    TriggerKind.QUESTION -> "a question"
    TriggerKind.CLAIM -> "a claim"
    TriggerKind.TOPIC -> "a topic"
}

fun bulletKindLabel(kind: BulletKind): String = when (kind) {
    BulletKind.FACT -> "fact"
    BulletKind.DECISION -> "decision"
    BulletKind.ACTION -> "action"
    BulletKind.QUESTION -> "question"
    BulletKind.INFERRED -> "inferred"
}

fun perspectiveLabel(perspective: Perspective): String = when (perspective) {
    Perspective.THEIR_CLAIM -> "their claim"
    Perspective.MY_CLAIM -> "my claim"
    Perspective.ADDRESSED_TO_ME -> "addressed to me"
    Perspective.AMBIENT -> "ambient"
}

fun nameSourceLabel(source: NameSource): String = when (source) {
    NameSource.TYPED -> "typed"
    NameSource.CALENDAR -> "calendar"
    NameSource.CONTACT -> "contact"
    NameSource.VOICEPRINT -> "voiceprint"
    NameSource.IMPORTED -> "imported"
}

fun titleSourceLabel(source: String): String = when (source.lowercase()) {
    "user" -> "user"
    "calendar" -> "calendar"
    "topic" -> "topic"
    "participants" -> "participants"
    else -> "fallback"
}

fun titleSourceExplanation(source: String): String = when (source.lowercase()) {
    "user" -> "You named this meeting, so Kiku will not overwrite the title."
    "calendar" -> "The title came from the matching calendar event."
    "topic" -> "The title came from the conversation topic."
    "participants" -> "The title came from the people identified in the meeting."
    else -> "No calendar or topic was available, so Kiku used its fallback title."
}
