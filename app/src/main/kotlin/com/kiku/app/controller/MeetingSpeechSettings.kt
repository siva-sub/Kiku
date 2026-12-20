package com.kiku.app.controller

import com.kiku.app.capture.CapturePhase
import com.kiku.app.models.OfflineSpeech
import com.kiku.core.SlotName
import com.kiku.pipeline.asr.SpecialistAsr
import com.kiku.pipeline.asr.SpeechRoute
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.model.ModelRuntime
import java.io.File

internal suspend fun SpecialistAsr.prepareLiveRoutes(settings: AppSnapshot, status: (String) -> Unit) {
    val forced = settings.importLanguage?.takeIf { settings.importingAudio }
    when {
        forced != null -> {
            useImportLanguage(forced.route)
            preload(setOf(forced.route), status)
        }
        settings.importingAudio || settings.reprocessing ->
            preload(settings.meetingLanguages.preloadRoutes(), status)
        else -> preload(setOf(SpeechRoute.REGIONAL), status)
    }
}

internal const val MEETING_LANGUAGES = "meeting-languages"
internal const val FAST_OVERLAP = "fast-overlap"
internal const val OVERLAP_ENABLED = "overlap-enabled"
internal const val RECORD_ONLY = "record-only"
internal const val AUTO_NOTES = "automatic-notes"
internal const val AMBERNET_ENABLED = "ambernet-language-check"
private const val FAST_MODEL = "compact.onnx"

/** Stable preference codes, independent of labels and the names of the installed recognizers. */
enum class MeetingLanguage(val code: String, val label: String, val route: SpeechRoute) {
    ENGLISH("en", "English", SpeechRoute.ENGLISH),
    MANDARIN("zh", "Mandarin", SpeechRoute.MANDARIN),
    MALAY("ms", "Malay", SpeechRoute.REGIONAL),
    TAMIL("ta", "Tamil", SpeechRoute.REGIONAL);

    companion object {
        fun fromCodes(codes: Set<String>?): Set<MeetingLanguage> =
            entries.filterTo(linkedSetOf()) { it.code in codes.orEmpty() }
    }
}

internal fun Set<MeetingLanguage>.languageCodes() = mapTo(mutableSetOf()) { it.code }

internal fun languageSummary(languages: Set<MeetingLanguage>): String =
    MeetingLanguage.entries.filter { it in languages }.joinToString { it.label }.ifEmpty { "Auto" }

/** Never bias recognition: only the initial set of resident weights changes. */
internal fun Set<MeetingLanguage>.preloadRoutes() = mapTo(linkedSetOf()) { it.route }

/** Bundled builds have the guarded local graphs. A saved user choice always takes precedence. */
internal fun defaultFastOverlap(bundled: Boolean = OfflineSpeech.bundled): Boolean = bundled

/** Stored separately from any real duration: zero still disables pause endpointing. */
internal const val QUICK_LOCAL_PAUSE = -1

internal fun defaultSpeechPause(bundled: Boolean = OfflineSpeech.bundled): Int = if (bundled) QUICK_LOCAL_PAUSE else 5

internal fun speechPauseMs(seconds: Int, routed: Boolean): Int = when {
    seconds != QUICK_LOCAL_PAUSE -> seconds * 1000
    routed -> 512 // Two 256 ms quiet blocks, after the native VAD hangover.
    else -> 5_000 // Other local engines and speech providers retain their original default.
}

internal data class MeetingSpeechOptions(
    val languages: Set<MeetingLanguage>, val fastOverlap: Boolean?, val amberNet: Boolean?
)

internal fun meetingSpeechOptions(
    snapshot: AppSnapshot, bundled: Boolean = OfflineSpeech.bundled
): MeetingSpeechOptions? {
    if (snapshot.providers.none { it.role == Role.ASR && it.providerClass == ProviderClass.ON_DEVICE }) return null
    val packId = snapshot.selectedModels[SlotName.LIVE_ASR.name] ?: return null
    val pack = snapshot.models.firstOrNull { it.pack.id == packId }?.pack ?: return null
    if (pack.runtime != ModelRuntime.SHERPA_ROUTED_TRANSDUCER) return null
    val fast = bundled && pack.artifacts.any { it.name == FAST_MODEL }
    val finalId = snapshot.selectedModels[SlotName.FINAL_ASR.name]
    val check = snapshot.models.any { row ->
        row.pack.id == finalId && row.pack.artifacts.any { it.name == "ambernet.onnx" }
    }
    return MeetingSpeechOptions(snapshot.meetingLanguages, snapshot.fastOverlap.takeIf { fast },
        snapshot.amberNetEnabled.takeIf { check })
}

internal fun AppSnapshot.fastSeparator(files: Map<String, File>): File? =
    if (overlapEnabled && fastOverlap) files[FAST_MODEL] else null

internal fun missingSpeechPack(name: String, bundled: Boolean = OfflineSpeech.bundled): String =
    if (bundled) "Preparing $name on this device. Try again when setup finishes."
    else "Download $name in Settings → Models before recording"

internal fun AppEnvironment.chooseMeetingLanguages(languages: Set<MeetingLanguage>, amberNetEnabled: Boolean?) {
    if (!canChangeMeetingSpeech()) return
    val selected = languages.toSet()
    val changes = preferences.edit().putStringSet(MEETING_LANGUAGES, selected.languageCodes())
    if (amberNetEnabled != null) changes.putBoolean(AMBERNET_ENABLED, amberNetEnabled)
    changes.apply()
    update { it.copy(meetingLanguages = selected, amberNetEnabled = amberNetEnabled ?: it.amberNetEnabled) }
}

internal fun AppEnvironment.setFastOverlap(enabled: Boolean) {
    if (!canChangeMeetingSpeech()) return
    preferences.edit().putBoolean(FAST_OVERLAP, enabled).apply()
    update { it.copy(fastOverlap = enabled) }
}

private fun AppEnvironment.canChangeMeetingSpeech(): Boolean {
    val idle = capture.state.value.phase in setOf(CapturePhase.IDLE, CapturePhase.FINISHED, CapturePhase.FAILED)
    if (idle && !RuntimeBudget.anyCaptureActive(this)) return true
    update { it.copy(error = "Change speech settings after this recording ends") }
    return false
}
