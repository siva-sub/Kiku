package com.kiku.pipeline.gateway

/** Search is a separate, optional destination for live suggestions, not a model or a text permission. */
enum class SearchProvider(val endpoint: String) {
    DEEPSEEK("https://api.deepseek.com/v1/tools/search"),
    CONTEXT("https://api.context.dev/v1/search");

    internal val id = ProviderId("search-${name.lowercase()}")
    internal val descriptor = ProviderDescriptor(
        id, "$name search", Role.SUGGESTIONS, ProviderClass.NETWORK, Capabilities(),
        "A short search query leaves the phone after separate consent for this session."
    )
}

/** All methods run under the provider configuration lock. No search credential is stored with a grant. */
internal class SearchRoutes(
    private val state: ProviderStateResolver,
    private val consents: ConsentLedger,
    private val suggestions: () -> ProviderDescriptor
) {
    fun available(): SearchProvider? = SearchProvider.entries.firstOrNull { route(it) != null }

    fun grant(sessionId: String, provider: SearchProvider) {
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        val key = requiredRoute(provider).consentKey()
        consents.revokeSearch(sessionId)
        consents.grant(sessionId, key)
    }

    fun granted(sessionId: String, provider: SearchProvider): Boolean =
        route(provider)?.let { consents.has(sessionId, it.consentKey()) } == true

    fun authorise(sessionId: String, provider: SearchProvider): SearchGrant {
        val routing = requiredRoute(provider)
        val key = routing.consentKey()
        if (!consents.has(sessionId, key)) throw EgressNotPermittedException("search consent required")
        return SearchGrant(routing.copy(consented = true), consents.validity(sessionId, key))
    }

    private fun requiredRoute(provider: SearchProvider) = route(provider)
        ?: throw EgressNotPermittedException("Search provider unavailable", ProviderFailureCode.ROUTING_CHANGED)

    /** Bind consent to the actual suggestions profile, but audit the fixed search URL, not the chat base. */
    private fun route(provider: SearchProvider): Routing? {
        val selected = suggestions()
        return when (provider) {
            SearchProvider.CONTEXT -> {
                if (selected.providerClass != ProviderClass.ON_DEVICE) return null
                Routing(provider.descriptor, provider.endpoint, "", "", provider.endpoint, consented = false)
            }
            SearchProvider.DEEPSEEK -> {
                if (selected.providerClass != ProviderClass.NETWORK) return null
                val route = state.readyNetworkRoute(Role.SUGGESTIONS, selected) ?: return null
                val base = TextCatalog.DEEPSEEK.endpoint
                if (route.baseUrl != base && route.baseUrl != base.removeSuffix("/v1")) return null
                if (!route.apiKey.validHeaderKey()) return null
                route.copy(descriptor = provider.descriptor, endpoint = provider.endpoint)
            }
        }
    }
}

/** Do not let a grant revoked and then reissued while opening the connection revive an older request. */
internal class SearchGrant(val routing: Routing, private val valid: () -> Boolean) {
    fun guard(register: OnChatConnect): OnChatConnect = { disconnect ->
        register(disconnect)
        if (!valid()) throw EgressNotPermittedException("search consent expired")
    }
}
