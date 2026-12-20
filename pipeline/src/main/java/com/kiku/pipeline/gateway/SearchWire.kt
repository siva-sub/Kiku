package com.kiku.pipeline.gateway

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI

/** Untrusted excerpts, not instructions. The gateway never fetches result links. */
data class SearchHit(val title: String, val url: String, val summary: String) {
    override fun toString(): String = "SearchHit(redacted)"
}

/** The only wire fields are the short query and, for DeepSeek, a count. No meeting or model metadata. */
internal class SearchWire(val provider: SearchProvider, query: String) {
    val body: ByteArray = encode(query)

    private fun encode(query: String): ByteArray {
        fun tooLarge(): Nothing = throw ProviderProtocolException(
            "search request too large", failureCode = ProviderFailureCode.INPUT_TOO_LARGE
        )
        if (query.length > MAX_BYTES) tooLarge()
        if (query.isBlank()) throw ProviderProtocolException("empty search query")
        val bytes = JsonObject().apply {
            addProperty("query", query)
            // https://api-docs.deepseek.com/guides/search/ — no full page or original question.
            if (provider == SearchProvider.DEEPSEEK) addProperty("count", MAX_HITS)
        }.toString().toByteArray()
        if (bytes.size > MAX_BYTES) tooLarge()
        return bytes
    }

    fun decode(raw: String, bytesOut: Long, key: String): ClientResult<List<SearchHit>> {
        fun invalid(): Nothing = throw ProviderProtocolException("invalid search response", bytesOut)
        if (!strictObject(raw)) invalid()
        val root = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrElse { invalid() }
        if (root.has("error")) invalid()
        val results = root.get("results")?.takeIf { it.isJsonArray }?.asJsonArray ?: invalid()
        val hits = results.asSequence().mapNotNull { it.takeIf(JsonElement::isJsonObject)?.asJsonObject?.hit(key) }
            .distinctBy(SearchHit::url).take(MAX_HITS).toList()
        return ClientResult(hits, bytesOut)
    }

    private fun JsonObject.hit(key: String): SearchHit? {
        val url = string("url").takeIf(::safeLink) ?: return null
        val title = string("title").plain(160)
        val summary = when (provider) {
            SearchProvider.CONTEXT -> string("description")
            SearchProvider.DEEPSEEK -> string("summary").ifBlank { string("snippet") }
        }.plain(512)
        if (title.isBlank() || summary.isBlank()) return null
        if (key.isNotEmpty() && listOf(title, url, summary).any { key in it }) return null
        return SearchHit(title, url, summary)
    }

    private fun JsonObject.string(field: String): String =
        get(field)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.orEmpty()

    private fun String.plain(limit: Int): String = replace(TAG, " ").replace(SPACING, " ").trim()
        .take(limit).trimEnd { it.isWhitespace() || it.isHighSurrogate() }

    /** Public-looking HTTPS citations only. Do not resolve the host, even to validate it. */
    private fun safeLink(raw: String): Boolean {
        if (raw.length !in 1..2_048) return false
        val link = runCatching { URI(raw) }.getOrNull() ?: return false
        val host = link.host?.lowercase() ?: return false
        if (link.scheme != "https" || link.userInfo != null || link.port !in HTTPS_PORTS) return false
        val domain = '.' in host && host.last().isLetter()
        if (!domain || host.endsWith(".local") || host.endsWith(".localhost")) return false
        return !HIDDEN.containsMatchIn(link.schemeSpecificPart) && !HIDDEN.containsMatchIn(link.fragment.orEmpty())
    }

    private companion object {
        const val MAX_BYTES = 1_024
        const val MAX_HITS = 3
        val HTTPS_PORTS = setOf(-1, 443)
        val TAG = Regex("""<[^<>]{0,256}>""")
        val SPACING = Regex("""[\p{C}\p{Z}<>]+""")
        val HIDDEN = Regex("""[\p{C}\p{Zl}\p{Zp}]""")
    }
}
