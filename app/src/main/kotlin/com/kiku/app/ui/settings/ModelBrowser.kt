package com.kiku.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kiku.app.controller.ProviderSetting
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSheet
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.components.QuietTextField
import com.kiku.pipeline.gateway.ModelList
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The provider and credential are frozen at the explicit tap, not when Settings is opened. */
@Composable
internal fun ModelBrowser(
    draft: ProviderEditorState,
    setting: ProviderSetting,
    load: (ProviderSetting, String?) -> ModelList,
    select: (ProviderModel) -> Unit,
    back: () -> Unit
) {
    var attempt by remember { mutableIntStateOf(0) }
    var result by remember(attempt) { mutableStateOf<ModelList?>(null) }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(attempt) {
        result = withContext(Dispatchers.IO) {
            try {
                load(draft.setting(setting), draft.keyChange())
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                ModelList.Unavailable
            }
        }
    }
    QuietSheet(title = "${draft.catalogName()} models", onDismiss = back, expanded = true, footer = {
        QuietSecondaryButton("Back to settings", back, Modifier.fillMaxWidth().testTag("catalog-back"))
    }) {
        val current = result
        ModelDetail(draft.explanation())
        if (current != null && current !is ModelList.NeedsKey) {
            QuietTextAction("Refresh list", { attempt++ }, Modifier.testTag("catalog-refresh"))
        }
        when (current) {
            null -> Text("Loading models…", color = KikuTheme.colors.inkMuted)
            ModelList.NeedsKey -> Text("Enter the API key in settings, then open this list again.",
                color = KikuTheme.colors.warn, modifier = Modifier.testTag("catalog-needs-key"))
            ModelList.CatalogDenied -> Text("ElevenLabs denied access to the model list. " +
                "Transcription may still work. Check your key and its model-list permission, or go back " +
                "and save the Scribe settings. No audio was sent.", color = KikuTheme.colors.warn,
                modifier = Modifier.testTag("catalog-denied"))
            ModelList.Unavailable -> Text("Couldn’t load models. Check the key and connection. " +
                "Your settings haven’t changed.", color = KikuTheme.colors.warn)
            is ModelList.Loaded -> if (current.models.isEmpty()) {
                Text("No compatible models were listed. Your current model is unchanged.",
                    color = KikuTheme.colors.inkMuted, modifier = Modifier.testTag("catalog-empty"))
            } else {
                QuietTextField(query, { query = it }, "Search models", modifier = Modifier.testTag("catalog-search"))
                val matches = current.models.filter { it.matchesQuery(query.trim()) }
                if (matches.isEmpty()) ModelDetail("No matching models.")
                matches.forEach { model -> ModelChoice(model, draft) { select(model) } }
            }
        }
    }
}

private fun ProviderModel.matchesQuery(query: String): Boolean =
    name.contains(query, true) || id.contains(query, true) || languages.any { it.equals(query, true) }

@Composable
private fun ModelChoice(model: ProviderModel, draft: ProviderEditorState, choose: () -> Unit) {
    SettingsCard(modifier = Modifier.padding(top = 12.dp).semantics(mergeDescendants = true) { }
        .testTag("select-${model.id}"), onClick = choose) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(model.name, color = KikuTheme.colors.ink, style = MaterialTheme.typography.titleMedium)
            if (model.id != model.name) ModelDetail(model.id)
            ModelDetail(model.features(draft))
            Text(if (model.id == draft.model) "Selected" else "Use this model", color = KikuTheme.colors.info,
                style = MaterialTheme.typography.labelLarge)
        }
    }
}

private fun ProviderEditorState.explanation(): String = when (providerClass) {
    ProviderClass.DEEPGRAM -> "Search by model or language code (en, zh, ms, ta). Only models listed for " +
        "both live and file audio are shown. Live audio is mono, 16 kHz. Access depends on your plan."
    ProviderClass.ELEVENLABS -> "${scribeModes()}. Speaker labels switch live transcription to Scribe v3 Live. " +
        "ElevenLabs may list voices but omit Scribe. Voice generation models are excluded."
    else -> "Provider limits are in tokens. Context includes input and output. Kiku sends text only and " +
        "can use a smaller response budget. Choose a model, then save the provider."
}

@Composable
internal fun CatalogAction(name: String, draft: ProviderEditorState, current: ProviderModel?, browse: () -> Unit) {
    val disclosure = if (draft.providerClass == ProviderClass.DEEPGRAM) "Public list. No API key or audio sent."
        else "Checks the list with your API key only. No meeting data is sent."
    QuietSecondaryButton("Browse $name models", browse,
        Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("provider-models"))
    ModelDetail(disclosure)
    if (current != null) ModelDetail(current.features(draft))
}
