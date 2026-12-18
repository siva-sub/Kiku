package com.kiku.pipeline.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kiku.pipeline.session.MeetingFile
import com.kiku.pipeline.session.MeetingPatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The audit journal is append-only across the gateway's bounded ring: a long meeting must not lose its first
 * egress just because 512 later calls filled memory, and a repeated persist must not duplicate anything.
 */
class EgressAuditTest {
    @Test
    fun `a 600 call session keeps the records that fell out of the gateway ring`() {
        val all = (1..600).map(::record)
        var journal: String? = null
        for (end in 1..600) {
            journal = EgressAudit.merge(journal, all.subList(maxOf(0, end - RING), end))
        }

        val stored = entries(journal)
        assertEquals(600, stored.size)
        assertEquals((1L..600L).toList(), stored.map { it.get("bytes").asLong })
        assertEquals(all.map { it.eventId }, stored.map { it.get("eventId").asString })
    }

    @Test
    fun `persisting the current ring again is idempotent`() {
        val all = (1..600).map(::record)
        var journal = EgressAudit.merge(null, all.take(RING))
        journal = EgressAudit.merge(journal, all.drop(RING))

        assertEquals(journal, EgressAudit.merge(journal, all.drop(RING)))
        assertEquals(journal, EgressAudit.merge(journal, all.takeLast(RING)))
        assertEquals(600, entries(journal).size)
    }

    @Test
    fun `two distinct calls in the same millisecond are both kept`() {
        val at = 1_000L
        val first = record(1, atMs = at)
        val second = record(2, atMs = at)

        val stored = entries(EgressAudit.merge(null, listOf(first, second)))

        assertEquals(2, stored.size)
        assertEquals(2, stored.map { it.get("eventId").asString }.distinct().size)
        assertEquals(listOf(at, at), stored.map { it.get("atMs").asLong })
    }

    @Test
    fun `legacy entries without an event id are read back and kept`() {
        val legacy =
            """[{"role":"ASR","provider":"openai-compatible","bytes":12,"durationMs":3,""" +
                """"consented":true,"atMs":100}]"""

        val stored = entries(EgressAudit.merge(legacy, listOf(record(9))))

        assertEquals(2, stored.size)
        assertEquals("ASR", stored.first().get("role").asString)
        assertFalse("legacy entry is not given a synthetic identity", stored.first().has("eventId"))
        assertEquals(9L, stored.last().get("bytes").asLong)
    }

    @Test
    fun `a repeated event id is kept once`() {
        val first = record(1)
        val previous =
            """[{"role":"ASR","provider":"openai-compatible","bytes":1,"durationMs":1,""" +
                """"consented":true,"atMs":1,"eventId":"${first.eventId}"}]"""

        val stored = entries(EgressAudit.merge(previous, listOf(first)))

        assertEquals(1, stored.size)
    }

    @Test
    fun `the journal survives the meeting frontmatter round trip`() {
        val journal = EgressAudit.merge(null, listOf(record(1), record(2)))
        val content = MeetingPatch.metadata(
            "---\ntitle: \"Meeting\"\n---\n\n# Meeting\n",
            mapOf("x_kiku_egress" to journal)
        )

        val stored = MeetingFile.parse(content).frontmatter["x_kiku_egress"]

        assertEquals(journal, stored)
        assertEquals(journal, EgressAudit.merge(stored, listOf(record(1), record(2))))
    }

    @Test
    fun `a malformed journal is an error rather than silent history loss`() {
        assertThrows(IllegalArgumentException::class.java) {
            EgressAudit.merge("not-json", listOf(record(1)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            EgressAudit.merge("{}", listOf(record(1)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            EgressAudit.merge(
                """[{"role":"ASR","provider":"openai-compatible","bytes":1,"durationMs":1,"consented":false}]""",
                listOf(record(1))
            )
        }
        assertEquals(1, entries(EgressAudit.merge("[]", listOf(record(1)))).size)
    }

    private fun entries(journal: String?): List<JsonObject> =
        JsonParser.parseString(journal ?: error("no journal written")).asJsonArray.map { it.asJsonObject }

    private fun record(n: Int, atMs: Long = n.toLong()) = EgressRecord(
        role = Role.ASR,
        providerId = ProviderId("openai-compatible"),
        bytesOut = n.toLong(),
        durationMs = 1,
        consentedThisSession = true,
        atMs = atMs,
        sessionId = "meeting-a",
        eventId = "event-$n",
        endpoint = "https://api.example.test/v1"
    )

    private companion object {
        const val RING = 512
    }
}
