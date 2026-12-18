package com.kiku.pipeline.gateway

import java.security.MessageDigest

/**
 * The single place that says which provider classes a role may offer.
 *
 * Each text task is independent: choosing a cloud endpoint for notes never opts in live suggestions or
 * manual chat. Embeddings stay on-device or on the reader's own server. The Android system
 * recogniser is an ASR implementation only. The UI must render [supportedClasses] instead of every enum
 * value, so it cannot offer a class the gateway would refuse.
 */
object ProviderClassPolicy {

    fun supportedClasses(role: Role): List<ProviderClass> = when (role) {
        Role.ASR -> listOf(
            ProviderClass.ON_DEVICE,
            ProviderClass.SYSTEM_RECOGNIZER,
            ProviderClass.LOCAL_SERVER,
            ProviderClass.NETWORK,
            ProviderClass.DEEPGRAM,
            ProviderClass.ELEVENLABS
        )
        Role.NOTES, Role.CHAT, Role.SUGGESTIONS -> listOf(
            ProviderClass.ON_DEVICE,
            ProviderClass.LOCAL_SERVER,
            ProviderClass.NETWORK
        )
        Role.EMBEDDINGS -> listOf(
            ProviderClass.ON_DEVICE,
            ProviderClass.LOCAL_SERVER
        )
    }

    fun supports(role: Role, providerClass: ProviderClass): Boolean =
        providerClass in supportedClasses(role)

    fun requireSupported(role: Role, providerClass: ProviderClass) {
        if (!supports(role, providerClass)) {
            throw EgressNotPermittedException(
                "${providerClass.name} is not a ${role.name} provider",
                ProviderFailureCode.ROLE_NOT_SUPPORTED
            )
        }
    }
}

/** Ready means a request can be routed now; NotReady keeps the reader's chosen class visible and honest. */
sealed interface ProviderReadiness {
    data object Ready : ProviderReadiness
    data class NotReady(val code: ProviderFailureCode, val detail: String) : ProviderReadiness
}

/**
 * The encrypted secret's identity. The normalized endpoint is part of the identity, so changing the host,
 * scheme, port or base path can never make a request reuse the previous host's key.
 */
data class ProviderProfileKey(
    val role: Role,
    val providerClass: ProviderClass,
    val endpoint: String
) {
    init {
        require(providerClass.mayEgress) { "only an egress provider has a credential profile" }
        require(endpoint.isNotBlank()) { "a credential profile needs an endpoint" }
    }

    /** No host in the file name; the hash is only an identity, not a secret. */
    val secretName: String = buildString {
        append(role.name.lowercase()).append('.').append(providerClass.name.lowercase()).append('.')
        append(digest(endpoint).take(32))
    }

    private companion object {
        fun digest(value: String): String =
            MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}

/** Everything a settings card needs without adding fields to [com.kiku.app.controller.AppSnapshot]. */
data class ProviderConfiguration(
    val role: Role,
    val providerClass: ProviderClass,
    val providerId: ProviderId,
    val endpoint: String,
    val model: String,
    val allowInsecureLocal: Boolean,
    val diarize: Boolean,
    val hasKey: Boolean,
    val readiness: ProviderReadiness,
    val supportedClasses: List<ProviderClass>,
    /** Saved endpoint/model for every supported egress class, so switching never discards the other. */
    val savedProfiles: Map<ProviderClass, ProviderProfileConfig>
)

/** Reachability is a transport answer; inference is a role-shaped answer. They are deliberately separate. */
sealed interface ProviderProbeOutcome {
    data object NotRun : ProviderProbeOutcome
    data object NotApplicable : ProviderProbeOutcome
    data object Verified : ProviderProbeOutcome
    data object Unsupported : ProviderProbeOutcome
    data class Failed(val code: ProviderFailureCode, val httpStatus: Int? = null) : ProviderProbeOutcome
}

/**
 * The result of an explicit connection check. [audit] is the durable egress record; [modelListed] is null
 * when the endpoint has no `/models` listing, not a claim that the model exists.
 */
data class ProviderConnectionResult(
    val role: Role,
    val providerClass: ProviderClass,
    val endpoint: String?,
    val model: String?,
    val reachability: ProviderProbeOutcome,
    val inference: ProviderProbeOutcome,
    val modelListed: Boolean?,
    val durationMs: Long,
    val audit: EgressRecord?
)
