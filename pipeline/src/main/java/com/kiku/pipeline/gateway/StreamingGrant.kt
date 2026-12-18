package com.kiku.pipeline.gateway

/**
 * One frozen route and one audit record per captured stream. A per-chunk record would evict the start
 * of even a short meeting from the journal. The socket owner holds the gateway lock during [send] so
 * revocation cannot race the check and enqueue; never hold it while waiting for the network.
 */
internal class StreamingGrant(
    val credential: EgressCredential,
    private val isValid: () -> Boolean,
    private val audit: (started: Long, bytes: Long) -> Unit,
    clock: () -> Long,
) : AutoCloseable {
    private val started = clock()
    private var bytes = 0L
    private var closed = false

    /** Count application payload bytes accepted by WebSocket.send, not unsent samples or HTTP headers. */
    @Synchronized
    fun send(payloadBytes: Int, enqueue: () -> Boolean): Boolean {
        if (closed || !isValid()) throw EgressNotPermittedException("Speech streaming consent expired")
        if (!enqueue()) return false
        bytes += payloadBytes
        return true
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        audit(started, bytes)
    }
}
