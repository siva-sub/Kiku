package com.kiku.pipeline.gateway

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Short live lookups must not inherit the time or response budget for a whole transcription. */
internal enum class HttpBudget {
    INFERENCE, DISCOVERY, SEARCH, VOYAGE;

    fun connectTimeout(default: Int): Int = when (this) {
        INFERENCE -> default
        DISCOVERY -> default.coerceIn(1, 5_000)
        SEARCH, VOYAGE -> default.coerceIn(1, 4_000)
    }

    fun readTimeout(default: Int): Int = when (this) {
        INFERENCE -> default
        DISCOVERY -> default.coerceIn(1, 10_000)
        SEARCH, VOYAGE -> default.coerceIn(1, 4_000)
    }

    fun responseLimit(provider: ProviderClass, default: Int): Int = when {
        this == SEARCH -> minOf(default, 128 * 1024)
        this == VOYAGE -> minOf(default, 256 * 1024)
        provider.speechEndpoint != null -> minOf(default, 4 * 1024 * 1024)
        this == DISCOVERY -> minOf(default, 512 * 1024)
        else -> default
    }

    fun readLimited(input: InputStream, bytesOut: Long, limit: Int): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (out.size() + read > limit) {
                throw ProviderProtocolException(
                    "provider response is too large",
                    bytesOut,
                    ProviderFailureCode.RESPONSE_TOO_LARGE
                )
            }
            out.write(buffer, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }
}
