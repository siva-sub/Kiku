package com.kiku.pipeline.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser

/** Token limits and capabilities are advertised by the catalog, not settings applied to a request. */
data class OpenCodeModel(
    val id: String,
    val name: String,
    val endpoint: String,
    val go: Boolean,
    val free: Boolean,
    val training: Boolean?,
    val limitedRegions: Boolean,
    val context: Int? = null,
    val output: Int? = null,
    val reasoning: Boolean? = null,
    val input: Int? = null,
    val reasoningEfforts: List<String> = emptyList(),
    val temperature: Boolean? = null
)

object OpenCodeCatalog {
    private val client = OpenAiCompatibleClient(
        connectTimeoutMs = 5_000, readTimeoutMs = 10_000, maxResponseBytes = 512 * 1024
    )
    private val modelId = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
    private val displayName = Regex("""[^\p{C}\p{Zl}\p{Zp}]{1,128}""")

    /** Blocking, anonymous public lookup for the settings worker. No suggestions on failure. */
    fun load(go: Boolean): List<OpenCodeModel> = load(go, client::openCodeCatalog)

    internal fun load(go: Boolean, fetch: (Boolean) -> String): List<OpenCodeModel> = try {
        parse(fetch(go), OpenCodeFamily.forPlan(go))
    } catch (_: ProviderFailureException) {
        emptyList()
    } catch (_: JsonParseException) {
        emptyList()
    }

    private fun parse(body: String, family: OpenCodeFamily): List<OpenCodeModel> {
        // A duplicate price or base_url must not silently override an earlier field.
        if (!strictObject(body)) return emptyList()
        val root = JsonParser.parseString(body).asJsonObject
        if (root.has("error")) return emptyList()
        val rows = root.get("data")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        return rows.mapNotNull { it.takeIf { row -> row.isJsonObject }?.asJsonObject?.model(family) }
    }

    private fun JsonObject.model(family: OpenCodeFamily): OpenCodeModel? {
        if (string("type") != "chat") return null
        val id = string("id")?.takeIf(modelId::matches) ?: return null
        val name = string("name")?.trim()?.takeIf(displayName::matches) ?: id
        val endpoint = endpoint(family) ?: return null
        val go = family == OpenCodeFamily.GO
        val text = child("cost")?.child("text")
        val free = text?.zeroPrice("input") == true && text.zeroPrice("output")
        if (!go && !free) return null
        val plan = if (go) child("go") else null
        val limit = child("limit")
        val capabilities = child("capabilities")
        val reasoning = capabilities?.child("reasoning")
        return OpenCodeModel(
            id, name, endpoint, go, free,
            training = plan?.flag("training"),
            limitedRegions = plan?.flag("limited_regions") == true,
            context = limit?.tokenLimit("context"),
            output = limit?.tokenLimit("output"),
            reasoning = reasoning?.flag("supported"),
            input = limit?.tokenLimit("input"),
            reasoningEfforts = reasoning?.efforts().orEmpty(),
            temperature = capabilities?.flag("temperature")
        )
    }

    private fun JsonObject.efforts(): List<String> {
        if (flag("supported") != true) return emptyList()
        val levels = get("effort")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        return levels.asSequence().filter { it.isJsonPrimitive && it.asJsonPrimitive.isString }
            .map { it.asString }.filter(GO_EFFORTS::contains).distinct().toList()
    }

    /** Metadata can select a protocol, never supply the destination for a future authenticated request. */
    private fun JsonObject.endpoint(family: OpenCodeFamily): String? {
        val api = child("api") ?: return null
        if (api.size() == 0 || !api.keySet().all { api.pinned(it, family) }) return null

        // Go translates text models to Chat Completions: https://opencode.ai/docs/console/harnesses/#base-urls
        val translated = !api.has("responses") && !api.has("chat-completions")
        if ((translated || has("modalities")) && !supportsText()) return null
        return if (api.has("responses")) family.responses else family.chatBase
    }

    private fun JsonObject.pinned(protocol: String, family: OpenCodeFamily): Boolean {
        val base = child(protocol)?.string("base_url") ?: return false
        return when (protocol) {
            "chat-completions", "responses" -> base == family.chatBase
            "messages" -> family == OpenCodeFamily.GO && base == "https://opencode.ai/inference/go/anthropic/v1"
            "generate-content", "interactions" ->
                family == OpenCodeFamily.GO && base == "https://opencode.ai/inference/go/google/v1beta"
            else -> false
        }
    }

    private fun JsonObject.supportsText(): Boolean {
        val modalities = child("modalities") ?: return false
        return listOf("input", "output").all { direction ->
            modalities.get(direction)?.takeIf { it.isJsonArray }?.asJsonArray?.any {
                it.isJsonPrimitive && it.asJsonPrimitive.isString && it.asString == "text"
            } == true
        }
    }

    // A positive price must not underflow to floating-point zero.
    private fun JsonObject.zeroPrice(direction: String): Boolean = child(direction)?.get("price")
        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString?.toBigDecimalOrNull()?.signum() == 0

    private fun JsonObject.child(key: String): JsonObject? = get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.string(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.flag(key: String): Boolean? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
}
