package com.kiku.pipeline.gateway

import java.util.ArrayDeque
import java.util.UUID

/** The frozen route of one authorised request; the audit reads this, never the settings at completion. */
internal data class Routing(
    val descriptor: ProviderDescriptor,
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val endpoint: String?,
    val consented: Boolean,
    val goSession: UUID? = null,
    val diarize: Boolean = false
) {
    fun consentKey() = ConsentKey(descriptor.role, descriptor.id, baseUrl, model, keyFingerprint(apiKey), diarize)

    fun credential() = EgressCredential(descriptor.providerClass, baseUrl, model, apiKey, diarize)

    override fun toString(): String = "Routing(${descriptor.id}, redacted)"
}

/** The gateway's bounded recent window. The meeting file is the durable journal (see [EgressAudit]). */
internal class EgressJournal(private val maxRecords: Int = 512) {
    private val records = ArrayDeque<EgressRecord>()

    /** Keep the frozen destination and attempted bytes even for failures or cancellation. */
    @Suppress("TooGenericExceptionCaught")
    inline fun <T> measured(
        routing: Routing, sessionId: String, clock: () -> Long, approxBytesOut: Long = 0L,
        call: () -> ClientResult<T>
    ): T {
        val started = clock()
        var bytes = approxBytesOut
        return try {
            val result = call()
            bytes = result.bytesOut
            result.value
        } catch (error: RuntimeException) {
            bytes = (error as? ClientFailure)?.bytesOut ?: approxBytesOut
            throw error
        } finally {
            record(routing, routing.descriptor.role, bytes, started, clock(), sessionId)
        }
    }

    fun record(
        routing: Routing,
        role: Role,
        bytesOut: Long,
        startedAtMs: Long,
        atMs: Long,
        sessionId: String?
    ): EgressRecord {
        val record = EgressRecord(
            role = role,
            providerId = routing.descriptor.id,
            bytesOut = bytesOut,
            durationMs = (atMs - startedAtMs).coerceAtLeast(0),
            consentedThisSession = routing.consented,
            atMs = atMs,
            sessionId = sessionId,
            eventId = UUID.randomUUID().toString(),
            endpoint = routing.endpoint
        )
        add(record)
        return record
    }

    private fun add(record: EgressRecord) = synchronized(records) {
        records.addLast(record)
        while (records.size > maxRecords) records.removeFirst()
    }

    fun all(): List<EgressRecord> = synchronized(records) { records.toList() }

    fun forSession(sessionId: String): List<EgressRecord> =
        synchronized(records) { records.filter { it.sessionId == sessionId } }
}
