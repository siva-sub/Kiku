package com.kiku.app.controller

/**
 * The small JSON writer for the `x_kiku_*` metadata Kiku owns (ADR-0007/0027).
 *
 * It exists instead of `org.json` because the metadata helpers are unit-tested on the JVM, where the Android
 * `org.json` stub throws. Values passed to [obj] are already encoded JSON; use [string], [number] and [bool]
 * to build them, so a transcript line can never be interpolated unescaped.
 */
internal object JsonText {

    fun string(value: String): String = buildString {
        append('"')
        for (char in value) {
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (char < ' ') append("\\u%04x".format(char.code)) else append(char)
            }
        }
        append('"')
    }

    fun nullable(value: String?): String = value?.let(::string) ?: "null"

    fun number(value: Long): String = value.toString()

    fun number(value: Double): String = if (value.isFinite()) value.toString() else "null"

    fun bool(value: Boolean): String = value.toString()

    fun obj(fields: List<Pair<String, String>>): String =
        fields.joinToString(",", "{", "}") { (name, encoded) -> "${string(name)}:$encoded" }

    fun array(values: List<String>): String = values.joinToString(",", "[", "]")
}
