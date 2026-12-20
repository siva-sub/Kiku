package com.kiku.app.controller

import android.content.Intent
import android.content.SharedPreferences
import com.kiku.app.capture.CaptureApp
import com.kiku.app.capture.CaptureError
import com.kiku.app.capture.CaptureErrorCode
import com.kiku.app.capture.CaptureRequest
import com.kiku.app.capture.CaptureScopePreparation
import com.kiku.app.capture.CaptureState
import com.kiku.app.capture.ScopeResolution
import com.kiku.app.capture.TierAvailability
import com.kiku.app.platform.shizuku.ShizukuCaptureSupport
import com.kiku.app.platform.shizuku.ShizukuIntents
import com.kiku.app.platform.shizuku.ShizukuSetup
import com.kiku.app.platform.shizuku.ShizukuStatus
import com.kiku.app.platform.shizuku.ShizukuSetupAction
import com.kiku.app.platform.shizuku.ShizukuUnavailableReason
import com.kiku.core.CaptureScope
import com.kiku.core.CaptureTier
import com.kiku.core.ResolvedCaptureScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The capture-settings surface's narrow state. It contains only facts the setup UI and [AppSnapshot] may show:
 * the explicit scope, the launcher catalog, per-tier availability and the Shizuku setup status. No selected-app
 * UID, audio content or transcript text is part of it.
 */
data class CaptureUiState(
    val scope: CaptureScope = CaptureScope.AllEligible,
    val catalog: List<CaptureApp> = emptyList(),
    val availability: List<TierAvailability> = uncheckedTiers(),
    val shizukuStatus: ShizukuStatus = notCheckedShizuku(),
    val managerIntentAvailable: Boolean = false,
    val warnings: List<CaptureSourceWarning> = emptyList(),
    val noiseSuppression: Boolean = false,
    val communicationEffects: Boolean = false,
    val error: String? = null
) {
    val selectedPackages: List<String>
        get() = when (scope) {
            CaptureScope.AllEligible -> emptyList()
            is CaptureScope.SelectedApps -> scope.packages
        }

    fun availability(tier: CaptureTier): TierAvailability =
        availability.firstOrNull { it.tier == tier }
            ?: TierAvailability(tier, false, "This capture tier has not been checked")

    companion object {
        fun uncheckedTiers(): List<TierAvailability> =
            CaptureTier.entries.map { TierAvailability(it, false, "This capture tier has not been checked") }

        fun notCheckedShizuku(): ShizukuStatus = ShizukuStatus.Unavailable(
            "Shizuku has not been checked",
            ShizukuSetupAction.NONE,
            ShizukuUnavailableReason.NOT_CHECKED
        )
    }
}

/**
 * What the visible prepare should do with the persisted app scope. [NotApplicable] means the tier does not use a
 * playback UID filter; the caller must keep [CaptureRequest.captureScope] at its all-eligible default instead of
 * attaching a selected package list to a microphone or privileged request.
 */
sealed interface CaptureScopeDecision {
    data class Use(val scope: ResolvedCaptureScope) : CaptureScopeDecision
    data class Rejected(val error: CaptureError) : CaptureScopeDecision
    data object NotApplicable : CaptureScopeDecision
}

/** The narrow seam the settings actions need; [CaptureScopePreparation] is the production implementation. */
internal interface CaptureScopeAccess {
    fun load(): CaptureScope
    fun save(scope: CaptureScope)
    fun catalog(): List<CaptureApp>
    fun resolve(): ScopeResolution
}

/** One persisted-scope and catalog source, owned by [CaptureSettingsActions] for the process lifetime. */
internal class PreparationScopeAccess(
    private val preparation: CaptureScopePreparation
) : CaptureScopeAccess {
    override fun load(): CaptureScope = preparation.load()
    override fun save(scope: CaptureScope) = preparation.save(scope)
    override fun catalog(): List<CaptureApp> = preparation.catalog()
    override fun resolve(): ScopeResolution = preparation.resolve()
}

/**
 * The real settings adapter (ADR-0030). It owns the persisted scope, the launcher catalog and the Shizuku setup
 * listeners. Construction has no permission side effect; [start] registers the listeners through
 * [ShizukuSetup.start] and only an explicit [requestAccess] call asks for access. It never grants, launches the
 * manager, starts the Shizuku server, starts capture or touches provider credentials.
 *
 * [frozenScope] is called by the parent only from the visible activity's prepare path. The microphone and
 * privileged tiers deliberately return [CaptureScopeDecision.NotApplicable]: a selected playback package must
 * never become a filter claim on a tier that does not implement playback capture.
 */
internal class CaptureSettingsActions internal constructor(
    private val scopes: CaptureScopeAccess,
    private val availabilityOf: (CaptureTier) -> TierAvailability,
    private val setup: ShizukuSetup,
    private val flowScope: CoroutineScope,
    private val capture: StateFlow<CaptureState>,
    private val managerIntentFactory: () -> Intent?,
    private val settingsIntentFactory: () -> Intent?,
    private val preferences: SharedPreferences? = null
) {
    private var suppressNoise = preferences?.getBoolean(SUPPRESSION, false) == true
    private var communication = preferences?.getBoolean(COMMUNICATION, false) == true
    private var currentScope = scopes.load()
    private var catalogCache: List<CaptureApp> = emptyList()
    private var availabilityCache: List<TierAvailability> = CaptureUiState.uncheckedTiers()
    private var managerAvailable = false
    private var lastError: String? = null
    private var started = false
    private var statusJob: Job? = null
    private var captureJob: Job? = null
    private val _state = MutableStateFlow(buildState())
    private val lock = Any()

    val state: StateFlow<CaptureUiState> = _state.asStateFlow()

    constructor(env: AppEnvironment) : this(
        scopes = PreparationScopeAccess(CaptureScopePreparation(env.context, env.preferences)),
        availabilityOf = env.capture::availability,
        setup = ShizukuCaptureSupport.setup(env.context),
        flowScope = env.scope,
        capture = env.capture.state,
        managerIntentFactory = { ShizukuIntents.managerLaunchIntent(env.context) },
        settingsIntentFactory = { ShizukuIntents.appSettingsIntent(env.context) },
        preferences = env.preferences
    )

    /** Registers the Shizuku listeners and starts publishing the platform facts. Idempotent; never requests access. */
    fun start() {
        synchronized(lock) {
            if (started) return
            started = true
        }
        setup.start()
        statusJob = flowScope.launch {
            setup.status.collect {
                managerAvailable = managerIntentFactory() != null
                refresh()
            }
        }
        captureJob = flowScope.launch { capture.collect { publish() } }
        refresh(includeCatalog = true)
    }

    /** Removes every listener and stops publishing; late setup callbacks cannot revive a dismissed surface. */
    fun close() {
        synchronized(lock) {
            if (!started) return
            started = false
        }
        statusJob?.cancel()
        statusJob = null
        captureJob?.cancel()
        captureJob = null
        setup.release()
    }

    /** Permission callbacks and picker taps only need fresh tier facts, not a launcher app scan. */
    fun refresh(includeCatalog: Boolean = false) {
        if (includeCatalog) {
            currentScope = scopes.load()
            catalogCache = scopes.catalog()
            managerAvailable = managerIntentFactory() != null
            setup.refresh()
        }
        availabilityCache = CaptureTier.entries.map(availabilityOf)
        publish()
    }

    fun loadScope(): CaptureScope = scopes.load()

    fun setNoiseSuppression(enabled: Boolean) {
        preferences?.edit()?.putBoolean(SUPPRESSION, enabled)?.apply()
        suppressNoise = enabled
        publish()
    }

    fun setCommunicationEffects(enabled: Boolean) {
        preferences?.edit()?.putBoolean(COMMUNICATION, enabled)?.apply()
        communication = enabled
        publish()
    }

    /**
     * Persists an explicit scope. An empty [CaptureScope.SelectedApps] is rejected with
     * [CaptureErrorCode.CAPTURE_SCOPE_EMPTY] and is never widened to all eligible apps (ADR-0030).
     */
    fun saveScope(scope: CaptureScope): CaptureError? {
        if (scope is CaptureScope.SelectedApps && scope.packages.isEmpty()) {
            val error = CaptureError(
                CaptureErrorCode.CAPTURE_SCOPE_EMPTY,
                "Choose at least one app to capture; an empty selection never records every app"
            )
            lastError = error.message
            publish()
            return error
        }
        scopes.save(scope)
        currentScope = scope
        lastError = null
        publish()
        return null
    }

    /**
     * Freezes the selected packages only for the playback tier, at the visible-activity prepare. Every result is
     * explicit so the parent cannot pass a selected scope to the microphone or privileged sources by accident.
     */
    fun frozenScope(tier: CaptureTier): CaptureScopeDecision = when (tier) {
        CaptureTier.PLAYBACK -> when (val resolution = scopes.resolve()) {
            is ScopeResolution.Resolved -> CaptureScopeDecision.Use(resolution.scope)
            is ScopeResolution.Rejected -> CaptureScopeDecision.Rejected(resolution.error)
        }
        CaptureTier.MIC_ONLY, CaptureTier.PRIVILEGED -> CaptureScopeDecision.NotApplicable
    }

    /** The only permission entry point; it is never called by construction, [start] or [refresh]. */
    fun requestAccess(): Boolean {
        val requested = setup.requestAccess()
        publish()
        return requested
    }

    fun managerIntent(): Intent? = managerIntentFactory()

    fun appSettingsIntent(): Intent? = settingsIntentFactory()

    fun availability(tier: CaptureTier): TierAvailability = availabilityOf(tier)

    /** The capture layer's current warnings, including the real STOP_AND_RESTART interruption. */
    fun sourceWarnings(): List<CaptureSourceWarning> = CaptureSourceWarnings.of(capture.value)

    private fun publish() {
        _state.value = buildState()
    }

    private fun buildState(): CaptureUiState = CaptureUiState(
        scope = currentScope,
        catalog = catalogCache,
        availability = availabilityCache,
        shizukuStatus = setup.status.value,
        managerIntentAvailable = managerAvailable,
        warnings = CaptureSourceWarnings.of(capture.value),
        noiseSuppression = suppressNoise,
        communicationEffects = communication,
        error = lastError
    )

    private companion object {
        const val SUPPRESSION = "capture-noise-suppression"
        const val COMMUNICATION = "capture-communication-effects"
    }
}
