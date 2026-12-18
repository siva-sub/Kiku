package com.kiku.pipeline.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser

/**
 * The meeting file's `x_kiku_egress` journal, merged with the gateway's recent in-memory window.
 *
 * The gateway ring is bounded, so the file is the durable record: [merge] keeps every previously written
 * entry, appends only entries whose [EgressRecord.eventId] has not been seen, and preserves write order.
 * Two calls at the same millisecond are distinct because identity is the event id, never the timestamp.
 *
 * A malformed existing journal is an error. Replacing it with a fresh array would silently destroy the only
 * evidence that an earlier egress happened, so the caller sees the bad value instead.
 */
object EgressAudit {

    fun merge(previous: String?, records: List<EgressRecord>): String {
        val merged = JsonArray()
        val seen = mutableSetOf<String>()
        stored(previous).forEach { entry ->
            val id = entry.eventId()
            if (id != null && !seen.add(id)) return@forEach
            merged.add(entry)
        }
        for (record in records) {
            if (record.eventId.isNotBlank() && !seen.add(record.eventId)) continue
            merged.add(encode(record))
        }
        return merged.toString()
    }

    private fun stored(previous: String?): List<JsonObject> {
        if (previous == null) return emptyList()
        val root = try {
            JsonParser.parseString(previous)
        } catch (error: JsonParseException) {
            throw IllegalArgumentException("x_kiku_egress is not valid JSON", error)
        }
        require(root.isJsonArray) { "x_kiku_egress must be a JSON array" }
        return root.asJsonArray.mapIndexed { index, element ->
            require(element.isJsonObject) { "x_kiku_egress entry $index is not an object" }
            element.asJsonObject.also { validate(it, index) }
        }
    }

    private fun validate(entry: JsonObject, index: Int) {
        val at = "x_kiku_egress entry $index"
        val role = entry.text("role", at)
        require(runCatching { Role.valueOf(role) }.isSuccess) { "$at names an unknown role: $role" }
        entry.nonBlankText("provider", at)
        entry.number("bytes", at)
        entry.number("durationMs", at)
        entry.boolean("consented", at)
        entry.number("atMs", at)
        entry.optionalText("eventId", at)
        entry.optionalText("endpoint", at)
    }

    private fun JsonObject.text(name: String, at: String): String {
        val element = requireNotNull(get(name)) { "$at is missing $name" }
        return entryText(element, "$at $name")
    }

    private fun JsonObject.nonBlankText(name: String, at: String): String {
        val value = text(name, at)
        require(value.isNotBlank()) { "$at $name is blank" }
        return value
    }

    private fun JsonObject.optionalText(name: String, at: String): String? =
        get(name)?.let { entryText(it, "$at $name").takeIf(String::isNotBlank) }

    private fun entryText(element: JsonElement, at: String): String {
        require(element.isJsonPrimitive && element.asJsonPrimitive.isString) { "$at must be a string" }
        return element.asString
    }

    private fun JsonObject.number(name: String, at: String): Long {
        val element = requireNotNull(get(name)) { "$at is missing $name" }
        require(element.isJsonPrimitive && element.asJsonPrimitive.isNumber) { "$at $name must be a number" }
        return element.asLong
    }

    private fun JsonObject.boolean(name: String, at: String): Boolean {
        val element = requireNotNull(get(name)) { "$at is missing $name" }
        require(element.isJsonPrimitive && element.asJsonPrimitive.isBoolean) { "$at $name must be a boolean" }
        return element.asBoolean
    }

    private fun JsonObject.eventId(): String? =
        get("eventId")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
            ?.asString?.takeIf(String::isNotBlank)

    private fun encode(record: EgressRecord): JsonObject = JsonObject().apply {
        addProperty("role", record.role.name)
        addProperty("provider", record.providerId.value)
        addProperty("bytes", record.bytesOut)
        addProperty("durationMs", record.durationMs)
        addProperty("consented", record.consentedThisSession)
        addProperty("atMs", record.atMs)
        if (record.eventId.isNotBlank()) addProperty("eventId", record.eventId)
        record.endpoint?.takeIf(String::isNotBlank)?.let { addProperty("endpoint", it) }
    }
}
