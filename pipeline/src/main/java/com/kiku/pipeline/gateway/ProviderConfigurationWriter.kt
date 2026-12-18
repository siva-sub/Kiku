package com.kiku.pipeline.gateway

/**
 * Validates a candidate profile and then writes it, in that order.
 *
 * A malformed endpoint is refused before the previous profile, key or selection is touched. A missing key
 * or model is not a bad write: it is saved as a NotReady profile so the reader's class choice is preserved.
 * A host change removes the old profile's key and never carries it to the new endpoint.
 */
internal class ProviderConfigurationWriter(
    private val configStore: ProviderConfigStore,
    private val secrets: ProviderSecretStore
) {

    fun write(
        role: Role,
        providerClass: ProviderClass,
        endpoint: String,
        model: String,
        apiKey: String?,
        allowInsecureLocal: Boolean,
        diarize: Boolean = false
    ) {
        val existing = configStore.profile(role, providerClass)
        val candidate = candidate(role, existing, providerClass, endpoint, model, apiKey, allowInsecureLocal)
        val diarized = diarize && providerClass.speechEndpoint != null
        if (candidate.hasProfile) {
            configStore.putProfile(
                role, providerClass,
                ProviderProfileConfig(candidate.endpoint, candidate.model, candidate.optIn, diarized)
            )
        }
        if (providerClass.requiresKey && candidate.key != null) {
            if (apiKey != null) {
                if (apiKey.isBlank()) secrets.remove(candidate.key) else secrets.put(candidate.key, apiKey)
            }
            val oldKey = existing?.endpoint?.takeIf(String::isNotBlank)?.let {
                ProviderProfileKey(role, providerClass, it)
            }
            if (oldKey != null && oldKey != candidate.key) secrets.remove(oldKey)
        }
    }

    private fun validateSpeechConfig(providerClass: ProviderClass, model: String, apiKey: String?) {
        if (providerClass.speechEndpoint == null) return
        if (model.isNotBlank() && !providerClass.supportsModel(model)) {
            throw EgressNotPermittedException("Unsupported speech model", ProviderFailureCode.MODEL_MISSING)
        }
        if (!apiKey.isNullOrBlank() && !apiKey.validSpeechKey()) {
            throw EgressNotPermittedException("Invalid speech key", ProviderFailureCode.KEY_MISSING)
        }
    }

    private fun candidate(
        role: Role,
        existing: ProviderProfileConfig?,
        providerClass: ProviderClass,
        endpoint: String,
        model: String,
        apiKey: String?,
        allowInsecureLocal: Boolean
    ): Candidate {
        var normalizedEndpoint = endpoint.trim().trimEnd('/').ifBlank { existing?.endpoint.orEmpty() }
        val normalizedModel = model.trim().ifBlank { existing?.model.orEmpty() }
        validateSpeechConfig(providerClass, normalizedModel, apiKey)
        val optIn = allowInsecureLocal && providerClass == ProviderClass.LOCAL_SERVER
        if (normalizedEndpoint.isNotBlank()) {
            when (val validation = EndpointPolicy.validate(normalizedEndpoint, providerClass, optIn)) {
                is EndpointValidation.Invalid ->
                    throw EgressNotPermittedException(validation.reason, validation.code)
                is EndpointValidation.Valid -> normalizedEndpoint = validation.baseUrl
            }
        }
        if (!apiKey.isNullOrBlank() && normalizedEndpoint.isBlank()) {
            throw EgressNotPermittedException(
                "an API key needs an endpoint",
                ProviderFailureCode.ENDPOINT_MISSING
            )
        }
        return Candidate(
            endpoint = normalizedEndpoint,
            model = normalizedModel,
            optIn = optIn,
            key = normalizedEndpoint.takeIf(String::isNotBlank)?.let {
                ProviderProfileKey(role = role, providerClass = providerClass, endpoint = it)
            },
            hasProfile = normalizedEndpoint.isNotBlank() || normalizedModel.isNotBlank() || existing != null
        )
    }

    private data class Candidate(
        val endpoint: String,
        val model: String,
        val optIn: Boolean,
        val key: ProviderProfileKey?,
        val hasProfile: Boolean
    )
}
