package com.kiku.app.controller

import com.kiku.pipeline.asr.BufferedSpeechWorker
import com.kiku.pipeline.gateway.ProviderClass

/** Retain an explicit pre-upgrade choice. Importing cleaners alone must not select a 5 GB chat model. */
internal fun attuneChatChoice(chat: Boolean?, legacy: Boolean?) = chat ?: legacy ?: false

internal fun allowLocalEmbeddings(live: Boolean, provider: ProviderClass, cacheReady: Boolean = false) =
    (!live || cacheReady) && provider == ProviderClass.ON_DEVICE

internal fun AppEnvironment.needsVoiceScreen(): Boolean {
    val pack = selectedPack(com.kiku.core.SlotName.SPEAKER_EMBEDDING) ?: return false
    val space = pack.artifacts.firstOrNull()?.deliverable?.id ?: pack.id
    return voices.all().any { it.print.modelId == space && it.profile.canBeIdentifiedByVoice }
}

internal fun openSpeakerMatcher(routed: Boolean, screen: Boolean, providerLabels: Boolean) =
    !providerLabels && (!routed || screen)

/** Cover matcher preparation by the live reservation. Hints cannot race its cold load. */
internal suspend fun LiveRuntimes.readyVoices(
    env: AppEnvironment, worker: BufferedSpeechWorker, providerLabels: Boolean = false
): VoiceAttribution {
    val state = env.snapshot.value
    val routed = routedPackId != null
    val voices = if (openSpeakerMatcher(routed, screenVoices, providerLabels)) {
        VoiceAttribution.open(env, trackAnonymous = routed)
    } else VoiceAttribution(null, null) { emptyList() }
    if (!state.importingAudio && !state.reprocessing) {
        router?.let { worker.warmHints(it, state.meetingLanguages.preloadRoutes()) }
    }
    return voices
}
