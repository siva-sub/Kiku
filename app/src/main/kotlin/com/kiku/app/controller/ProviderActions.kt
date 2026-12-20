package com.kiku.app.controller

import com.kiku.pipeline.gateway.ConsentRequest
import com.kiku.pipeline.gateway.EgressAudit
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderConfiguration
import com.kiku.pipeline.gateway.ProviderFailureCode
import com.kiku.pipeline.gateway.ProviderFailureException
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.SpeechProviders
import com.kiku.pipeline.gateway.speechEndpoint
import com.kiku.pipeline.gateway.ThinkingLevel
import com.kiku.pipeline.query.QueryBudget
import com.kiku.pipeline.session.MeetingFile
import com.kiku.pipeline.session.MeetingPatch
import com.kiku.pipeline.text.GeneratedText
import com.kiku.pipeline.text.GenerationRequest
import com.kiku.pipeline.text.TextGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

internal class ProviderActions(private val env: AppEnvironment) {
    val web = MeetingSearch(env, ::persistAudit)
    private val consentMutex = Mutex()
    private val prompts = EgressConsentPrompts()
    private val legacyMigrated = AtomicBoolean(false)
    private val diagnostics = DiagnosticEgressLog(File(env.context.filesDir, "provider-diagnostics"))

    private val configurations = MutableStateFlow<Map<Role, ProviderConfiguration>>(emptyMap())
    val providerConfigurations: StateFlow<Map<Role, ProviderConfiguration>> =
        configurations.asStateFlow()

    private val checks = MutableStateFlow<Map<Role, ProviderConnectionCheck>>(
        Role.entries.associateWith { role ->
            ProviderConnectionCheck.Idle(role, env.gateway.selected(role).providerClass)
        }
    )
    val providerConnectionChecks: StateFlow<Map<Role, ProviderConnectionCheck>> = checks.asStateFlow()

    @Synchronized
    fun refresh() {
        migrateLegacy()
        val currentRoutes = Role.entries.associateWith { env.gateway.configuration(it) }
        configurations.value = currentRoutes
        checks.update { current ->
            Role.entries.associateWith { role ->
                val providerClass = currentRoutes.getValue(role).providerClass
                when (val state = current[role]) {
                    null, is ProviderConnectionCheck.Idle -> ProviderConnectionCheck.Idle(role, providerClass)
                    else -> state
                }
            }
        }
        env.refreshProviderPreferences(currentRoutes.values.map { it.setting() })
        web.refresh()
    }

    /** Old saved layout is imported once, with cleartext local profiles left explicitly not opted in. */
    private fun migrateLegacy() {
        if (!legacyMigrated.compareAndSet(false, true)) return
        Role.entries.forEach { role ->
            val legacyClass = env.preferences.getString("provider.${role.name}", null)
                ?.let { runCatching { ProviderClass.valueOf(it) }.getOrNull() }
                ?: return@forEach
            runCatching { env.gateway.migrateLegacy(role, legacyClass) }
                .onSuccess { env.preferences.edit().remove("provider.${role.name}").apply() }
        }
    }

    fun configure(setting: ProviderSetting, key: String?) {
        save(setting.saveRequest(key))
    }

    fun save(request: ProviderSaveRequest) = env.work("provider-settings") {
        applySettings(request)
    }

    /** Do not let a competing save or refresh pair another route with this draft’s metadata. */
    @Synchronized
    private fun applySettings(request: ProviderSaveRequest) {
        if (request.role == Role.ASR && RuntimeBudget.anyCaptureActive(env)) {
            env.update { it.copy(error = "Change transcription providers after this meeting or import finishes") }
            return
        }
        prompts.cancelRole(request.role)
        env.gateway.configure(
            request.role,
            request.providerClass,
            request.endpoint,
            request.model,
            request.apiKey,
            request.allowInsecureLocal,
            request.diarize
        )
        env.modelTuning.save(request)
        updateCheck(
            request.role,
            ProviderConnectionCheck.Idle(request.role, env.gateway.selected(request.role).providerClass)
        )
        refresh()
    }

    /** Consent is a human decision, outside the inference deadline. Recheck the route at each call. */
    suspend fun prepareSuggestions(sessionId: String, estimate: Long, automatic: Boolean): QueryBudget? {
        if (!ensureConsent(Role.SUGGESTIONS, sessionId, estimate)) return null
        val cloud = env.gateway.selected(Role.SUGGESTIONS).providerClass == ProviderClass.NETWORK
        return suggestionBudget(cloud, env.snapshot.value.requestThinking(Role.SUGGESTIONS), automatic)
    }

    suspend fun ensureConsent(role: Role, sessionId: String, byteEstimate: Long): Boolean {
        if (!allowed(role)) return false
        if (env.gateway.selected(role).providerClass !in
            setOf(ProviderClass.NETWORK, ProviderClass.DEEPGRAM, ProviderClass.ELEVENLABS)
        ) return true
        return consentMutex.withLock {
            if (!allowed(role)) return@withLock false
            if (role == Role.SUGGESTIONS && prompts.declinedSuggestions(sessionId)) return@withLock false
            if (env.gateway.hasSessionConsent(role, sessionId)) return@withLock true
            val request = try {
                env.gateway.consentRequest(role, byteEstimate, sampleLine(role))
            } catch (_: ProviderFailureException) {
                return@withLock false
            } ?: return@withLock false
            val prompt = prompts.open(role, sessionId)
            env.update { it.copy(pendingEgressRole = role, egressDescription = description(request)) }
            try {
                if (!allowed(role) || !prompt.decision.await() || !allowed(role)) return@withLock false
                try {
                    currentCoroutineContext().ensureActive()
                    synchronized(prompts) {
                        if (!allowed(role)) return@withLock false
                        env.gateway.grant(request, sessionId)
                    }
                } catch (_: ProviderFailureException) {
                    return@withLock false
                }
                true
            } finally {
                prompts.close(prompt)
                env.update { it.copy(pendingEgressRole = null, egressDescription = "") }
            }
        }
    }

    fun disableAi() = synchronized(prompts) {
        prompts.cancelAi()
        env.gateway.revokeAiConsent()
    }

    private fun allowed(role: Role) = role == Role.ASR || env.snapshot.value.aiEnabled

    fun grant(role: Role) { prompts.allow(role) }
    fun refuse() { prompts.refuse() }

    fun revoke(sessionId: String) {
        prompts.cancelSession(sessionId)
        env.gateway.revokeAll(sessionId)
    }

    fun text(role: Role, sessionId: String): TextGenerator = object : TextGenerator {
        override val providerId: String get() = env.gateway.selected(role).id.value
        override suspend fun generate(request: GenerationRequest): GeneratedText {
            val bytes = (request.system + request.prompt).toByteArray(Charsets.UTF_8).size.toLong()
            check(ensureConsent(role, sessionId, bytes)) { "Kept $role on this device: network consent was refused" }
            val start = System.nanoTime()
            try {
                val settings = env.snapshot.value
                val level = settings.requestThinking(role)
                val deadline = if (role == Role.NOTES && level != ThinkingLevel.OFF) {
                    maxOf(120_000L, request.deadlineMs)
                } else request.deadlineMs
                val answer = withTimeoutOrNull(deadline) {
                    check(allowed(role)) { "AI is disabled" }
                    check(role != Role.NOTES || env.store.canGenerateNotes(sessionId, env.snapshot.value)) {
                        "This meeting is no longer available for notes"
                    }
                    env.gateway.chat(role, sessionId, request.system, request.prompt, request.maxTokens,
                        thinking = level, structuredNotes = request.structuredNotes, tuning = settings.tuningFor(role))
                } ?: throw ProviderFailureException(ProviderFailureCode.TRANSPORT_FAILED, "Provider timed out")
                return GeneratedText(answer.text, providerId, answer.completionTokens,
                    (System.nanoTime() - start) / 1_000_000, complete = true)
            } finally { persistAudit(sessionId) }
        }
        override fun close() = Unit
    }

    /**
     * User-initiated settings probe. There is no session and no meeting text; the gateway sends one fixed
     * generic request, freezes the route, and records the egress in the diagnostic journal.
     */
    fun checkConnection(role: Role) = env.work("provider-connection") {
        if (!allowed(role)) return@work
        val providerClass = env.gateway.selected(role).providerClass
        updateCheck(role, ProviderConnectionCheck.Running(role, providerClass))
        try {
            val result = env.gateway.checkConnection(role)
            updateCheck(role, ProviderConnectionCheck.Completed(result))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ProviderFailureException) {
            updateCheck(
                role,
                ProviderConnectionCheck.Refused(
                    role, providerClass, failure.failureCode,
                    failure.message ?: "provider connection refused"
                )
            )
        } catch (_: Exception) {
            updateCheck(
                role,
                ProviderConnectionCheck.Refused(
                    role, providerClass, ProviderFailureCode.PROVIDER_NOT_AVAILABLE,
                    "connection check failed"
                )
            )
        } finally {
            runCatching { env.gateway.diagnosticAuditRecords().forEach(diagnostics::append) }
        }
    }

    fun persistAudit(sessionId: String) {
        val rows = env.gateway.auditRecordsFor(sessionId)
        if (rows.isEmpty()) return
        env.store.updateContent(sessionId) { content ->
            val previous = MeetingFile.parse(content).frontmatter["x_kiku_egress"]
            MeetingPatch.metadata(content, mapOf("x_kiku_egress" to EgressAudit.merge(previous, rows)))
        }
    }

    private fun updateCheck(role: Role, state: ProviderConnectionCheck) {
        checks.update { it + (role to state) }
    }

    private fun description(request: ConsentRequest): String = with(request.preview) {
        val provider = env.gateway.selected(role).providerClass
        if (role == Role.ASR && provider.speechEndpoint != null) {
            val state = env.snapshot.value
            val model = if (state.importingAudio) request.model else
                SpeechProviders.liveModel(provider, request.model, request.diarize)
            val data = if (state.importingAudio) {
                "Send file ${state.importPosition} (about $approxBytesOut bytes) in parts of up to 10 minutes"
            } else "Stream captured speech until recording stops and buffered speech finishes"
            val labels = if (request.diarize) "Includes speaker separation." else "Speaker separation is off."
            return@with "$data to ${request.endpoint} ($model). $labels Provider charges and data policies apply."
        }
        val scope = if (role == Role.CHAT) "this conversation and its selected meetings" else "this meeting"
        val amount = when (role) {
            Role.SUGGESTIONS -> "About $approxBytesOut bytes of recent text, plus context, per request."
            else -> "About $approxBytesOut bytes for this request."
        }
        "${egressContent(role)} to ${request.endpoint} for $scope only. $amount"
    }

    private fun sampleLine(role: Role): String = when (role) {
        Role.ASR -> "[captured audio segment]"
        Role.CHAT -> "[question and selected meeting excerpts]"
        Role.SUGGESTIONS -> "[recent transcript window]"
        Role.NOTES, Role.EMBEDDINGS -> "[transcript excerpt]"
    }

    private fun egressContent(role: Role): String = when (role) {
        Role.ASR -> "Send captured speech audio"
        Role.CHAT -> "Send your question, recent chat and selected excerpts with any sound cues (no audio)"
        Role.SUGGESTIONS -> "For live suggestions and questions, automatically send recent transcript text, " +
            "sound cues, speaker names, questions, meeting context and matching knowledge excerpts with filenames " +
            "(no audio)"
        Role.NOTES -> "Send transcript excerpts, sound cues, speaker names and the notes template " +
            "(no audio or personal notes)"
        Role.EMBEDDINGS -> "Send knowledge excerpts"
    }
}
