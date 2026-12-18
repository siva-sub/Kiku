package com.kiku.pipeline.session

/** The flat YAML subset required by openoats/v1: scalars and string arrays, not arbitrary YAML execution. */
internal object MeetingYaml {
    fun quote(value: String): String = Json.quote(value)

    fun value(raw: String): String {
        val text = raw.trim()
        return when {
            text.startsWith('"') && text.endsWith('"') ->
                Json.decodeFlat("{\"v\":$text}")?.get("v") ?: text.removeSurrounding("\"")
            text.startsWith('\'') && text.endsWith('\'') -> text.removeSurrounding("'").replace("''", "'")
            else -> text
        }
    }

    fun array(raw: String): List<String> {
        val text = raw.trim().removePrefix("[").removeSuffix("]")
        if (text.isBlank()) return emptyList()
        val result = mutableListOf<String>()
        var quote: Char? = null
        var escaped = false
        var start = 0
        for (i in text.indices) {
            val c = text[i]
            when {
                escaped -> escaped = false
                c == '\\' && quote == '"' -> escaped = true
                quote != null && c == quote -> quote = null
                quote == null && (c == '"' || c == '\'') -> quote = c
                quote == null && c == ',' -> { result += value(text.substring(start, i)); start = i + 1 }
            }
        }
        result += value(text.substring(start))
        return result
    }

    fun fields(lines: List<String>): Pair<Map<String, String>, List<String>> {
        val fields = linkedMapOf<String, String>()
        val participants = mutableListOf<String>()
        var listKey: String? = null
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.startsWith("- ") && listKey != null) {
                if (listKey == "participants") participants += value(trimmed.removePrefix("- "))
                continue
            }
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val key = line.substring(0, colon).trim()
            val raw = line.substring(colon + 1).trim()
            listKey = key.takeIf { raw.isEmpty() }
            if (raw.isNotEmpty()) fields[key] = value(raw)
            if (key == "participants" && raw.startsWith('[')) participants += array(raw)
        }
        return fields to participants
    }
}
