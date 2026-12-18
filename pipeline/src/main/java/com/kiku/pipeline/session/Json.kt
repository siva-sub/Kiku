package com.kiku.pipeline.session

/**
 * The smallest JSON that the session store needs, written here rather than pulled in as a dependency.
 *
 * The store writes one flat object per line: a session is append-only, and every record is a set of scalar
 * fields. That is deliberately not general JSON — no nesting, no floats in keys, no escapes beyond the
 * standard ones — because a session file is an audit trail for a crash, not an interchange format. If a
 * record ever needs nesting, the record design is wrong, not this file.
 */
internal object Json {

    /** Separator for a list of strings inside one flat field. Chosen because it cannot occur in transcript text. */
    private const val LIST_SEPARATOR = '\u001F'

    fun quote(value: String): String = buildString {
        append('"')
        for (c in value) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\u0000' -> append("\\u0000")
                else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
            }
        }
        append('"')
    }

    fun encodeFlat(fields: Map<String, Any?>): String = fields.entries.joinToString(",", "{", "}") { (key, value) ->
        quote(key) + ":" + when (value) {
            null -> "null"
            is String -> quote(value)
            is Boolean -> value.toString()
            is Int, is Long -> value.toString()
            is List<*> -> quote(value.joinToString(LIST_SEPARATOR.toString()) { it?.toString() ?: "" })
            else -> quote(value.toString())
        }
    }

    /**
     * Parses a flat object back. Returns null for a line that does not parse, which is how a half-written
     * trailing record from a crash is skipped instead of corrupting the whole session.
     */
    fun decodeFlat(line: String): Map<String, String?>? {
        val text = line.trim()
        if (!text.startsWith("{") || !text.endsWith("}")) return null
        val result = LinkedHashMap<String, String?>()
        var i = 1
        while (i < text.length - 1) {
            if (text[i] == ',') { i++; continue }
            if (text[i] != '"') return null
            val keyEnd = findKeyEnd(text, i + 1) ?: return null
            val key = unescape(text.substring(i + 1, keyEnd))
            val colon = text.indexOf(':', keyEnd)
            if (colon < 0) return null
            var p = colon + 1
            while (p < text.length && text[p] == ' ') p++
            val (value, next) = readValue(text, p) ?: return null
            result[key] = value
            i = next
        }
        return result
    }

    /** Splits a list field back into its parts; a single value yields a one-element list. */
    fun list(value: String?): List<String> =
        value?.takeIf { it.isNotEmpty() }?.split(LIST_SEPARATOR) ?: emptyList()

    private fun findKeyEnd(text: String, from: Int): Int? {
        var i = from
        while (i < text.length) {
            when (text[i]) {
                '\\' -> i += 2
                '"' -> return i
                else -> i++
            }
        }
        return null
    }

    private fun readValue(text: String, start: Int): Pair<String?, Int>? {
        if (start >= text.length) return null
        if (text.startsWith("null", start)) return null to start + 4
        if (text[start] != '"') {
            var end = start
            while (end < text.length && text[end] != ',' && text[end] != '}') end++
            return text.substring(start, end).trim() to end
        }
        var i = start + 1
        while (i < text.length) {
            when (text[i]) {
                '\\' -> i += 2
                '"' -> return unescape(text.substring(start + 1, i)) to i + 1
                else -> i++
            }
        }
        return null
    }

    private fun unescape(raw: String): String {
        if (!raw.contains('\\')) return raw
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c != '\\' || i == raw.length - 1) { out.append(c); i++; continue }
            when (val next = raw[i + 1]) {
                '"' -> { out.append('"'); i += 2 }
                '\\' -> { out.append('\\'); i += 2 }
                'n' -> { out.append('\n'); i += 2 }
                'r' -> { out.append('\r'); i += 2 }
                't' -> { out.append('\t'); i += 2 }
                'u' -> {
                    val hex = raw.substring(i + 2, minOf(i + 6, raw.length))
                    out.append(hex.toIntOrNull(16)?.toChar() ?: ' ')
                    i += 6
                }
                else -> { out.append(next); i += 2 }
            }
        }
        return out.toString()
    }
}
