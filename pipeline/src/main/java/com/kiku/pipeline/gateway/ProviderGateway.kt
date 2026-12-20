package com.kiku.pipeline.gateway

import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * The per-role provider gateway: the only inference egress path (ADR-0022). A selected class stays durable
 * when NotReady instead of resetting to on-device, and consent is frozen with the exact routing it described.
 */
class ProviderGateway(
    private val configStore: ProviderConfigStore,
    private val secrets: ProviderSecretStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val client: OpenAiCompatibleClient = OpenAiCompatibleClient(),
    private val localDestinations: LocalDestinationGuard = LocalDestinationGuard()
) : ModelGateway {

    private val selectedByRole = ConcurrentHashMap<Role, ProviderId>().apply {
        Role.entries.forEach { role ->
            val saved = configStore.selectedClass(role)
            put(role, saved?.let(ProviderDescriptors::idFor) ?: ProviderDescriptors.ON_DEVICE)
        }
    }
    private val consents = ConsentLedger()
    private val journal = EgressJournal()
    private val state = ProviderStateResolver(configStore, secrets, localDestinations)
    private val searches = SearchRoutes(state, consents) { selected(Role.SUGGESTIONS) }
    private val voyage = VoyageRoutes(client, journal, clock)
    private val writer = ProviderConfigurationWriter(configStore, secrets)
    private val migration = LegacyProviderMigration(configStore, secrets)
    private val catalogs = ProviderModels(this, client, secrets)
    private val connectionCheck = ProviderConnectionCheckRunner(ProviderConnectionProbe(client), journal, clock, state)

    override fun providers(role: Role): List<ProviderDescriptor> = ProviderDescriptors.descriptors(role)

    override fun selected(role: Role): ProviderDescriptor =
        providers(role).firstOrNull { it.id == selectedByRole[role] } ?: ProviderDescriptors.onDevice(role)

    @Synchronized
    override fun select(role: Role, id: ProviderId, consent: Consent) {
        val descriptor = providers(role).firstOrNull { it.id == id }
            ?: refuse("${id.value} is not a provider for ${role.name}", ProviderFailureCode.ROLE_NOT_SUPPORTED)
        if (consent is Consent.Refused) {
            throw EgressNotPermittedException("network consent refused", ProviderFailureCode.CONSENT_REFUSED)
        }
        if (descriptor.providerClass.requiresKey && consent is Consent.Granted) {
            state.readiness(role, descriptor.providerClass).requireReady()
        }
        consents.revokeRole(role)
        selectedByRole[role] = id
        configStore.putSelectedClass(role, descriptor.providerClass)
        if (descriptor.providerClass.requiresKey && consent is Consent.Granted) {
            grant(role, consent.sessionId, consent.atMs)
        }
    }

    override fun consentNeeded(role: Role): EgressPreview? = consentNeeded(role,
        if (role == Role.ASR) 1_000_000L else 64_000L,
        if (role == Role.ASR) "[captured audio segment]" else "[transcript excerpt]")

    fun consentNeeded(role: Role, approxBytesOut: Long, sampleLine: String): EgressPreview? {
        require(approxBytesOut >= 0) { "approximate bytes must not be negative" }
        val descriptor = selected(role)
        if (!descriptor.providerClass.requiresKey) return null
        return EgressPreview(role, descriptor.id, approxBytesOut, sampleLine)
    }

    @Synchronized
    fun consentRequest(role: Role, approxBytesOut: Long, sampleLine: String): ConsentRequest? {
        val preview = consentNeeded(role, approxBytesOut, sampleLine) ?: return null
        val key = state.configuredRoute(role, selected(role)).consentKey()
        return ConsentRequest(preview, key.endpoint, key.model, key.keyFingerprint, key.diarize)
    }

    @Synchronized
    fun hasSessionConsent(role: Role, sessionId: String): Boolean =
        state.readyNetworkRoute(role, selected(role))?.let { consents.has(sessionId, it.consentKey()) } == true

    @Synchronized
    override fun grant(role: Role, sessionId: String, atMs: Long) {
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        val descriptor = selected(role)
        if (!descriptor.providerClass.requiresKey) return
        consents.grant(sessionId, state.configuredRoute(role, descriptor).consentKey())
    }

    @Synchronized
    fun grant(request: ConsentRequest, sessionId: String) {
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        val role = request.preview.role
        consents.grant(sessionId, request, state.readyNetworkRoute(role, selected(role)))
    }

    @Synchronized override fun revokeAll(sessionId: String) {
        consents.revokeAll(sessionId)
        voyage.revoke(sessionId)
    }

    /** Switching AI off must not revoke permission for the ongoing speech recording. */
    @Synchronized fun revokeAiConsent() {
        ProviderDescriptors.CHAT_ROLES.forEach(consents::revokeRole)
        voyage.clear()
    }

    @Synchronized
    override fun streamingCredential(role: Role): EgressCredential? {
        val descriptor = selected(role)
        if (descriptor.providerClass.speechEndpoint == null) return null
        return state.readyNetworkRoute(role, descriptor)?.credential()
    }

    /** Bind a stream to one exact grant. Recheck the grant on every enqueue without decrypting the key again. */
    @Synchronized
    internal fun streamingGrant(sessionId: String, provider: ProviderClass): StreamingGrant {
        if (provider.speechEndpoint == null) {
            refuse("Speech provider changed", ProviderFailureCode.ROUTING_CHANGED)
        }
        val routing = route(Role.ASR, sessionId, expectedProvider = provider)
        return StreamingGrant(routing.credential(), consents.validity(sessionId, routing.consentKey()),
            { start, bytes -> journal.record(routing, Role.ASR, bytes, start, clock(), sessionId) }, clock)
    }

    override suspend fun <T> authorise(
        role: Role, sessionId: String, approxBytesOut: Long, request: suspend () -> T
    ): T {
        val routing = route(role, sessionId, allowSystemRecognizer = true)
        return journal.measured(routing, sessionId, clock, approxBytesOut) {
            ClientResult(request(), approxBytesOut)
        }
    }

    override fun records(): List<EgressRecord> = auditRecords()
    fun auditRecords(): List<EgressRecord> = journal.all()
    fun auditRecordsFor(sessionId: String): List<EgressRecord> = journal.forSession(sessionId)
    fun diagnosticAuditRecords(): List<EgressRecord> = journal.all().filter { it.sessionId == null }

    /** Session key only. Folder indexing excludes queries and reranking; meeting grants exclude indexing. */
    @Synchronized fun grantVoyage(sessionId: String, key: String, documents: Boolean, rerank: Boolean) =
        voyage.grant(sessionId, key, documents, rerank)
    fun revokeVoyage(sessionId: String) = voyage.revoke(sessionId)
    fun voyageGranted(sessionId: String, documents: Boolean): Boolean = voyage.granted(sessionId, documents)
    fun voyageRerankGranted(sessionId: String): Boolean = voyage.rerankGranted(sessionId)

    /** One approved query or up to sixteen document chunks. Returns 512 floats per input, in input order. */
    suspend fun voyageEmbed(sessionId: String, texts: List<String>, documents: Boolean): List<FloatArray> =
        voyage.request(sessionId) { VoyageWire.embedding(texts, documents) }

    /** Return a permutation, never remote text or a score that could override a local evidence threshold. */
    suspend fun voyageRerank(sessionId: String, query: String, documents: List<String>): List<Int> =
        voyage.request(sessionId) { VoyageWire.rerank(query, documents) }

    /** Availability is not permission. Search has its own grant, never inherited from text consent. */
    @Synchronized fun searchProvider(): SearchProvider? = searches.available()
    @Synchronized fun grantSearch(sessionId: String, provider: SearchProvider) = searches.grant(sessionId, provider)
    @Synchronized fun revokeSearch(sessionId: String) = consents.revokeSearch(sessionId)
    @Synchronized
    fun searchGranted(sessionId: String, provider: SearchProvider): Boolean = searches.granted(sessionId, provider)

    suspend fun search(sessionId: String, provider: SearchProvider, query: String): List<SearchHit> =
        withTimeoutOrNull(4_000L) {
            cancellableCall { register ->
                val wire = SearchWire(provider, query)
                val grant = synchronized(this@ProviderGateway) { searches.authorise(sessionId, provider) }
                journal.measured(grant.routing, sessionId, clock) {
                    client.search(wire, grant.routing.apiKey, grant.guard(register))
                }
            }
        } ?: throw ProviderTransportException("search timed out")

    suspend fun chat(
        role: Role, sessionId: String, system: String, prompt: String,
        maxTokens: Int = 120, thinking: ThinkingLevel = ThinkingLevel.OFF, structuredNotes: Boolean = false,
        tuning: ModelTuning? = null
    ): ChatResult {
        if (role !in ProviderDescriptors.CHAT_ROLES) throw notSupported("chat", role)
        return cancellableCall { register ->
            egress(role, sessionId) { route ->
                val payload = ChatPayload(system, prompt, maxTokens, thinking,
                    structuredNotes && role == Role.NOTES, goSession = route.goSession).tuned(route, tuning)
                client.chat(route.baseUrl, route.apiKey, route.model, payload, route.descriptor.providerClass, register)
            }
        }
    }

    /** Pin [expectedProvider] for multi-chunk files so a settings change cannot redirect a later part. */
    suspend fun transcribe(
        role: Role, sessionId: String, wav: ByteArray, model: String? = null, expectedProvider: ProviderClass? = null
    ): AsrResult {
        if (role != Role.ASR) throw notSupported("transcription", role)
        return cancellableCall { register ->
            egress(role, sessionId, expectedProvider) { routing ->
                if (routing.consented && model != null && model != routing.model) {
                    refuse("Speech model changed", ProviderFailureCode.ROUTING_CHANGED)
                }
                client.transcribe(routing.baseUrl, routing.apiKey, model ?: routing.model, wav,
                    providerClass = routing.descriptor.providerClass, diarize = routing.diarize, onConnect = register)
            }
        }
    }

    suspend fun embed(role: Role, sessionId: String, texts: List<String>): List<List<Float>> {
        if (role != Role.EMBEDDINGS) throw notSupported("embeddings", role)
        return egress(role, sessionId) { route ->
            client.embed(route.baseUrl, route.apiKey, route.model, texts, route.descriptor.providerClass)
        }
    }

    /** Validate before saving. Incomplete profiles persist; a failed save leaves the working profile intact. */
    @Synchronized
    fun configure(
        role: Role, providerClass: ProviderClass, endpoint: String, model: String, apiKey: String?,
        allowInsecureLocal: Boolean = false, diarize: Boolean = false
    ) {
        ProviderClassPolicy.requireSupported(role, providerClass)
        if (providerClass.mayEgress) {
            writer.write(role, providerClass, endpoint, model, apiKey, allowInsecureLocal, diarize)
        }
        consents.revokeRole(role)
        selectedByRole[role] = ProviderDescriptors.idFor(providerClass)
        configStore.putSelectedClass(role, providerClass)
    }

    @Synchronized
    fun clearKey(role: Role) {
        consents.revokeRole(role)
        val descriptor = selected(role)
        val profile = state.currentProfile(role, descriptor.providerClass) ?: return
        if (profile.endpoint.isNotBlank()) secrets.remove(state.profileRef(role, descriptor.providerClass, profile))
    }

    fun hasKey(role: Role): Boolean = state.hasKey(role, selected(role))
    fun endpoint(role: Role): String? = state.endpoint(role, selected(role))
    fun model(role: Role): String? = state.model(role, selected(role))
    fun profile(role: Role, providerClass: ProviderClass): ProviderProfileConfig? = state.profile(role, providerClass)
    fun readiness(role: Role): ProviderReadiness = state.readiness(role, selected(role).providerClass)
    fun configuration(role: Role): ProviderConfiguration = state.configuration(role, selected(role))

    /** Imports the old role-wide layout once; see [LegacyProviderMigration] for the key rules. */
    @Synchronized
    fun migrateLegacy(role: Role, legacyClass: ProviderClass?) {
        val applied = migration.migrate(role, legacyClass) ?: return
        consents.revokeRole(role)
        selectedByRole[role] = ProviderDescriptors.idFor(applied)
    }

    /** Explicit settings probe; see [ProviderConnectionCheckRunner]. */
    suspend fun checkConnection(role: Role): ProviderConnectionResult =
        connectionCheck.check(role, selected(role))

    /** Blocking settings-only lookup. Null uses the matching saved key; blank explicitly omits it. */
    fun listTextModels(role: Role, endpoint: String, draftKey: String?): ModelList =
        catalogs.text(role, endpoint, draftKey)

    /** Blocking settings-only lookup. Deepgram discovery never sends a credential. */
    fun listSpeechModels(service: ProviderClass, draftKey: String?): ModelList = catalogs.speech(service, draftKey)

    private fun <T> egress(
        role: Role, sessionId: String, expectedProvider: ProviderClass? = null, call: (Routing) -> ClientResult<T>
    ): T {
        val routing = route(role, sessionId, expectedProvider = expectedProvider)
        return journal.measured(routing, sessionId, clock) { call(routing) }
    }

    @Synchronized
    private fun route(
        role: Role, sessionId: String, allowSystemRecognizer: Boolean = false, expectedProvider: ProviderClass? = null
    ): Routing {
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        val descriptor = selected(role)
        if (expectedProvider != null && descriptor.providerClass != expectedProvider) {
            refuse("Provider changed", ProviderFailureCode.ROUTING_CHANGED)
        }
        if (allowSystemRecognizer && role == Role.ASR &&
            descriptor.providerClass == ProviderClass.SYSTEM_RECOGNIZER
        ) {
            return Routing(descriptor, "", "", "system", endpoint = null, consented = false)
        }
        if (!descriptor.providerClass.mayEgress) {
            refuse("${role.name} is configured on-device", ProviderFailureCode.ROLE_NOT_SUPPORTED)
        }
        val routing = state.configuredRoute(role, descriptor)
        if (!descriptor.providerClass.requiresKey) return routing
        if (!consents.has(sessionId, routing.consentKey())) {
            refuse("network consent has not been granted for this session", ProviderFailureCode.CONSENT_REQUIRED)
        }
        val family = OpenCodeFamily.from(routing.baseUrl, descriptor.providerClass)
        val alias = if (family == OpenCodeFamily.GO) consents.alias(sessionId) else null
        return routing.copy(consented = true, goSession = alias)
    }

    private fun notSupported(capability: String, role: Role): EgressNotPermittedException =
        EgressNotPermittedException("$capability is not available for ${role.name}",
            ProviderFailureCode.ROLE_NOT_SUPPORTED)

    private fun refuse(message: String, code: ProviderFailureCode): Nothing =
        throw EgressNotPermittedException(message, code)
}
