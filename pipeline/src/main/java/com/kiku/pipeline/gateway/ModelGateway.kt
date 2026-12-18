package com.kiku.pipeline.gateway

/**
 * How a provider gets its inference done (ADR-0022).
 *
 * The distinction is a privacy claim, so it is explicit rather than inferred: only [ON_DEVICE] promises the
 * audio and text never leave the phone, and the platform's own recogniser is [SYSTEM_RECOGNIZER] precisely
 * because Android does not promise it is offline.
 */
enum class ProviderClass {
    ON_DEVICE,
    SYSTEM_RECOGNIZER,
    LOCAL_SERVER,
    NETWORK,
    DEEPGRAM,
    ELEVENLABS;

    /** Whether enabling this provider requires a key. */
    val requiresKey: Boolean get() = this == NETWORK || speechEndpoint != null

    /** Whether this class can leave the device at all. */
    val mayEgress: Boolean get() = this == LOCAL_SERVER || requiresKey
}

/** Endpoint, model and key for a streaming socket. Never log or persist this object. */
data class EgressCredential(
    val providerClass: ProviderClass,
    val endpoint: String,
    val model: String,
    val apiKey: String,
    val diarize: Boolean = false
) {
    override fun toString(): String = "EgressCredential($providerClass, redacted)"
}

/** Independent provider choices: a user may run ASR on-device and notes against their own server. */
enum class Role { ASR, NOTES, SUGGESTIONS, EMBEDDINGS, CHAT }

@JvmInline
value class ProviderId(val value: String)

/**
 * What a provider can actually do. The UI reads this instead of assuming: no "word timing" toggle is shown
 * for a provider that cannot time words, and no language picker for one that cannot switch languages.
 *
 * The vocabulary follows `RecognizerIntent`'s extras, which is where several of these come from for free.
 */
data class Capabilities(
    val streaming: Boolean = false,
    val wordTiming: Boolean = false,
    val wordConfidence: Boolean = false,
    val biasingStrings: Boolean = false,
    val languageDetection: Boolean = false,
    val languageSwitch: Boolean = false,
    val punctuationControl: Boolean = false,
    val diarization: Boolean = false,
    val languages: Set<String> = emptySet()
)

data class ProviderDescriptor(
    val id: ProviderId,
    val displayName: String,
    val role: Role,
    val providerClass: ProviderClass,
    val capabilities: Capabilities,
    /** Shown to the reader before they enable it; states what leaves and where it goes. */
    val egressSummary: String
) {
    val needsConsentPerSession: Boolean get() = providerClass.mayEgress
}

/** What would leave the device if this provider answered the next request (ADR-0022 rule 2). */
data class EgressPreview(
    val role: Role,
    val providerId: ProviderId,
    val approxBytesOut: Long,
    /** A single redacted line so the reader sees the shape of what leaves, not its content. */
    val sampleLine: String
)

/**
 * A consent preview together with the exact provider routing it described.
 *
 * The prompt is answered later, so the controller holds this object and hands it back to
 * [ProviderGateway.grant]. The grant succeeds only while the same provider, endpoint, model and key are still
 * configured; a settings change while the reader is deciding refuses the old preview instead of granting the
 * new endpoint behind the old message. The key itself is never stored here, only a non-reversible fingerprint.
 */
class ConsentRequest internal constructor(
    val preview: EgressPreview,
    val endpoint: String,
    val model: String,
    internal val keyFingerprint: String,
    val diarize: Boolean = false
)

/** One recorded egress, written to the session file as `x_kiku_egress` (ADR-0022 rule 4). */
data class EgressRecord(
    val role: Role,
    val providerId: ProviderId,
    val bytesOut: Long,
    val durationMs: Long,
    val consentedThisSession: Boolean,
    val atMs: Long,
    /** The meeting session this request belongs to; null only for a caller that has no session. */
    val sessionId: String? = null,
    /** Durable identity for [EgressAudit.merge]; the gateway always writes a real UUID. */
    val eventId: String = "",
    /** The host actually used for this request, or null when the route is platform-owned/unknown. */
    val endpoint: String? = null
)

/** Consent is per session and never remembered (ADR-0022 rule 2). */
sealed interface Consent {
    /** On-device and system-recogniser providers need none. */
    data object NotRequired : Consent
    data class Granted(val sessionId: String, val atMs: Long) : Consent
    data object Refused : Consent
}

class EgressNotPermittedException(
    message: String,
    failureCode: ProviderFailureCode = ProviderFailureCode.CONSENT_REQUIRED
) : ProviderFailureException(failureCode, message)

/** The selected class is preserved, but it has no usable endpoint/model/key yet. */
class ProviderNotReadyException(val readiness: ProviderReadiness.NotReady) :
    ProviderFailureException(readiness.code, readiness.detail)

/**
 * The only component allowed to open a socket for inference (ADR-0022 rule 3).
 *
 * Every role resolves through [select], every request passes [authorise] before leaving, and every completed
 * request produces an [EgressRecord]. A detekt rule and a unit test assert that the HTTP client is constructed
 * here and nowhere else, so the rule survives future contributors.
 */
interface ModelGateway {

    fun providers(role: Role): List<ProviderDescriptor>

    fun selected(role: Role): ProviderDescriptor

    /** Enable a provider for one role. Throws [EgressNotPermittedException] when consent is missing. */
    fun select(role: Role, id: ProviderId, consent: Consent)

    /** True when the session must ask before the next request. */
    fun consentNeeded(role: Role): EgressPreview?

    /** Record consent for this session after the reader accepted the preview. */
    fun grant(role: Role, sessionId: String, atMs: Long)

    /** Revoke everything for a session, e.g. when it ends or the reader taps "stop sharing". */
    fun revokeAll(sessionId: String)

    /** Credentials for a streaming transport; null when the role is not on a streaming provider. */
    open fun streamingCredential(role: Role): EgressCredential? = null

    /** Wrap an egress-capable request so it is authorised, measured and recorded. */
    suspend fun <T> authorise(
        role: Role,
        sessionId: String,
        approxBytesOut: Long,
        request: suspend () -> T
    ): T

    /** Every egress this process performed, newest last. Bounded in memory; the file is the record. */
    fun records(): List<EgressRecord>
}

/** A provider that can answer for one role. Capabilities come from the descriptor, not from the call site. */
interface Provider {
    val descriptor: ProviderDescriptor

    /** Cheap liveness/availability check used by the settings screen. Never sends audio or transcript. */
    suspend fun probe(): ProviderHealth
}

sealed interface ProviderHealth {
    data object Ready : ProviderHealth
    data class Unavailable(val reason: String) : ProviderHealth
    /** Reachable, but would need consent before serving a real request. */
    data object ReadyNeedsConsent : ProviderHealth
}
