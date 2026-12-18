package com.kiku.app.models

import com.kiku.core.Deliverable
import com.kiku.pipeline.model.ChunkSink
import com.kiku.pipeline.model.FetchOutcome
import com.kiku.pipeline.model.Fetcher
import java.io.IOException
import java.io.InputStream

/** Only allowlisted digests in the signed APK. There is deliberately no network fallback. */
internal class BundledFetcher(
    files: List<Deliverable>, private val open: (String) -> InputStream
) : Fetcher {
    private val pins = files.associateBy { it.pinnedUrl }

    override suspend fun fetch(
        url: String, offset: Long, sink: ChunkSink, onProgress: (Long, Long) -> Unit, shouldContinue: () -> Boolean
    ): FetchOutcome {
        val pin = pins[url] ?: return FetchOutcome.HttpError(404, "Not included in this edition")
        if (offset !in 0..pin.downloadBytes) return FetchOutcome.RestartRequired
        if (!shouldContinue()) return FetchOutcome.Cancelled
        return try {
            open("kiku/${pin.sha256}.bin").use { input ->
                if (!input.advance(offset)) return@use FetchOutcome.RestartRequired
                var copied = offset
                val chunk = ByteArray(256 * 1024)
                while (true) {
                    if (!shouldContinue()) return FetchOutcome.Cancelled
                    val size = input.read(chunk)
                    if (size < 0) break
                    if (!sink.write(chunk, size)) return FetchOutcome.Partial(copied, "Cannot write local model")
                    copied += size
                    onProgress(copied, pin.downloadBytes)
                }
                FetchOutcome.Completed(copied, pin.downloadBytes, offset > 0)
            }
        } catch (error: IOException) {
            FetchOutcome.Partial(offset, "Cannot open included model: ${error.message}")
        }
    }

    private fun InputStream.advance(offset: Long): Boolean {
        var left = offset
        while (left > 0) {
            val skipped = skip(left)
            if (skipped <= 0) return false
            left -= skipped
        }
        return true
    }
}
