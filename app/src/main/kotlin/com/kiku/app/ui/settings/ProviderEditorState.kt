package com.kiku.app.ui.settings

import com.kiku.app.controller.ProviderSetting
import com.kiku.app.controller.textRoles
import com.kiku.pipeline.gateway.OpenCodeModel
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.SpeechProviders
import com.kiku.pipeline.gateway.speechEndpoint

/** Switching a task's route restores that class's profile, not the fields belonging to another server. */
data class ProviderEditorState(
    val providerClass: ProviderClass,
    val endpoint: String = "",
    val model: String = "",
    val allowInsecureLocal: Boolean = false,
    val diarize: Boolean = false,
    val key: String = "",
    val removeKey: Boolean = false
) {
    override fun toString(): String = "ProviderEditorState($providerClass, redacted)"

    fun changeEndpoint(value: String): ProviderEditorState =
        copy(endpoint = value, key = "", removeKey = false, allowInsecureLocal = false)

    fun deepSeek(): ProviderEditorState =
        ProviderEditorState(ProviderClass.NETWORK, "https://api.deepseek.com/v1", "deepseek-flash")

    fun mimo(): ProviderEditorState =
        ProviderEditorState(ProviderClass.NETWORK, "https://api.xiaomimimo.com/v1", "mimo-v2.6-flash")

    fun openCode(selected: OpenCodeModel): ProviderEditorState =
        ProviderEditorState(ProviderClass.NETWORK, selected.endpoint, selected.id)

    /** Chat Completions accepts a base URL; keep /responses because it selects a different protocol. */
    fun baseUrl(): String = endpoint.trim().trimEnd('/').removeSuffix("/chat/completions")

    fun setting(original: ProviderSetting): ProviderSetting {
        val url = when {
            !providerClass.mayEgress -> ""
            original.role in textRoles -> baseUrl()
            else -> endpoint.trim()
        }
        return original.copy(
            providerClass = providerClass,
            endpoint = url,
            model = if (providerClass.mayEgress) model.trim() else "",
            hasKey = original.hasKey && providerClass == original.providerClass &&
                url.trimEnd('/') == original.endpoint.trim().trimEnd('/'),
            allowInsecureLocal = providerClass == ProviderClass.LOCAL_SERVER && allowInsecureLocal,
            diarize = providerClass.speechEndpoint != null && diarize
        )
    }

    fun keyChange(): String? = if (removeKey) "" else key.trim().takeIf { it.isNotEmpty() }
}

fun providerEditorState(
    setting: ProviderSetting,
    selected: ProviderClass = setting.providerClass
): ProviderEditorState {
    if (!selected.mayEgress) return ProviderEditorState(selected)
    val draft = if (selected == setting.providerClass) {
        ProviderEditorState(selected, setting.endpoint, setting.model, setting.allowInsecureLocal, setting.diarize)
    } else {
        val saved = setting.configuration?.savedProfiles?.get(selected)
        ProviderEditorState(
            selected, saved?.endpoint.orEmpty(), saved?.model.orEmpty(),
            allowInsecureLocal = saved?.allowInsecureLocal ?: false,
            diarize = saved?.diarize ?: false
        )
    }
    val fixed = selected.speechEndpoint ?: return draft
    // Legacy Deepgram profiles could point at a proxy. Never carry its settings to the direct API.
    val matching = draft.takeIf { it.endpoint.trim().trimEnd('/') == fixed }
    val model = if (selected == ProviderClass.ELEVENLABS) SpeechProviders.ELEVENLABS_MODEL
        else matching?.model.orEmpty().ifBlank { SpeechProviders.DEEPGRAM_MODEL }
    return ProviderEditorState(selected, fixed, model, diarize = matching?.diarize == true)
}
