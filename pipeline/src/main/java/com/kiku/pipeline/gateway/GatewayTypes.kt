package com.kiku.pipeline.gateway

import com.kiku.core.SpeechCue
import java.util.UUID

internal fun String.validHeaderKey(): Boolean = length in 1..4096 && all { it in '!'..'~' }

/** One bounded chat call. The gateway records the egress; the provider only sees this payload. */
data class ChatPayload(
    val system: String,
    val prompt: String,
    val maxTokens: Int = 120,
    val thinking: ThinkingLevel = ThinkingLevel.OFF,
    val structuredNotes: Boolean = false,
    val goSession: UUID? = null,
    /** Final ceiling includes any reasoning allowance added by the wire protocol. */
    val outputLimit: Int = Int.MAX_VALUE,
    val tuning: ModelTuning? = null
)

data class ChatResult(val text: String, val model: String, val promptTokens: Int, val completionTokens: Int)

/** One timed span of the submitted audio. Speaker numbers are zero-based within the response, not identities. */
data class AsrTurn(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val speaker: Int?,
    /** Same clock as this turn; a nearby sound can precede or follow its words. */
    val speechCues: List<SpeechCue> = emptyList(),
)

/** [text] is the complete transcript even when [turns] cannot be aligned safely. */
data class AsrResult(val text: String, val model: String, val turns: List<AsrTurn> = emptyList())

/** The HTTP body and the number of request bytes that left the device, for the audit record. */
data class ClientResult<T>(val value: T, val bytesOut: Long)

/** A provider failure that still carries how many request bytes were attempted. */
interface ClientFailure {
    val bytesOut: Long
}

/**
 * Safe, named causes. A settings card, a consent sheet and a session failure can all name the same cause
 * without ever carrying a response body, a prompt, a key or a provider-authored message.
 */
enum class ProviderFailureCode {
    ROLE_NOT_SUPPORTED,
    PROVIDER_NOT_AVAILABLE,
    ENDPOINT_MISSING,
    ENDPOINT_INVALID,
    CLEARTEXT_NOT_OPTED_IN,
    CLEARTEXT_FORBIDDEN,
    LOCAL_DESTINATION_UNSAFE,
    LOCAL_HOST_UNRESOLVED,
    MODEL_MISSING,
    KEY_MISSING,
    CONSENT_REQUIRED,
    CONSENT_REFUSED,
    ROUTING_CHANGED,
    HTTP_UNAUTHORIZED,
    HTTP_RATE_LIMITED,
    HTTP_REJECTED,
    REDIRECT_REFUSED,
    TRANSPORT_FAILED,
    PROTOCOL_INVALID,
    RESPONSE_TOO_LARGE,
    INPUT_TOO_LARGE
}

/** The common contract for provider failures; controllers can name the cause without parsing a message. */
open class ProviderFailureException(
    val failureCode: ProviderFailureCode,
    message: String,
    cause: Throwable? = null,
    /** The HTTP status when the failure came from a response, never the response body. */
    val httpStatus: Int? = null
) : RuntimeException(message, cause)

class ProviderHttpException(
    val code: Int,
    message: String,
    override val bytesOut: Long = 0
) : ProviderFailureException(httpFailureCode(code), message, httpStatus = code), ClientFailure

class ProviderTransportException(
    message: String,
    cause: Throwable? = null,
    override val bytesOut: Long = 0
) : ProviderFailureException(ProviderFailureCode.TRANSPORT_FAILED, message, cause), ClientFailure

class ProviderProtocolException(
    message: String,
    override val bytesOut: Long = 0,
    failureCode: ProviderFailureCode = ProviderFailureCode.PROTOCOL_INVALID
) : ProviderFailureException(failureCode, message), ClientFailure

private fun httpFailureCode(status: Int): ProviderFailureCode = when {
    status in 300..399 -> ProviderFailureCode.REDIRECT_REFUSED
    status == 401 || status == 403 -> ProviderFailureCode.HTTP_UNAUTHORIZED
    status == 429 -> ProviderFailureCode.HTTP_RATE_LIMITED
    else -> ProviderFailureCode.HTTP_REJECTED
}
