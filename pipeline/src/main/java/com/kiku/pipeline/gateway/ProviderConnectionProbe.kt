package com.kiku.pipeline.gateway

/** The measurements one connection check made; the gateway wraps it in an audited result. */
internal data class ProbeRun(
    val reachability: ProviderProbeOutcome,
    val inference: ProviderProbeOutcome,
    val modelListed: Boolean?,
    val bytesOut: Long
)

/**
 * An explicit settings probe. It sends only a fixed generic request, never audio or meeting text.
 *
 * `/models` proves reachability, not authentication: some catalogs are public. A role-shaped tiny request
 * proves inference separately, so a listing that exists on an endpoint with a broken chat model is not
 * reported as a working provider. ASR has no honest text-only inference check and says so by leaving
 * inference NotRun. The gateway records the result as diagnostic egress even when no meeting exists.
 */
internal class ProviderConnectionProbe(
    private val client: OpenAiCompatibleClient
) {

    suspend fun run(role: Role, routing: Routing): ProbeRun {
        var bytes = 0L
        var modelListed: Boolean? = null
        val reachability = try {
            val listing = client.models(routing.baseUrl, routing.apiKey, routing.descriptor.providerClass)
            bytes += listing.bytesOut
            modelListed = listing.value.any { it == routing.model }
            ProviderProbeOutcome.Verified
        } catch (error: ProviderHttpException) {
            bytes += error.bytesOut
            if (error.code == 404 || error.code == 405) {
                ProviderProbeOutcome.Unsupported
            } else {
                ProviderProbeOutcome.Failed(error.failureCode, error.code)
            }
        } catch (error: ProviderFailureException) {
            bytes += (error as? ClientFailure)?.bytesOut ?: 0L
            ProviderProbeOutcome.Failed(error.failureCode, error.httpStatus)
        }

        val inference = probeInference(role, routing, reachability) { bytes += it }
        return ProbeRun(reachability, inference, modelListed, bytes)
    }

    private suspend fun probeInference(
        role: Role,
        routing: Routing,
        reachability: ProviderProbeOutcome,
        addBytes: (Long) -> Unit
    ): ProviderProbeOutcome {
        if (role == Role.ASR) return ProviderProbeOutcome.NotRun
        if (reachability is ProviderProbeOutcome.Failed &&
            reachability.code in setOf(ProviderFailureCode.HTTP_UNAUTHORIZED, ProviderFailureCode.HTTP_RATE_LIMITED)
        ) {
            return ProviderProbeOutcome.NotRun
        }
        return try {
            val result = when (role) {
                Role.EMBEDDINGS -> client.embed(
                    routing.baseUrl,
                    routing.apiKey,
                    routing.model,
                    listOf(GENERIC_TEXT),
                    routing.descriptor.providerClass
                )
                else -> client.chat(
                    routing.baseUrl,
                    routing.apiKey,
                    routing.model,
                    ChatPayload(GENERIC_SYSTEM, GENERIC_TEXT, GENERIC_TOKENS),
                    routing.descriptor.providerClass
                )
            }
            addBytes(result.bytesOut)
            ProviderProbeOutcome.Verified
        } catch (error: ProviderHttpException) {
            addBytes(error.bytesOut)
            ProviderProbeOutcome.Failed(error.failureCode, error.code)
        } catch (error: ProviderFailureException) {
            addBytes((error as? ClientFailure)?.bytesOut ?: 0L)
            ProviderProbeOutcome.Failed(error.failureCode, error.httpStatus)
        }
    }

    private companion object {
        const val GENERIC_SYSTEM = "Kiku connectivity check."
        const val GENERIC_TEXT = "Reply with the single word OK."
        const val GENERIC_TOKENS = 4
    }
}
