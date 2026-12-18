package com.kiku.pipeline.gateway

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ModelTuningTest {
    private val deepSeek = "https://api.deepseek.com/v1"
    private val go = "https://opencode.ai/inference/go/openai/v1"

    @Test fun `oversize input fails locally before any client call and cannot leak text in the error`() {
        val client = GatewayTestClient()
        val gateway = ProviderGateway(InMemoryProviderConfigStore(), InMemoryProviderSecretStore(), client = client)
        gateway.configure(Role.CHAT, ProviderClass.NETWORK, go, "model", "test-key")
        gateway.grant(Role.CHAT, "meeting", 0L)
        val tuning = ModelTuning(go, "model")
        val prompt = "会議".repeat(100)
        for (limits in listOf(tuning.copy(input = 669), tuning.copy(context = 670), tuning.copy(budget = 670))) {
            val error = assertThrows(ProviderFailureException::class.java) {
                runBlocking { gateway.chat(Role.CHAT, "meeting", "system", prompt, tuning = limits) }
            }
            assertEquals(ProviderFailureCode.INPUT_TOO_LARGE, error.failureCode)
            assertFalse(error.message.orEmpty().contains("会議"))
        }
        assertEquals(0, client.chatCalls)
        assertEquals(0L, gateway.auditRecordsFor("meeting").sumOf { it.bytesOut })
        runBlocking { gateway.chat(Role.CHAT, "meeting", "system", prompt, tuning = tuning.copy(input = 670)) }
        assertEquals(prompt, client.lastPrompt)
    }

    @Test fun `catalog routes must match exact discovery endpoints`() {
        val standard = go.replace("/go/", "/")
        val mimo = "https://api.xiaomimimo.com/v1"
        for (url in listOf(go, "$go/responses", standard, "$standard/responses", deepSeek, mimo)) {
            assertEquals(true, ModelTuning(url, "model").isCatalogRoute())
            assertEquals(false, ModelTuning("$url/extra", "model").isCatalogRoute())
        }
    }

    @Test fun `invalid limits never displace positive caps or become user budgets`() {
        val model = ModelTuning(go, "model")
        assertEquals(model, model.copy(context = 0, output = -1, input = Int.MIN_VALUE, budget = -2).sanitized())
        assertEquals(model.copy(context = 128), model.copy(context = 128, budget = 129).sanitized())
        val valid = model.copy(context = Int.MAX_VALUE, output = 1, input = 2, budget = 3)
        assertEquals(valid, valid.sanitized())
    }

    @Test fun `only exact supported catalogs retain their advertised effort choices`() {
        val levels = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max")
        val proposed = ModelTuning(go, "model", efforts = levels + listOf("unknown", "high"), effort = "medium")
        for (endpoint in listOf(go, "$go/responses")) {
            val model = proposed.copy(endpoint = endpoint)
            assertEquals(model.copy(efforts = levels), model.sanitized())
            assertNull(model.copy(effort = "unknown").sanitized().effort)
            assertNull(model.copy(efforts = listOf("low")).sanitized().effort)
        }
        val direct = proposed.copy(endpoint = deepSeek)
        assertEquals(direct.copy(efforts = listOf("low", "high", "max"), effort = null), direct.sanitized())
        for (endpoint in listOf(go.replace("/go/", "/"), "$go/proxy", "$deepSeek/", "https://api.xiaomimimo.com/v1")) {
            assertEquals(ModelTuning(endpoint, "model"), proposed.copy(endpoint = endpoint).sanitized())
        }
    }
}
