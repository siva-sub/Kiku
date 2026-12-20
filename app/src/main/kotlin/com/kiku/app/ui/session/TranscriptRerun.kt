package com.kiku.app.ui.session

import com.kiku.app.audio.AudioVersion
import com.kiku.app.audio.AudioVersions
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.meetingSpeechOptions
import com.kiku.core.SessionPhase
import com.kiku.core.SlotName
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderReadiness
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.speechEndpoint

/** A live slot can be in transition before either its id or its phase is updated. */
internal val AppSnapshot.canBrowseTranscriptVersions: Boolean
    get() = liveSessionId == null && !importingAudio && !reprocessing &&
        phase in setOf(SessionPhase.IDLE, SessionPhase.DONE, SessionPhase.FAILED)

internal data class TranscriptRerun(
    val provider: ProviderClass?,
    val model: String,
    val unavailableReason: String?,
    val canChooseLanguage: Boolean,
    val audioChoices: List<AudioVersion> = listOf(AudioVersion.ORIGINAL),
    val selectedAudio: AudioVersion = AudioVersion.ORIGINAL
) {
    val onDevice: Boolean get() = provider == ProviderClass.ON_DEVICE

    fun withAudio(copies: AudioVersions?, selected: AudioVersion): TranscriptRerun {
        if (!onDevice || copies == null) return this
        val available = copies.available
        return copy(audioChoices = available, selectedAudio = selected.takeIf { it in available }
            ?: AudioVersion.ORIGINAL)
    }
}

/** Restoring never depends on audio or provider readiness. Only a new run needs these checks. */
internal fun AppSnapshot.transcriptRerun(
    audioAvailable: Boolean, copies: AudioVersions? = null, selectedAudio: AudioVersion = AudioVersion.ORIGINAL
): TranscriptRerun {
    val setting = providers.singleOrNull { it.role == Role.ASR }
    val provider = setting?.providerClass
    val unavailable = when {
        !audioAvailable -> "No recording is available to transcribe again."
        provider != ProviderClass.ON_DEVICE && provider?.speechEndpoint == null ->
            "Choose On device, Deepgram or ElevenLabs to transcribe a recording."
        provider?.speechEndpoint != null && (setting?.hasKey != true ||
            setting.configuration?.readiness is ProviderReadiness.NotReady) ->
            "Finish setting up this speech provider first."
        enrolment != null || modelChecks.runningPackId != null || notesProgress != null ->
            "Wait for the current task to finish before transcribing again."
        else -> null
    }
    val model = if (provider == ProviderClass.ON_DEVICE) {
        val pack = selectedModels[SlotName.LIVE_ASR.name]
        models.firstOrNull { it.pack.id == pack }?.pack?.displayName.orEmpty()
    } else setting?.model.orEmpty()
    val canChooseLanguage = provider == ProviderClass.ON_DEVICE && meetingSpeechOptions(this) != null
    return TranscriptRerun(provider, model, unavailable, canChooseLanguage).withAudio(copies, selectedAudio)
}
