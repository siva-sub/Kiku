package com.kiku.app.ui.settings

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme
import com.kiku.pipeline.gateway.ModelTuning
import com.kiku.pipeline.gateway.OpenCodeModel
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderModel
import com.kiku.pipeline.gateway.SpeechProviders
import java.util.Locale

internal fun Int?.tokens(): String = if (this == null) "not listed" else "%,d".format(Locale.US, this)

internal fun limits(context: Int?, output: Int?, input: Int? = null): String = buildList {
    add("Context: ${context.tokens()}")
    if (input != null) add("Max input: ${input.tokens()}")
    add("Max output: ${output.tokens()}")
}.joinToString(" · ")

internal fun OpenCodeModel.features(): String = buildList {
    add(limits(context, output, input))
    add(if (endpoint.endsWith("/responses")) "Responses" else "Chat Completions")
    if (reasoningEfforts.isNotEmpty()) add("Reasoning: ${reasoningEfforts.joinToString()}")
    else if (reasoning != null) add(if (reasoning == true) "Supports reasoning" else "No reasoning")
    if (temperature == true) add("Adjustable temperature supported")
}.joinToString(" · ")

internal fun ProviderModel.features(draft: ProviderEditorState): String = when (draft.providerClass) {
    ProviderClass.DEEPGRAM -> {
        val codes = languages.map { it.substringBefore('-') }.distinct()
        val priority = listOf("en", "zh", "ms", "ta").filter { it in codes }
        val shown = (priority + (codes - priority.toSet())).take(10)
        val more = if (shown.size < codes.size) " and ${codes.size - shown.size} more" else ""
        "Live + files · Shared languages: ${shown.joinToString()}$more"
    }
    ProviderClass.ELEVENLABS -> draft.scribeModes()
    else -> buildList {
        add(tuning(draft.baseUrl()).summary())
        add("Chat Completions")
        if (efforts.isNotEmpty()) add("Reasoning: ${efforts.joinToString()}")
    }.joinToString(" · ")
}

internal fun ProviderEditorState.scribeModes(): String =
    "Files: ${SpeechProviders.ELEVENLABS_MODEL} · Live: " +
        SpeechProviders.liveModel(providerClass, model, diarize)

internal fun ProviderEditorState.catalogName() = when {
    providerClass == ProviderClass.DEEPGRAM -> "Deepgram"
    providerClass == ProviderClass.ELEVENLABS -> "ElevenLabs"
    providerClass != ProviderClass.NETWORK -> null
    baseUrl() == "https://api.deepseek.com/v1" -> "DeepSeek"
    baseUrl() == "https://api.xiaomimimo.com/v1" -> "Xiaomi MiMo"
    else -> null
}

@Composable
internal fun ModelDetail(text: String) {
    Text(text, color = KikuTheme.colors.inkMuted, fontSize = 13.sp, lineHeight = 18.sp)
}

// Xiaomi lists IDs only. Use exact documented names; never extrapolate to other providers or revisions.
private val xiaomi26 = setOf("mimo-v2.6-flash", "mimo-v2.6-pro", "mimo-v2.6-pro-ultraspeed")
private const val XIAOMI = "https://api.xiaomimimo.com/v1"

internal fun ProviderModel.tuning(endpoint: String): ModelTuning {
    val options = if (endpoint == XIAOMI && id in xiaomi26) listOf("enabled") else efforts
    return ModelTuning(endpoint, id, context, output, input, options)
}

private fun ModelTuning.isXiaomi26() = endpoint == XIAOMI && model in xiaomi26

internal fun ModelTuning.summary(): String = if (isXiaomi26() && context == null && output == null) {
    "Xiaomi specs: 1M context · 128K max output · Thinking on/off. Account limits not listed."
} else limits(context, output, input)
