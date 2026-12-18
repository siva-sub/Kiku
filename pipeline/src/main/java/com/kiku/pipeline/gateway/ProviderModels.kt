package com.kiku.pipeline.gateway

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser

/** Only metadata advertised by the catalog. Unknown token limits are not estimates. */
data class ProviderModel(
    val id: String,
    val context: Int? = null,
    val output: Int? = null,
    val name: String = id,
    val efforts: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
    val input: Int? = null
)

sealed interface ModelList {
    data class Loaded(val models: List<ProviderModel>) : ModelList
    data object NeedsKey : ModelList
    data object CatalogDenied : ModelList
    data object Unavailable : ModelList
}

internal enum class TextCatalog(val endpoint: String) {
    DEEPSEEK("https://api.deepseek.com/v1"),
    MIMO("https://api.xiaomimimo.com/v1")
}

/** Settings discovery needs no meeting data, model selection, provider change or inference consent. */
internal class ProviderModels(
    private val gateway: ProviderGateway,
    private val client: OpenAiCompatibleClient,
    private val secrets: ProviderSecretStore
) {
    fun text(role: Role, endpoint: String, draftKey: String?): ModelList {
        if (role !in ProviderDescriptors.CHAT_ROLES) return ModelList.Unavailable
        val catalog = TextCatalog.entries.firstOrNull { it.endpoint == endpoint } ?: return ModelList.Unavailable
        val key = key(ProviderProfileKey(role, ProviderClass.NETWORK, endpoint), draftKey) ?: return ModelList.NeedsKey
        return try {
            TextModels.parse(client.textModels(catalog, key), key, catalog)
        } catch (_: ProviderFailureException) {
            ModelList.Unavailable
        } catch (_: JsonParseException) {
            ModelList.Unavailable
        }
    }

    fun speech(service: ProviderClass, draftKey: String?): ModelList {
        val endpoint = service.speechEndpoint ?: return ModelList.Unavailable
        val key = if (service == ProviderClass.DEEPGRAM) "" else
            key(ProviderProfileKey(Role.ASR, service, endpoint), draftKey) ?: return ModelList.NeedsKey
        return SpeechModelCatalog.load(service, key, client)
    }

    /** Snapshot the selected credential under the configuration lock, never hold it during HTTP. */
    private fun key(profile: ProviderProfileKey, draft: String?): String? {
        val key = draft ?: synchronized(gateway) {
            if (gateway.selected(profile.role).providerClass != profile.providerClass ||
                gateway.endpoint(profile.role) != profile.endpoint
            ) return null
            runCatching { secrets.get(profile) }.getOrNull()
        }
        return key?.takeIf { it.length in 1..4096 && it.all { char -> char in '!'..'~' } }
    }
}

/** Gson numeric conversions can silently truncate fractions or wrap oversized limits. */
internal fun JsonObject.tokenLimit(key: String): Int? = get(key)
    ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString?.toIntOrNull()?.takeIf { it > 0 }

private object TextModels {
    private val modelId = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
    private val displayName = Regex("""[^\p{C}\p{Zl}\p{Zp}]{1,128}""")
    private val nonText = Regex(
        "(^|[-._])(tts|asr|stt|speech|embed(ding)?s?|rerank(er)?|transcribe|moderation|imagegen|voiceclone)([-._]|$)",
        RegexOption.IGNORE_CASE
    )
    private val textTypes = setOf("chat", "text", "model", "llm", "text-generation", "chat-completions")

    fun parse(body: String, key: String, catalog: TextCatalog): ModelList {
        if (!strictObject(body)) return ModelList.Unavailable
        val root = JsonParser.parseString(body).asJsonObject
        if (root.has("error")) return ModelList.Unavailable
        val rows = root.get("data")?.takeIf { it.isJsonArray }?.asJsonArray ?: return ModelList.Unavailable
        val models = rows.mapNotNull { it.takeIf(JsonElement::isJsonObject)?.asJsonObject?.model(key, catalog) }
        return ModelList.Loaded(models.distinctBy { it.id })
    }

    private fun JsonObject.model(key: String, catalog: TextCatalog): ProviderModel? {
        val id = get("id")?.text()?.takeIf(modelId::matches) ?: return null
        if (key in id || nonText.containsMatchIn(id) || !supportsText()) return null
        val name = get("name")?.text()?.trim()?.takeIf { displayName.matches(it) && key !in it } ?: id
        val limits = child("limit")
        val context = tokenLimit("context_window") ?: tokenLimit("context_length")
            ?: tokenLimit("max_context_length") ?: limits?.tokenLimit("context")
        val output = tokenLimit("max_output_tokens") ?: tokenLimit("max_completion_tokens")
            ?: limits?.tokenLimit("output")
        val input = tokenLimit("max_input_tokens") ?: limits?.tokenLimit("input")
        val levels = if (catalog == TextCatalog.DEEPSEEK) {
            child("effort")?.strings("supported_levels").orEmpty().filter(DEEPSEEK_EFFORTS::contains).distinct()
        } else emptyList()
        return ProviderModel(id, context, output, name, levels, input = input)
    }

    /** Plain OpenAI rows have only an ID. Explicit modality restrictions still take precedence. */
    private fun JsonObject.supportsText(): Boolean {
        if (has("type") && get("type").text() !in textTypes) return false
        val modalities = child("modalities")
        if (has("modalities") && modalities == null) return false
        return listOf("input", "output").all { direction ->
            val field = "${direction}_modalities"
            (!has(field) || "text" in strings(field)) &&
                (modalities == null || "text" in modalities.strings(direction))
        }
    }

    private fun JsonObject.child(field: String): JsonObject? = get(field)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.strings(field: String): List<String> =
        get(field)?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { it.text() }.orEmpty()

    private fun JsonElement.text(): String? = takeIf { isJsonPrimitive && asJsonPrimitive.isString }?.asString
}
