package com.kiku.pipeline.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

/** Only numeric private destinations are used, so check/connect cannot re-resolve a rebinding hostname. */
class LocalDestinationGuardTest {
    private val private = address(192, 168, 1, 10)
    private val public = address(8, 8, 8, 8)

    @Test
    fun `private numeric destinations are allowed`() {
        val guard = LocalDestinationGuard(HostResolver { listOf(private) })
        assertEquals(LocalDestinationCheck.Allowed, guard.check("http://192.168.1.10:8080/v1"))
    }

    @Test
    fun `a resolver returning a public address is blocked`() {
        val guard = LocalDestinationGuard(HostResolver { listOf(private, public) })
        val blocked = guard.check("http://192.168.1.10/v1") as LocalDestinationCheck.Blocked
        assertEquals(ProviderFailureCode.LOCAL_DESTINATION_UNSAFE, blocked.code)
    }

    @Test
    fun `an unresolved numeric destination is blocked`() {
        val guard = LocalDestinationGuard(HostResolver { emptyList() })
        val blocked = guard.check("http://192.168.1.10:8080") as LocalDestinationCheck.Blocked
        assertEquals(ProviderFailureCode.LOCAL_HOST_UNRESOLVED, blocked.code)
    }

    @Test
    fun `runtime and checked resolver failures are named`() {
        listOf<Exception>(IllegalStateException("fixture"), UnknownHostException("fixture")).forEach { error ->
            val guard = LocalDestinationGuard(HostResolver { throw error })
            val blocked = guard.check("http://192.168.1.10") as LocalDestinationCheck.Blocked
            assertEquals(ProviderFailureCode.LOCAL_HOST_UNRESOLVED, blocked.code)
        }
    }

    @Test
    fun `hostnames are refused before any resolver can race the connection`() {
        var calls = 0
        val guard = LocalDestinationGuard(HostResolver { calls++; listOf(private) })
        listOf("nas.local", "nas", "localhost", "public.example.test").forEach { host ->
            assertTrue(guard.check("http://$host/v1") is LocalDestinationCheck.Blocked)
        }
        assertEquals(0, calls)
    }

    @Test
    fun `a public literal is blocked`() {
        val guard = LocalDestinationGuard(HostResolver { listOf(public) })
        assertTrue(guard.check("https://8.8.8.8/v1") is LocalDestinationCheck.Blocked)
    }

    private fun address(vararg bytes: Int): InetAddress =
        InetAddress.getByAddress(bytes.map { it.toByte() }.toByteArray())
}
