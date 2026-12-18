package com.kiku.pipeline.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException

/** Freeze the path, payload and answer contract together when choosing the wire protocol. */
internal abstract class ChatWire(
    protected val model: String,
    protected val payload: ChatPayload,
    val path: String,
    private val inputField: String,
    private val outputField: String
) {
    protected abstract val strict: Boolean
    abstract fun encode(): ByteArray
    protected abstract fun JsonObject.answer(): String?

    fun decode(body: String, bytesOut: Long): ClientResult<ChatResult> {
        fun invalid(): Nothing = throw ProviderProtocolException("invalid or incomplete chat response", bytesOut)
        if (strict && !strictObject(body)) invalid()
        val root = runCatching { JsonParser.parseString(body).asJsonObject }.getOrElse { invalid() }
        val text = root.answer() ?: invalid()
        val usage = root.get("usage")?.takeUnless { it.isJsonNull }?.let {
            it.takeIf { element -> element.isJsonObject }?.asJsonObject ?: invalid()
        }
        fun tokens(field: String): Int {
            val count = usage?.get(field) ?: return 0
            return count.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString
                ?.toIntOrNull()?.takeIf { it >= 0 } ?: invalid()
        }
        val result = ChatResult(
            text, root.string("model") ?: model, tokens(inputField), tokens(outputField)
        )
        return ClientResult(result, bytesOut)
    }

    protected fun JsonObject.string(field: String): String? =
        get(field)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    protected fun JsonObject.hasNonAnswerFields(): Boolean = NON_ANSWER_FIELDS.any { get(it)?.isJsonNull == false }

    private companion object {
        val NON_ANSWER_FIELDS = listOf("tool_calls", "server_tool_calls", "function_call", "refusal")
    }
}

/**
 * Gson trees silently overwrite duplicate fields, even in strict mode. Check before materializing either
 * the API envelope or the cited notes. The notes parser still checks schema and evidence separately.
 */
internal fun strictObject(raw: String): Boolean = try {
    JsonReader(raw.reader()).use { reader ->
        reader.strictness = Strictness.STRICT
        reader.peek() == JsonToken.BEGIN_OBJECT && reader.uniqueFields(16) && reader.peek() == JsonToken.END_DOCUMENT
    }
} catch (_: IOException) {
    false
}

/** Provider contracts are shallow; bound recursion even for a malformed provider response. */
private fun JsonReader.uniqueFields(remainingDepth: Int): Boolean {
    if (remainingDepth == 0) return false
    when (peek()) {
        JsonToken.BEGIN_OBJECT -> {
            beginObject()
            val fields = mutableSetOf<String>()
            while (hasNext()) {
                if (!fields.add(nextName()) || !uniqueFields(remainingDepth - 1)) return false
            }
            endObject()
        }
        JsonToken.BEGIN_ARRAY -> {
            beginArray()
            while (hasNext()) if (!uniqueFields(remainingDepth - 1)) return false
            endArray()
        }
        else -> skipValue()
    }
    return true
}
