package com.kiku.pipeline.gateway

import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException

sealed interface LocalDestinationCheck {
    data object Allowed : LocalDestinationCheck
    data class Blocked(val code: ProviderFailureCode, val reason: String) : LocalDestinationCheck
}

fun interface HostResolver {
    fun resolve(host: String): List<InetAddress>

    companion object {
        val SYSTEM = HostResolver { host -> InetAddress.getAllByName(host).toList() }
    }
}

/**
 * The runtime half of the local-server lock.
 *
 * A textual private host is not enough: a name can resolve to public and private addresses, or be rebound
 * after the settings screen looked at it. Every address the resolver returns must be private, and this check
 * runs immediately before each gateway request rather than only when the profile is saved. Local requests
 * also bypass proxies in the HTTP client, so the checked destination is the one contacted.
 */
class LocalDestinationGuard(private val resolver: HostResolver = HostResolver.SYSTEM) {

    fun check(endpoint: String): LocalDestinationCheck {
        val uri = runCatching { URI(endpoint) }.getOrNull()
            ?: return LocalDestinationCheck.Blocked(
                ProviderFailureCode.ENDPOINT_INVALID,
                "local endpoint is not a valid URL"
            )
        val host = uri.host
            ?: return LocalDestinationCheck.Blocked(
                ProviderFailureCode.LOCAL_HOST_UNRESOLVED,
                "local endpoint has no host"
            )
        if (!EndpointPolicy.isPrivateHost(host)) {
            return LocalDestinationCheck.Blocked(
                ProviderFailureCode.LOCAL_DESTINATION_UNSAFE,
                "local servers require a numeric private IP address"
            )
        }
        val addresses = try {
            resolver.resolve(host)
        } catch (_: UnknownHostException) {
            emptyList()
        } catch (_: RuntimeException) {
            emptyList()
        }
        if (addresses.isEmpty()) {
            return LocalDestinationCheck.Blocked(
                ProviderFailureCode.LOCAL_HOST_UNRESOLVED,
                "local endpoint host did not resolve"
            )
        }
        if (addresses.any { !EndpointPolicy.isPrivateAddress(it) }) {
            return LocalDestinationCheck.Blocked(
                ProviderFailureCode.LOCAL_DESTINATION_UNSAFE,
                "local endpoint resolved to a non-private address"
            )
        }
        return LocalDestinationCheck.Allowed
    }
}
