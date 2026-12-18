package com.kiku.app.controller

import com.kiku.pipeline.gateway.EgressRecord
import com.kiku.pipeline.gateway.ProviderId
import com.kiku.pipeline.gateway.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A connection check has no meeting file, so its egress still needs a durable, idempotent record. */
class DiagnosticEgressLogTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `diagnostic egress is durable and a repeated event id is not duplicated`() {
        val log = DiagnosticEgressLog(folder.newFolder("provider-diagnostics"))
        val record = EgressRecord(
            role = Role.CHAT,
            providerId = ProviderId("openai-compatible"),
            bytesOut = 12,
            durationMs = 3,
            consentedThisSession = false,
            atMs = 100,
            sessionId = null,
            eventId = "event-1",
            endpoint = "https://api.example.test/v1"
        )

        log.append(record)
        log.append(record)

        val file = folder.root.walkTopDown().first { it.name == "provider-egress.json" }
        val text = file.readText()
        assertEquals(1, Regex("\"eventId\":\"event-1\"").findAll(text).count())
        assertTrue(text.contains("\"role\":\"CHAT\""))
    }
}
