package com.kiku.pipeline.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Fixed Voyage contracts, checked 2026-12-20 against https://docs.voyageai.com/reference/embeddings-api
 * and https://docs.voyageai.com/reference/reranker-api. No configurable host or returned text. */
internal enum class VoyageTask(path: String, val model: String) {
    INDEX("embeddings", "voyage-4-lite"),
    QUERY("embeddings", "voyage-4-lite"),
    RERANK("rerank", "rerank-2.5-lite");

    val endpoint = "https://api.voyageai.com/v1/$path"
    val descriptor = ProviderDescriptor(
        ProviderId("voyage-${name.lowercase()}"), "Voyage AI", Role.EMBEDDINGS, ProviderClass.NETWORK,
        Capabilities(), "Only the separately approved knowledge request goes to Voyage AI."
    )
}

/** The operation determines the permission, bytes and parser together, including for single-chunk batches. */
internal class VoyageWire<T> private constructor(
    val task: VoyageTask,
    private val count: Int,
    payload: JsonObject,
    private val parse: (List<Pair<Int, JsonObject>>) -> List<T>
) {
    val body: ByteArray = payload.apply { addProperty("model", task.model) }.toString().toByteArray()

    init {
        if (body.size > 128 * 1024) tooLarge()
    }

    /** Never propagate a parsing failure that could repeat a key, a passage or a provider message. */
    fun decode(raw: String, bytesOut: Long): ClientResult<List<T>> = runCatching {
        require(strictObject(raw))
        val root = JsonParser.parseString(raw).asJsonObject
        require(!root.has("error"))
        root["model"]?.let { require(it.asJsonPrimitive.isString && it.asString == task.model) }
        val items = root["data"].asJsonArray
        require(items.size() == count)
        val seen = mutableSetOf<Int>()
        val indexed = items.map { item ->
            val fields = item.asJsonObject
            val position = fields.number("index").toInt()
            require(position in 0 until count && seen.add(position))
            position to fields
        }
        ClientResult(parse(indexed), bytesOut)
    }.getOrElse { throw ProviderProtocolException("invalid Voyage response", bytesOut) }

    companion object {
        private const val DIMENSIONS = 512
        private const val QUERY_LIMIT = 1_024

        fun embedding(texts: List<String>, documents: Boolean): VoyageWire<FloatArray> {
            val task = if (documents) VoyageTask.INDEX else VoyageTask.QUERY
            val payload = JsonObject().apply {
                add("input", if (documents) inputs(texts, 16, 8_192) else inputs(texts, 1, QUERY_LIMIT))
                addProperty("input_type", if (documents) "document" else "query")
                addProperty("output_dimension", DIMENSIONS)
                addProperty("output_dtype", "float")
            }
            return VoyageWire(task, texts.size, payload) { items ->
                items.sortedBy { it.first }.map { vector(it.second) }
            }
        }

        fun rerank(query: String, documents: List<String>): VoyageWire<Int> {
            val payload = JsonObject().apply {
                addProperty("query", checked(query, QUERY_LIMIT))
                add("documents", inputs(documents, 12, 2_500))
                addProperty("top_k", documents.size)
                addProperty("return_documents", false)
            }
            return VoyageWire(VoyageTask.RERANK, documents.size, payload) { items ->
                items.map { (position, item) ->
                    val score = item.number("relevance_score").toDouble()
                    require(score in 0.0..1.0)
                    position to score
                }.sortedByDescending { it.second }.map { it.first }
            }
        }

        private fun inputs(texts: List<String>, limit: Int, length: Int): JsonArray {
            if (texts.isEmpty()) throw ProviderProtocolException("empty Voyage request")
            if (texts.size > limit) tooLarge()
            return JsonArray().apply { texts.forEach { add(checked(it, length)) } }
        }

        private fun checked(text: String, length: Int): String {
            if (text.length > length) tooLarge()
            if (text.isBlank()) throw ProviderProtocolException("blank Voyage input")
            return text
        }

        private fun tooLarge(): Nothing = throw ProviderProtocolException(
            "Voyage request too large", failureCode = ProviderFailureCode.INPUT_TOO_LARGE
        )

        private fun JsonObject.number(name: String): String = get(name).asJsonPrimitive.run {
            require(isNumber)
            asString
        }

        private fun vector(item: JsonObject): FloatArray {
            val values = item["embedding"].asJsonArray
            require(values.size() == DIMENSIONS)
            val result = FloatArray(DIMENSIONS) { index ->
                val value = values[index].asJsonPrimitive
                require(value.isNumber)
                value.asFloat.also { require(it.isFinite()) }
            }
            require(result.any { it != 0f })
            return result
        }
    }
}
