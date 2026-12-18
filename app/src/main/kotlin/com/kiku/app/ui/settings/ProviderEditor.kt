package com.kiku.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role as SemanticRole
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.ProviderSetting
import com.kiku.app.controller.textRoles
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietRadioOption
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSheet
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.components.QuietTextField
import com.kiku.app.ui.providerClassCaution
import com.kiku.app.ui.providerClassLabel
import com.kiku.app.ui.roleLabel
import com.kiku.pipeline.gateway.EndpointPolicy
import com.kiku.pipeline.gateway.EndpointValidation
import com.kiku.pipeline.gateway.ModelList
import com.kiku.pipeline.gateway.OpenCodeCatalog
import com.kiku.pipeline.gateway.OpenCodeModel
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderClassPolicy
import com.kiku.pipeline.gateway.ProviderModel
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.speechEndpoint

/** A draft is not a routing change: the gateway validates and commits it only on Save. */
@Composable
fun ProviderEditor(
    setting: ProviderSetting,
    onSave: (ProviderSetting, String?) -> Unit,
    onDismiss: () -> Unit,
    loadOpenCode: (Boolean) -> List<OpenCodeModel> = OpenCodeCatalog::load,
    loadModels: (ProviderSetting, String?) -> ModelList = { _, _ -> ModelList.Unavailable }
) {
    val colors = KikuTheme.colors
    var draft by remember(setting) { mutableStateOf(providerEditorState(setting)) }
    var browsing by remember(setting) { mutableStateOf(false) }
    var listVisible by remember(setting) { mutableStateOf(false) }
    val catalog = remember(setting) { CatalogDraft(setting) }
    val active = catalog.active(draft)
    if (listVisible) {
        ModelBrowser(draft, setting, loadModels, select = {
            catalog.pick(draft, it)
            draft = draft.copy(model = it.id)
            listVisible = false
        }, back = { listVisible = false })
        return
    }
    if (browsing) {
        OpenCodeBrowser(loadOpenCode, onSelect = {
            catalog.openCode(draft, it)
            draft = draft.openCode(it)
            browsing = false
        }, onDismiss = { browsing = false })
        return
    }
    val updated = draft.setting(setting).copy(tuning = active)
    val endpoint = updated.endpoint
    val error = draft.providerError(endpoint)
    QuietSheet(
        title = "Configure ${roleLabel(setting.role)}", onDismiss = onDismiss,
        expanded = true, onExpandedChange = {}, modifier = Modifier.testTag("provider-editor"),
        footer = {
            QuietPrimaryButton(
                "Save provider", { onSave(updated, draft.keyChange()) },
                enabled = error == null, modifier = Modifier.fillMaxWidth().testTag("provider-save")
            )
        }
    ) {
        active?.let { ModelControls(it) { next -> catalog.tuning = next } }
        Column(Modifier.selectableGroup()) {
            ProviderClassPolicy.supportedClasses(setting.role).forEach { option ->
                QuietRadioOption(
                    label = providerClassLabel(option), selected = draft.providerClass == option,
                    onSelect = { if (draft.providerClass != option) draft = providerEditorState(setting, option) },
                    modifier = Modifier.testTag("provider-class-${option.name}")
                )
            }
        }
        ProviderDisclosure(setting.role, draft, onBrowse = { browsing = true }) { draft = it }
        ProviderServerFields(draft) { draft = it }
        key(setting.role, draft.providerClass, endpoint) {
            ProviderKeyFields(draft, updated.hasKey) { draft = it }
        }
        if (setting.role in textRoles || draft.providerClass.speechEndpoint != null) {
            draft.catalogName()?.let { name ->
                CatalogAction(name, draft, catalog.selectedSpeech(draft)) { listVisible = true }
            }
        }
        if (error != null) {
            Text(error, color = colors.error, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

private fun ProviderEditorState.providerError(url: String): String? {
    if (!providerClass.mayEgress) return null
    if (url.isBlank()) return "Enter a base URL to save."
    val invalid = EndpointPolicy.validate(url, providerClass, allowInsecureLocal) as? EndpointValidation.Invalid
    return invalid?.reason ?: speechFieldError() ?: "Enter a model ID to save.".takeIf { model.isBlank() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderDisclosure(
    role: Role, draft: ProviderEditorState, onBrowse: () -> Unit, onChange: (ProviderEditorState) -> Unit
) {
    val notice = when {
        draft.providerClass == ProviderClass.NETWORK -> when (role) {
            Role.SUGGESTIONS ->
                "With your permission each meeting, live prompts and Ask send recent text and relevant knowledge " +
                    "excerpts to this provider. No audio."
            Role.NOTES ->
                "Approve each meeting to generate notes, a title and tags from transcript text. " +
                    "Audio and personal notes stay private."
            Role.CHAT ->
                "You’ll approve sharing your question, recent chat and excerpts from the selected meetings."
            Role.ASR -> "This provider receives audio. Kiku asks for your permission before each meeting."
            Role.EMBEDDINGS -> providerClassCaution(draft.providerClass)
        }
        draft.providerClass == ProviderClass.LOCAL_SERVER && role == Role.ASR ->
            "Your private server receives speech audio. HTTP is unencrypted and requires a separate opt-in."
        else -> providerClassCaution(draft.providerClass)
    }
    if (notice != null) Text(notice, color = KikuTheme.colors.warn, fontSize = 13.sp,
        modifier = Modifier.padding(top = 8.dp))
    if (draft.providerClass == ProviderClass.NETWORK && role in textRoles) {
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            QuietTextAction("Use DeepSeek settings", { onChange(draft.deepSeek()) },
                modifier = Modifier.testTag("provider-deepseek"))
            QuietTextAction("Use Xiaomi MiMo 2.6 Flash", { onChange(draft.mimo()) },
                modifier = Modifier.testTag("provider-mimo"))
            QuietTextAction("Browse OpenCode models", onBrowse, modifier = Modifier.testTag("provider-opencode"))
        }
    }
}

@Composable
private fun ProviderServerFields(draft: ProviderEditorState, onChange: (ProviderEditorState) -> Unit) {
    val colors = KikuTheme.colors
    if (!draft.providerClass.mayEgress) return
    Spacer(Modifier.height(12.dp))
    if (draft.providerClass.speechEndpoint != null) {
        SpeechProviderFields(draft, onChange)
        return
    }
    val local = draft.providerClass == ProviderClass.LOCAL_SERVER
    QuietTextField(
        value = draft.endpoint, onValueChange = { onChange(draft.changeEndpoint(it)) },
        label = "OpenAI-compatible base URL", modifier = Modifier.testTag("provider-endpoint"),
        placeholder = if (local) "http://192.168.1.20:8080/v1" else "https://api.openai.com/v1"
    )
    Text(
        if (local) "Use a numeric private IP (127.0.0.1 for reverse forwarding). Hostnames are not supported."
        else "Use the HTTPS base URL your provider lists, including /v1 if needed.",
        color = colors.inkMuted, fontSize = 13.sp, lineHeight = 18.sp,
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("provider-endpoint-hint")
    )
    Spacer(Modifier.height(12.dp))
    QuietTextField(
        value = draft.model, onValueChange = { onChange(draft.copy(model = it)) }, label = "Model id",
        placeholder = "Exact model id exposed by the server", modifier = Modifier.testTag("provider-model")
    )
    if (local && draft.endpoint.startsWith("http://", true)) {
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                value = draft.allowInsecureLocal, role = SemanticRole.Checkbox,
                onValueChange = { onChange(draft.copy(allowInsecureLocal = it)) }
            ).testTag("provider-private-http").padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(draft.allowInsecureLocal, onCheckedChange = null)
            Text("Allow unencrypted HTTP to this private-IP endpoint", color = colors.ink, fontSize = 13.sp)
        }
        Text("Requests can be read by this network. Changing the endpoint requires approval again.",
            color = colors.warn, fontSize = 12.sp)
    }
}

@Composable
private fun ProviderKeyFields(
    draft: ProviderEditorState,
    savedKeyApplies: Boolean,
    onChange: (ProviderEditorState) -> Unit
) {
    val colors = KikuTheme.colors
    if (draft.providerClass.requiresKey) {
        val focus = LocalFocusManager.current
        Spacer(Modifier.height(12.dp))
        QuietTextField(
            value = draft.key, onValueChange = { onChange(draft.copy(key = it, removeKey = false)) },
            label = if (savedKeyApplies) "Replace API key (optional)" else "API key",
            imeAction = ImeAction.Done, keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.testTag("provider-key")
        )
        Text("Keys are encrypted. Leave blank to keep a saved key for this task, provider and URL only.",
            color = colors.inkMuted, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 6.dp))
        if (savedKeyApplies) QuietSecondaryButton(
            if (draft.removeKey) "Key will be removed on Save" else "Remove stored key on Save",
            { onChange(draft.copy(removeKey = !draft.removeKey, key = "")) },
            modifier = Modifier.padding(top = 12.dp).fillMaxWidth()
        )
    }
}
