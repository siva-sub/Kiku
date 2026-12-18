package com.kiku.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.kiku.app.controller.ProviderSetting
import com.kiku.app.controller.textRoles
import com.kiku.pipeline.gateway.ModelTuning
import com.kiku.pipeline.gateway.OpenCodeModel
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderModel
import com.kiku.pipeline.gateway.speechEndpoint

/** No secret or provider writes. A different endpoint or editable model ID immediately hides stale bounds. */
internal class CatalogDraft(private val initial: ProviderSetting) {
    var tuning by mutableStateOf(initial.tuning)
    private var picked by mutableStateOf<Pair<String, ProviderModel>?>(null)

    fun active(draft: ProviderEditorState) = tuning?.takeIf {
        it.endpoint == draft.baseUrl() && it.model == draft.model.trim() &&
            draft.providerClass == ProviderClass.NETWORK && initial.role in textRoles
    }

    fun selectedSpeech(draft: ProviderEditorState) = picked?.takeIf {
        it.first == draft.providerClass.speechEndpoint && it.second.id == draft.model
    }?.second

    fun pick(draft: ProviderEditorState, model: ProviderModel) {
        picked = draft.baseUrl() to model
        if (initial.role in textRoles) update(draft, model.tuning(draft.baseUrl()))
    }

    fun openCode(draft: ProviderEditorState, model: OpenCodeModel) = update(draft,
        ModelTuning(model.endpoint, model.id, model.context, model.output, model.input, model.reasoningEfforts))

    private fun update(draft: ProviderEditorState, next: ModelTuning) {
        val previous = active(draft)?.takeIf { it.endpoint == next.endpoint && it.model == next.model }
        tuning = next.copy(budget = previous?.budget, effort = previous?.effort).sanitized()
    }
}
