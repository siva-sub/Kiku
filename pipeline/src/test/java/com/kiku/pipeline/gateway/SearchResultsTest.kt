package com.kiku.pipeline.gateway

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchResultsTest {
    private val client = SearchClient()
    private val gateway = ProviderGateway(InMemoryProviderConfigStore(), InMemoryProviderSecretStore(), client = client)

    @Test
    fun `Context reads only descriptions and ignores paging and provider metadata`() {
        val rows = (1..10).joinToString { index ->
            """{"title":"Item $index","url":"https://example.org/$index","description":"Plain $index",
                "published_at":null,"entities":[],"summary":"ignored"}"""
        }
        client.response = """{"results":[$rows],"next_cursor":"next","request_id":"id"}"""
        gateway.grantSearch("one", SearchProvider.CONTEXT)
        val hits = runBlocking { gateway.search("one", SearchProvider.CONTEXT, "query") }
        assertEquals((1..3).map { "Plain $it" }, hits.map { it.summary })
        assertEquals(1, client.requests.size)
    }

    @Test
    fun `malformed fields, unsafe destinations and duplicate links cannot crowd out valid hits`() {
        val invalid = listOf(
            "javascript:alert(1)", "file:///local", "https://user@example.com", "https://127.0.0.1/x",
            "https://local.test/\u202e", "https://example.org/" + "a".repeat(3_000)
        ).joinToString { """{"title":"fake","url":"$it","summary":"fake"}""" }
        val hits = results("""[
            false, null, $invalid,
            {"title":"key","url":"https://secret.test","summary":"credential"},
            {"title":{},"url":"https://invalid.test","summary":true},
            {"title":"Tea","url":"https://example.org","summary":"source"},
            {"title":"Again","url":"https://example.org","summary":"duplicate"},
            {"title":"Other","url":"https://example.net","summary":"","snippet":"short","content":"ignored"}
        ]""")
        assertEquals(listOf(
            SearchHit("Tea", "https://example.org", "source"),
            SearchHit("Other", "https://example.net", "short")
        ), hits)
        assertEquals(1, client.requests.size)
    }

    @Test
    fun `only three bounded plain text excerpts come back, never page content or hidden controls`() {
        val rows = (1..5).joinToString { index ->
            """{"title":"<b>Tea</b>\n${"x".repeat(300)}","url":"https://example.org/$index",
                "summary":"one\u202e\t two\u0000 ${"z".repeat(2_000)}","content":"ignored"}"""
        }
        val hits = results("[$rows]")
        assertEquals((1..3).map { "https://example.org/$it" }, hits.map { it.url })
        for (hit in hits) {
            assertTrue(hit.title.startsWith("Tea x"))
            assertTrue(hit.title.length <= 160)
            assertTrue(hit.summary.startsWith("one two z"))
            assertTrue(hit.summary.length <= 512)
            assertFalse("ignored" in hit.summary)
        }
    }

    private fun results(rows: String): List<SearchHit> {
        gateway.configure(Role.SUGGESTIONS, ProviderClass.NETWORK, "https://api.deepseek.com", "model", "key")
        gateway.grantSearch("one", SearchProvider.DEEPSEEK)
        client.response = """{"results":$rows}"""
        return runBlocking { gateway.search("one", SearchProvider.DEEPSEEK, "query") }
    }
}
