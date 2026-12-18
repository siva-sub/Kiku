package com.kiku.pipeline.gateway

import java.net.InetAddress
import java.net.URI

/** Only an unproxied HTTPS origin with no URL credentials or parameters receives special wire options. */
internal fun URI.isDirectApi(expectedHost: String): Boolean =
    scheme.equals("https", ignoreCase = true) && host.equals(expectedHost, ignoreCase = true) &&
        (port == -1 || port == 443) && userInfo == null && rawQuery == null && rawFragment == null

sealed interface EndpointValidation {
    data class Valid(val baseUrl: String) : EndpointValidation
    data class Invalid(
        val reason: String,
        val code: ProviderFailureCode = ProviderFailureCode.ENDPOINT_INVALID
    ) : EndpointValidation
}

/**
 * The endpoint lock (ADR-0022 rule 3): a request can only go to the host the reader configured.
 *
 * Cloud endpoints are HTTPS-only. A local server must be a private/loopback destination for both schemes,
 * which also stops a public host being disguised as a LAN server and skipping per-session consent. Cleartext
 * to a private host is a separate, per-profile opt-in and defaults off; this policy never infers it from an
 * old configuration.
 *
 * Android cannot express RFC1918/ULA ranges in a static network-security-config, so the platform layer has
 * to permit cleartext broadly. [LocalDestinationGuard] is the runtime half: every resolved address for a
 * local endpoint must be private, and it runs before each gateway request.
 */
object EndpointPolicy {

    fun validate(
        raw: String,
        providerClass: ProviderClass,
        allowInsecureLocal: Boolean = false
    ): EndpointValidation {
        if (raw.isBlank()) return EndpointValidation.Invalid("endpoint is empty", ProviderFailureCode.ENDPOINT_MISSING)
        if (!providerClass.mayEgress) {
            return EndpointValidation.Invalid(
                "${providerClass.name} has no endpoint",
                ProviderFailureCode.ROLE_NOT_SUPPORTED
            )
        }
        val uri = runCatching { URI(raw.trim()) }.getOrNull()
            ?: return EndpointValidation.Invalid("endpoint is not a valid URL")
        val problem = structuralProblem(uri) ?: schemeProblem(uri, providerClass, allowInsecureLocal)
        val base = raw.trim().trimEnd('/')
        val fixed = providerClass.speechEndpoint
        return when {
            problem != null -> problem
            fixed != null && base != fixed -> EndpointValidation.Invalid("This provider requires $fixed.")
            else -> EndpointValidation.Valid(base)
        }
    }

    /** No DNS lookup: a name that merely looks local must not cause a network call during validation. */
    fun isPrivateHost(host: String): Boolean {
        val lower = host.lowercase().removePrefix("[").removeSuffix("]")
        // HttpURLConnection cannot pin a separately resolved hostname. Numeric destinations avoid the
        // check/connect DNS-rebinding gap; use 127.0.0.1 rather than localhost for reverse forwarding.
        return isPrivateIpv6(lower) || isPrivateIpv4(lower)
    }

    /** The resolved-address check used by [LocalDestinationGuard]; it is stricter than the textual check. */
    fun isPrivateAddress(address: InetAddress): Boolean {
        val bytes = address.address
        return if (bytes.size == 4) {
            privateIpv4(bytes)
        } else {
            privateIpv6(bytes)
        }
    }

    private fun structuralProblem(uri: URI): EndpointValidation.Invalid? = when {
        uri.userInfo != null -> EndpointValidation.Invalid("credentials in a URL are not allowed")
        uri.rawQuery != null || uri.rawFragment != null ->
            EndpointValidation.Invalid("a base endpoint must not carry a query or fragment")
        uri.host.isNullOrBlank() -> EndpointValidation.Invalid("endpoint has no host")
        uri.port !in -1..65535 -> EndpointValidation.Invalid("endpoint port is invalid")
        hasTraversal(uri.path.orEmpty()) -> EndpointValidation.Invalid("endpoint path is not normalised")
        else -> null
    }

    private fun schemeProblem(
        uri: URI,
        providerClass: ProviderClass,
        allowInsecureLocal: Boolean
    ): EndpointValidation.Invalid? {
        val host = uri.host.orEmpty()
        return when (uri.scheme?.lowercase()) {
            "https" -> if (providerClass == ProviderClass.LOCAL_SERVER && !isPrivateHost(host)) {
                EndpointValidation.Invalid("a local server must be a private host")
            } else {
                null
            }
            "http" -> when {
                providerClass != ProviderClass.LOCAL_SERVER ->
                    EndpointValidation.Invalid(
                        "cloud endpoints must use https",
                        ProviderFailureCode.CLEARTEXT_FORBIDDEN
                    )
                !isPrivateHost(host) ->
                    EndpointValidation.Invalid(
                        "cleartext is allowed only for a private host",
                        ProviderFailureCode.CLEARTEXT_FORBIDDEN
                    )
                !allowInsecureLocal -> EndpointValidation.Invalid(
                    "cleartext to this private host needs an explicit local opt-in",
                    ProviderFailureCode.CLEARTEXT_NOT_OPTED_IN
                )
                else -> null
            }
            else -> EndpointValidation.Invalid("endpoint must use https (or opted-in private http)")
        }
    }

    private fun hasTraversal(path: String): Boolean =
        ".." in path.split('/') || "%2e%2e" in path.lowercase()

    private fun isPrivateIpv6(host: String): Boolean =
        host.contains(':') &&
            (host == "::1" || host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80"))

    private fun isPrivateIpv4(host: String): Boolean {
        val raw = host.split('.')
        if (raw.size != 4 || raw.any { it.toIntOrNull() == null }) return false
        val parts = raw.map { it.toInt() }
        if (parts.any { it !in 0..255 }) return false
        return privateIpv4(byteArrayOf(parts[0].toByte(), parts[1].toByte(), parts[2].toByte(), parts[3].toByte()))
    }

    private fun privateIpv4(bytes: ByteArray): Boolean {
        val first = bytes[0].toInt() and 0xFF
        val second = bytes[1].toInt() and 0xFF
        return first == 10 || first == 127 ||
            (first == 192 && second == 168) ||
            (first == 172 && second in 16..31) ||
            (first == 169 && second == 254) ||
            (first == 100 && second in 64..127)
    }

    private fun privateIpv6(bytes: ByteArray): Boolean {
        val first = bytes[0].toInt() and 0xFF
        if (first == 0xFC || first == 0xFD) return true
        if (first == 0xFE && (bytes[1].toInt() and 0xC0) == 0x80) return true
        if (bytes.take(15).all { it == 0.toByte() } && bytes[15] == 1.toByte()) return true
        // IPv4-mapped addresses are reported as Inet4Address by the JDK, but accept the byte form too.
        val mapped = bytes.take(10).all { it == 0.toByte() } &&
            bytes[10] == 0xFF.toByte() && bytes[11] == 0xFF.toByte()
        return mapped && privateIpv4(bytes.copyOfRange(12, 16))
    }
}
