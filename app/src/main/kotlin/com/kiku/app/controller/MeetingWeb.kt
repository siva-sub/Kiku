package com.kiku.app.controller

import com.kiku.core.Evidence
import com.kiku.pipeline.gateway.SearchHit
import com.kiku.pipeline.query.Retriever

/** Do not turn the conversation window or arbitrary meeting requests into search terms. */
internal fun publicSearchTerms(raw: String): String? {
    if (raw.length > 220 || raw.any(Char::isISOControl)) return null
    val line = raw.trim().trimEnd('?', '.', '？', '。').trim()
    val payload = when {
        lookup.containsMatchIn(line) -> line.replaceFirst(lookup, "").trim()
        currentQuestion.containsMatchIn(line) -> line
        else -> return null
    }
    return payload.takeIf {
        it.length in 3..160 && it.any(Char::isLetter) && permitted.matches(it) && !sensitive.containsMatchIn(it)
    }
}

private val lookup = Regex(
    """^(?:(?:please )?(?:search (?:the )?web for |look up )|web: *|(?:上网查一下|搜索一下|网上搜索))""",
    RegexOption.IGNORE_CASE
)
private val currentQuestion = Regex(
    """^(?:(?:what|which) (?:is|are) (?:the )?(?:latest|current) |目前最新|现在最新)""", RegexOption.IGNORE_CASE
)
private val permitted = Regex("""[\p{L}\p{N}\p{M} +'’-]+""")
private val sensitive = Regex(
    """\d{5}|\b(?:my|our|we|me|client|internal|confidential|private|""" +
        """secret|password|token|key|sk|account|customer)\b""" +
        "|我[们的]|客户|内部|账号|密码|密钥|机密", RegexOption.IGNORE_CASE
)

/** Merge external excerpts only into this retrieval. Never index them or fetch their URLs. */
internal class WebEvidence(
    private val local: Retriever, private val search: suspend (String) -> List<SearchHit>
) : Retriever {
    override suspend fun retrieve(query: String, limit: Int, minScore: Double): List<Evidence> {
        if (limit <= 0) return emptyList()
        val base = local.retrieve(query, limit, minScore)
        val terms = publicSearchTerms(query) ?: return base
        val results = search(terms).take(minOf(2, if (base.isEmpty()) limit else limit - 1))
        val web = results.mapIndexed { i, hit ->
            val title = hit.title.take(96)
            Evidence(hit.url, "Web: $title", "External excerpt: $title — ${hit.summary.take(320)}",
                1.0 / (i + 1), "web-${i + 1}")
        }
        return (web.take(1) + base.take(1) + web.drop(1) + base.drop(1)).take(limit)
    }
}
