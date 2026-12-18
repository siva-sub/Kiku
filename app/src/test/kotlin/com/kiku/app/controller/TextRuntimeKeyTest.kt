package com.kiku.app.controller

import com.kiku.pipeline.gateway.ProviderClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class TextRuntimeKeyTest {

    private val onDevice = TextRuntimeKey(
        providerClass = ProviderClass.ON_DEVICE,
        providerId = "on-device",
        endpoint = "",
        model = "",
        localPackId = "qwen-notes"
    )

    @Test
    fun `the same selection keeps the same cached generator key`() {
        assertEquals(onDevice.value(), onDevice.copy().value())
    }

    @Test
    fun `a different notes pack invalidates the cached generator`() {
        assertNotEquals(onDevice.value(), onDevice.copy(localPackId = "qwen-other").value())
    }

    @Test
    fun `a different provider class or id invalidates the cached generator`() {
        val localServer = onDevice.copy(providerClass = ProviderClass.LOCAL_SERVER, providerId = "local-server")
        assertNotEquals(onDevice.value(), localServer.value())
        assertNotEquals(onDevice.value(), onDevice.copy(providerId = "system-recognizer").value())
    }

    @Test
    fun `an endpoint or model change invalidates the cached generator`() {
        val localServer = TextRuntimeKey(
            providerClass = ProviderClass.LOCAL_SERVER,
            providerId = "local-server",
            endpoint = "http://192.168.1.20:8080",
            model = "qwen",
            localPackId = null
        )
        assertNotEquals(localServer.value(), localServer.copy(endpoint = "http://192.168.1.21:8080").value())
        assertNotEquals(localServer.value(), localServer.copy(model = "qwen3").value())
    }
}
