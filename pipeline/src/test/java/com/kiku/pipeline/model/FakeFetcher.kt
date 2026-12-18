package com.kiku.pipeline.model

import kotlinx.coroutines.delay
import java.security.MessageDigest

/**
 * A transport for tests: deterministic bytes, honest resume semantics, and switchable failure modes.
 *
 * It reproduces the one behaviour that matters most for ADR-0024 — a server that ignores `Range` must report
 * [FetchOutcome.RestartRequired] *before writing*, so the store truncates instead of concatenating.
 */
class FakeFetcher(
    private val payload: ByteArray,
    private val supportsRange: Boolean = true,
    private val mode: Mode = Mode.OK,
    /** Stop after this many chunks; used to exercise cancellation. */
    private val cancelAfterChunks: Int = Int.MAX_VALUE
) : Fetcher {

    enum class Mode { OK, WRONG_BYTES, HTTP_ERROR, NETWORK_ERROR, SHORT_READ }

    var lastOffset: Long = -1
    var calls: Int = 0

    override suspend fun fetch(
        url: String,
        offset: Long,
        sink: ChunkSink,
        onProgress: (bytesWritten: Long, totalBytes: Long) -> Unit,
        shouldContinue: () -> Boolean
    ): FetchOutcome {
        calls++
        lastOffset = offset
        if (offset > 0 && !supportsRange) return FetchOutcome.RestartRequired

        when (mode) {
            Mode.HTTP_ERROR -> return FetchOutcome.HttpError(503, "service unavailable")
            Mode.NETWORK_ERROR -> return FetchOutcome.NetworkError("no route to host")
            else -> Unit
        }

        val source = if (mode == Mode.WRONG_BYTES) ByteArray(payload.size) { 0x5A } else payload
        val total = source.size.toLong()
        var position = offset
        var chunks = 0

        while (position < total) {
            // Cancellation is its own outcome: the contract says a false from shouldContinue means
            // FetchOutcome.Cancelled, not a short read.
            if (!shouldContinue() || chunks >= cancelAfterChunks) return FetchOutcome.Cancelled
            val length = minOf(CHUNK, (total - position).toInt())
            if (mode == Mode.SHORT_READ && position > total / 2) {
                return FetchOutcome.Partial(position, "connection dropped")
            }
            if (!sink.write(source.copyOfRange(position.toInt(), position.toInt() + length), length)) {
                return FetchOutcome.NetworkError("sink refused bytes (disk full?)")
            }
            position += length
            chunks++
            onProgress(position, total)
            delay(1)
        }
        return FetchOutcome.Completed(position, total, resumed = offset > 0)
    }

    companion object {
        const val CHUNK = 8 * 1024

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
