package com.kiku.pipeline.gateway

/**
 * An explicit settings probe through the same gateway and client, with the route frozen for its duration.
 * It sends only a fixed generic request and writes a diagnostic audit record. It needs no meeting session
 * and never sends audio or transcript text.
 */
internal class ProviderConnectionCheckRunner(
    private val probe: ProviderConnectionProbe,
    private val journal: EgressJournal,
    private val clock: () -> Long,
    private val state: ProviderStateResolver
) {

    suspend fun check(role: Role, descriptor: ProviderDescriptor): ProviderConnectionResult {
        if (!descriptor.providerClass.mayEgress) {
            return ProviderConnectionResult(
                role, descriptor.providerClass, null, null,
                ProviderProbeOutcome.NotApplicable, ProviderProbeOutcome.NotApplicable, null, 0, null
            )
        }
        val routing = state.configuredRoute(role, descriptor)
        val started = clock()
        var bytes = 0L
        var run: ProbeRun? = null
        var failure: ProviderFailureException? = null
        try {
            run = probe.run(role, routing)
            bytes = run.bytesOut
        } catch (error: ProviderFailureException) {
            failure = error
            bytes = (error as? ClientFailure)?.bytesOut ?: 0L
        }
        val audit = journal.record(routing, role, bytes, started, clock(), null)
        if (run == null) {
            throw failure ?: ProviderFailureException(
                ProviderFailureCode.PROVIDER_NOT_AVAILABLE,
                "connection check failed"
            )
        }
        return ProviderConnectionResult(
            role = role,
            providerClass = descriptor.providerClass,
            endpoint = routing.endpoint,
            model = routing.model,
            reachability = run.reachability,
            inference = run.inference,
            modelListed = run.modelListed,
            durationMs = (clock() - started).coerceAtLeast(0),
            audit = audit
        )
    }
}
