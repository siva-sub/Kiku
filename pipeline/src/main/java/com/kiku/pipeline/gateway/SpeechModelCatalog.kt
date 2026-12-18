package com.kiku.pipeline.gateway

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Kiku needs a file model plus a live route. Voice synthesis and socket-only model IDs do not qualify. */
internal object SpeechModelCatalog {
    private val language = Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8}){0,2}")

    fun load(service: ProviderClass, key: String, client: OpenAiCompatibleClient): ModelList = try {
        parse(service, client.speechModels(service, key))
    } catch (failure: ProviderFailureException) {
        if (service == ProviderClass.ELEVENLABS && failure.failureCode == ProviderFailureCode.HTTP_UNAUTHORIZED) {
            ModelList.CatalogDenied
        } else ModelList.Unavailable
    }

    fun parse(service: ProviderClass, body: String): ModelList {
        val json = if (service == ProviderClass.ELEVENLABS) "{\"items\":$body}" else body
        if (!strictObject(json)) return ModelList.Unavailable
        val root = JsonParser.parseString(json).asJsonObject
        val rows = when (service) {
            ProviderClass.DEEPGRAM -> root.get("stt")?.takeUnless {
                root.has("error") || root.has("err_code") || root.has("detail")
            }
            ProviderClass.ELEVENLABS -> root.get("items")?.takeIf { root.size() == 1 }
            else -> null
        }?.takeIf { it.isJsonArray }?.asJsonArray ?: return ModelList.Unavailable
        val objects = rows.mapNotNull { it.takeIf(JsonElement::isJsonObject)?.asJsonObject }
        val models = if (service == ProviderClass.DEEPGRAM) deepgram(objects) else {
            objects.mapNotNull { it["model_id"]?.text()?.takeIf(service::supportsModel) }
                .distinct().map { ProviderModel(it) }
        }
        return ModelList.Loaded(models)
    }

    /** Different versions of a single canonical id can advertise separate file and stream languages. */
    private fun deepgram(rows: List<JsonObject>): List<ProviderModel> = rows.groupBy {
        it["canonical_name"]?.text()?.takeIf(ProviderClass.DEEPGRAM::supportsModel)
    }.mapNotNull { (id, variants) ->
        if (id == null || id.startsWith("whisper-") || id.startsWith("flux-")) return@mapNotNull null
        val shared = variants.languages("streaming").intersect(variants.languages("batch"))
        if (shared.isEmpty()) null else ProviderModel(id, languages = shared.sorted())
    }.sortedByDescending { it.id == "nova-3-general" }

    private fun List<JsonObject>.languages(mode: String): Set<String> = asSequence()
        .filter { it[mode]?.takeIf(JsonElement::isJsonPrimitive)?.asJsonPrimitive?.let { flag ->
            flag.isBoolean && flag.asBoolean
        } == true }
        .flatMap { it["languages"]?.takeIf(JsonElement::isJsonArray)?.asJsonArray?.asSequence().orEmpty() }
        .mapNotNull { it.text()?.takeIf(language::matches) }.toSet()

    private fun JsonElement.text() = takeIf { isJsonPrimitive && asJsonPrimitive.isString }?.asString
}
