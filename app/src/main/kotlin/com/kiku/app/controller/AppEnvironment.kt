package com.kiku.app.controller

import android.content.Context
import com.kiku.app.capture.CaptureCoordinator
import com.kiku.app.detection.MeetingDetector
import com.kiku.app.files.DocumentAccess
import com.kiku.app.models.AndroidModelRepository
import com.kiku.app.providers.SharedPreferencesProviderConfigStore
import com.kiku.app.security.AndroidSecretStore
import com.kiku.app.security.KeystoreAead
import com.kiku.app.security.VoiceprintStore
import com.kiku.core.CaptureTier
import com.kiku.core.SlotName
import com.kiku.core.Verbosity
import com.kiku.pipeline.gateway.ProviderGateway
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.session.NotesStore
import com.kiku.pipeline.session.SessionStore
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Process lifetime container. Native models are not loaded by construction or by the first frame. */
internal class AppEnvironment(val context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val speechStandby = SpeechStandby<WarmSpeech>(scope, ttlMs = 45_000)
    val preferences = context.getSharedPreferences("kiku.settings", Context.MODE_PRIVATE)
    val modelTuning = ModelTuningPreferences(preferences)
    // Resolve Android’s app root alias once, before appending any meeting-controlled path.
    // Child directories and markers must still pass their no-symlink checks.
    val store = SessionStore(context.filesDir.canonicalFile)
    val notes = NotesStore(store)
    val voiceOffers = VoiceOffers()
    val documents = DocumentAccess(context)
    val models by lazy { AndroidModelRepository(context) }
    val providerConfig by lazy { SharedPreferencesProviderConfigStore(context) }
    val gateway by lazy { ProviderGateway(providerConfig, AndroidSecretStore(context)) }
    val voices by lazy { VoiceprintStore(File(context.filesDir, "secure/voices"), KeystoreAead("kiku.voices.v1")) }
    val capture = CaptureCoordinator(context)
    private val consentAccepted = preferences.getBoolean("recording-consent", false)
    val snapshot = MutableStateFlow(AppSnapshot(
        consentAccepted = consentAccepted,
        // An installation that already acknowledged consent predates the explicit setup flow, so it is not
        // pushed through onboarding again; its models, keys and folders are left exactly as they are.
        setupComplete = preferences.getBoolean("setup-complete", consentAccepted),
        captureTier = enumOrDefault(preferences.getString("capture-tier", null), CaptureTier.MIC_ONLY),
        meetingLanguages = MeetingLanguage.fromCodes(preferences.getStringSet(MEETING_LANGUAGES, null)),
        fastOverlap = preferences.getBoolean(FAST_OVERLAP, defaultFastOverlap()),
        overlapEnabled = preferences.getBoolean(OVERLAP_ENABLED, true),
        recordOnly = preferences.getBoolean(RECORD_ONLY, false),
        autoNotes = preferences.getBoolean(AUTO_NOTES, true),
        amberNetEnabled = preferences.getBoolean(AMBERNET_ENABLED, true),
        aiEnabled = preferences.getBoolean(AI_PREFERENCE, true),
        thinkingLevels = loadThinking(),
        krokoEnabled = preferences.getBoolean(KROKO_PREFERENCE, false),
        verbosity = enumOrDefault(preferences.getString("verbosity", null), Verbosity.BALANCED),
        silenceTimeoutSeconds = preferences.getInt("silence-timeout", defaultSpeechPause()),
        meetingDetectionEnabled = preferences.getBoolean("meeting-detection", false),
        externalCommandsEnabled = preferences.getBoolean("external-commands", false)
    ))
    var detector: MeetingDetector? = null
    val textCache = TextRuntimeCache()
    var releaseKnowledge: () -> Unit = {}
    val modelLane = ModelLane(::prepareStage)
    val enrolmentActive = java.util.concurrent.atomic.AtomicBoolean(false)
    val dictationActive = java.util.concurrent.atomic.AtomicBoolean(false)

    fun update(transform: (AppSnapshot) -> AppSnapshot) {
        snapshot.update { current ->
            val next = transform(current).withoutDisabledPrompts()
            val state = next.reconcileSpeech(current.liveSessionId)
            val same = state.liveSessionId == current.liveSessionId && state.aiEnabled
            val live = state.phase == com.kiku.core.SessionPhase.RECORDING && !state.speechQueued
            val hasGrant = state.searchEnabled || state.voyageActive
            if (hasGrant && !(same && live)) {
                state.copy(searchEnabled = false, searchStatus = null, voyageActive = false, voyageStatus = null)
            } else state
        }
    }

    @Suppress("TooGenericExceptionCaught") // A failed background action is a named error state, not a crash.
    fun work(name: String, block: suspend () -> Unit) = scope.launch(Dispatchers.IO + CoroutineName("kiku-$name")) {
        try { block() } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            update { it.copy(error = failure.message ?: "${failure.javaClass.simpleName}: $name failed") }
        }
    }

    fun selectedPack(slot: SlotName): ModelPack? {
        val id = preferences.getString("model.${slot.name}", null)
        return models.packs().firstOrNull { it.id == id && it.slot == slot } ?: models.defaultPack(slot)
    }

    fun modelRows() {
        val usage = models.usage.value
        update { current -> current.copy(
            models = models.rows.value.map { row ->
                ModelRow(row.pack, ModelUiState.from(row.state), row.progress, row.installed, row.fitReason)
            },
            modelStorage = ModelStorageSummary(
                installedBytes = usage.blobsBytes,
                quarantinedBytes = usage.quarantinedBytes,
                freeBytes = usage.freeBytes,
                installedFiles = usage.installed
            ),
            selectedModels = SlotName.entries.mapNotNull { slot ->
                selectedPack(slot)?.let { slot.name to it.id }
            }.toMap()
        ) }
    }

    fun detection(enabled: Boolean) {
        preferences.edit().putBoolean("meeting-detection", enabled).apply()
        scope.launch {
            detector?.close()
            detector = if (enabled) {
                MeetingDetector(context) { snapshot.value.liveSessionId != null }.also { it.start() }
            } else {
                null
            }
            update { it.copy(meetingDetectionEnabled = enabled) }
        }
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(value: String?, default: T): T =
        value?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: default
}
