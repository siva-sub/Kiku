package com.kiku.pipeline.gateway

/**
 * Derives readiness and the active profile from durable configuration without mutating or probing anything.
 * Kept separate so the gateway's routing code stays a short read of the same rules.
 */
internal class ProviderStateResolver(
    private val configStore: ProviderConfigStore,
    private val secrets: ProviderSecretStore,
    private val localDestinations: LocalDestinationGuard
) {

    fun profile(role: Role, providerClass: ProviderClass): ProviderProfileConfig? =
        configStore.profile(role, providerClass)

    fun currentProfile(role: Role, providerClass: ProviderClass): ProviderProfileConfig? =
        if (providerClass.mayEgress) profile(role, providerClass) else null

    fun profileRef(role: Role, providerClass: ProviderClass, profile: ProviderProfileConfig): ProviderProfileKey =
        ProviderProfileKey(role, providerClass, profile.endpoint)

    fun hasKey(role: Role, providerClass: ProviderClass, profile: ProviderProfileConfig?): Boolean =
        profile != null && providerClass.requiresKey && profile.endpoint.isNotBlank() &&
            if (providerClass.speechEndpoint != null) {
                key(role, providerClass, profile).validSpeechKey()
            } else {
                secrets.has(profileRef(role, providerClass, profile))
            }

    fun readiness(role: Role, providerClass: ProviderClass): ProviderReadiness = when (providerClass) {
        ProviderClass.ON_DEVICE -> ProviderReadiness.Ready
        ProviderClass.SYSTEM_RECOGNIZER ->
            if (role == Role.ASR) {
                ProviderReadiness.Ready
            } else {
                ProviderReadiness.NotReady(
                    ProviderFailureCode.ROLE_NOT_SUPPORTED,
                    "the system recogniser is an ASR provider only"
                )
            }
        ProviderClass.LOCAL_SERVER, ProviderClass.NETWORK, ProviderClass.DEEPGRAM, ProviderClass.ELEVENLABS ->
            egressReadiness(role, providerClass)
    }

    fun hasKey(role: Role, descriptor: ProviderDescriptor): Boolean =
        hasKey(role, descriptor.providerClass, currentProfile(role, descriptor.providerClass))

    fun endpoint(role: Role, descriptor: ProviderDescriptor): String? =
        currentProfile(role, descriptor.providerClass)?.endpoint?.takeIf(String::isNotBlank)

    fun model(role: Role, descriptor: ProviderDescriptor): String? =
        currentProfile(role, descriptor.providerClass)?.model?.takeIf(String::isNotBlank)

    fun configuration(role: Role, descriptor: ProviderDescriptor): ProviderConfiguration {
        val profile = currentProfile(role, descriptor.providerClass)
        val saved = ProviderClassPolicy.supportedClasses(role)
            .filter { it.mayEgress }
            .mapNotNull { providerClass -> profile(role, providerClass)?.let { providerClass to it } }
            .toMap()
        return ProviderConfiguration(
            role = role,
            providerClass = descriptor.providerClass,
            providerId = descriptor.id,
            endpoint = profile?.endpoint.orEmpty(),
            model = profile?.model.orEmpty(),
            allowInsecureLocal = profile?.allowInsecureLocal == true,
            diarize = profile?.diarize == true,
            hasKey = hasKey(role, descriptor),
            readiness = readiness(role, descriptor.providerClass),
            supportedClasses = ProviderClassPolicy.supportedClasses(role),
            savedProfiles = saved
        )
    }

    /** Freeze the validated profile and actual key together, before checking or recording consent. */
    fun configuredRoute(role: Role, descriptor: ProviderDescriptor): Routing {
        val provider = descriptor.providerClass
        ProviderClassPolicy.requireSupported(role, provider)
        val profile = currentProfile(role, provider)
            ?: throw ProviderNotReadyException(missingEndpoint())
        val key = key(role, provider, profile)
        validate(profile, provider, key).requireReady()
        checkLocalDestination(provider, profile)
        return Routing(descriptor, profile.endpoint, key, profile.model, profile.endpoint, consented = false,
            diarize = provider.speechEndpoint != null && profile.diarize)
    }

    fun readyNetworkRoute(role: Role, descriptor: ProviderDescriptor): Routing? {
        if (!descriptor.providerClass.requiresKey) return null
        return try {
            configuredRoute(role, descriptor)
        } catch (_: ProviderNotReadyException) {
            null
        }
    }

    private fun key(role: Role, providerClass: ProviderClass, profile: ProviderProfileConfig): String {
        if (!providerClass.requiresKey || profile.endpoint.isBlank()) return ""
        return runCatching { secrets.get(profileRef(role, providerClass, profile)) }.getOrNull().orEmpty()
    }

    private fun checkLocalDestination(providerClass: ProviderClass, profile: ProviderProfileConfig) {
        if (providerClass != ProviderClass.LOCAL_SERVER) return
        when (val check = localDestinations.check(profile.endpoint)) {
            is LocalDestinationCheck.Blocked ->
                throw ProviderNotReadyException(ProviderReadiness.NotReady(check.code, check.reason))
            LocalDestinationCheck.Allowed -> Unit
        }
    }

    private fun egressReadiness(role: Role, providerClass: ProviderClass): ProviderReadiness {
        val profile = profile(role, providerClass) ?: return missingEndpoint()
        return validate(profile, providerClass, key(role, providerClass, profile))
    }

    private fun missingEndpoint() = ProviderReadiness.NotReady(
        ProviderFailureCode.ENDPOINT_MISSING, "Add an endpoint to use this provider."
    )

    private fun validate(
        profile: ProviderProfileConfig, providerClass: ProviderClass, key: String
    ): ProviderReadiness {
        return when (
            val validation = EndpointPolicy.validate(profile.endpoint, providerClass, profile.allowInsecureLocal)
        ) {
            is EndpointValidation.Invalid -> ProviderReadiness.NotReady(validation.code, validation.reason)
            is EndpointValidation.Valid -> when {
                !providerClass.supportsModel(profile.model) -> ProviderReadiness.NotReady(
                    ProviderFailureCode.MODEL_MISSING,
                    "Choose a supported model for this endpoint."
                )
                providerClass.requiresKey && (key.isBlank() ||
                    (providerClass.speechEndpoint != null && !key.validSpeechKey())) ->
                    ProviderReadiness.NotReady(
                        ProviderFailureCode.KEY_MISSING,
                        "This endpoint needs a key for this exact host. The class stays selected but disabled."
                    )
                else -> ProviderReadiness.Ready
            }
        }
    }
}

internal fun ProviderReadiness.requireReady() {
    if (this is ProviderReadiness.NotReady) throw ProviderNotReadyException(this)
}
