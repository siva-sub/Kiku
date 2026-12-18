package com.kiku.pipeline.model

/**
 * The transport `DeliverableStore` is allowed to use (ADR-0024).
 *
 * Kept as an interface with **no HTTP types** so the store stays testable on a plain JVM, and so the network
 * client lives in exactly one place in the app (ADR-0022 rule 3). The store owns the destination file, the
 * digest and the cancellation flag; the fetcher only moves bytes.
 */
interface Fetcher {

    /**
     * Stream [url] into [sink], starting at byte [offset].
     *
     * Implementations must send `Range: bytes=<offset>-` when [offset] is greater than zero and report
     * [FetchOutcome.Completed.resumed] truthfully — a server that answers 200 instead of 206 means the bytes
     * restart, and the store must truncate rather than append.
     *
     * [shouldContinue] is polled between chunks; returning false must abort promptly and produce
     * [FetchOutcome.Cancelled].
     */
    suspend fun fetch(
        url: String,
        offset: Long,
        sink: ChunkSink,
        onProgress: (bytesWritten: Long, totalBytes: Long) -> Unit,
        shouldContinue: () -> Boolean
    ): FetchOutcome
}

/** A byte destination supplied by the store. Implementations do not close it. */
fun interface ChunkSink {
    /** Returns false when the sink refused the bytes (for example, disk full). */
    fun write(buffer: ByteArray, length: Int): Boolean
}

sealed interface FetchOutcome {
    /** All bytes arrived. [resumed] says whether the server honoured the Range request. */
    data class Completed(val bytesWritten: Long, val totalBytes: Long, val resumed: Boolean) : FetchOutcome

    /** The transfer stopped early. [bytesWritten] is what landed and may be resumed later. */
    data class Partial(val bytesWritten: Long, val reason: String) : FetchOutcome

    data class HttpError(val code: Int, val message: String) : FetchOutcome

    data class NetworkError(val message: String) : FetchOutcome

    data object Cancelled : FetchOutcome

    /**
     * The server refused the `Range` request. Reported **before any bytes are written**, so the store can truncate
     * the partial file and start again from zero without ever appending two different origins into one file.
     */
    data object RestartRequired : FetchOutcome
}
