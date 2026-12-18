package com.kiku.app.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietTextField
import com.kiku.app.ui.components.QuietToggleRow
import com.kiku.app.ui.speechModelLabel
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.SpeechProviders
import com.kiku.pipeline.gateway.speechEndpoint
import com.kiku.pipeline.gateway.supportsModel
import com.kiku.pipeline.gateway.validSpeechKey

/** Speech endpoints are fixed. Only the Deepgram model can be edited. */
@Composable
internal fun SpeechProviderFields(draft: ProviderEditorState, onChange: (ProviderEditorState) -> Unit) {
    val colors = KikuTheme.colors
    val service = draft.providerClass
    val deepgram = service == ProviderClass.DEEPGRAM
    Text("Service endpoint", color = colors.ink, fontSize = 14.sp)
    Spacer(Modifier.height(4.dp))
    Text(draft.endpoint, color = colors.inkMuted, fontSize = 13.sp, modifier = Modifier.testTag("provider-endpoint"))
    Spacer(Modifier.height(12.dp))
    if (deepgram) {
        QuietTextField(
            value = draft.model, onValueChange = { onChange(draft.copy(model = it)) },
            label = "Model ID for live meetings and files", placeholder = SpeechProviders.DEEPGRAM_MODEL,
            modifier = Modifier.testTag("provider-model")
        )
    } else {
        Text(speechModelLabel(service, draft.model, draft.diarize),
            color = colors.ink, fontSize = 14.sp, modifier = Modifier.testTag("provider-model"))
    }
    Spacer(Modifier.height(12.dp))
    QuietToggleRow(
        label = "Speaker labels (diarization)",
        detail = "Request anonymous labels for live meetings and files. Labels may arrive later than the words " +
            "or restart between file chunks.",
        checked = draft.diarize, onCheckedChange = { onChange(draft.copy(diarize = it)) },
        modifier = Modifier.testTag("provider-${service.name.lowercase()}-diarize")
    )
    Spacer(Modifier.height(8.dp))
    Text("Live text can change as you speak. Transcript timestamps are approximate.",
        color = colors.inkMuted, fontSize = 13.sp)
}

/** Let the reader fix a malformed draft before Save closes the sheet. A missing key may be added later. */
internal fun ProviderEditorState.speechFieldError(): String? = when {
    providerClass.speechEndpoint == null -> null
    model.isNotBlank() && !providerClass.supportsModel(model.trim()) ->
        "Enter a valid model ID for this provider."
    key.isNotBlank() && !key.trim().validSpeechKey() -> "Check the API key for spaces or invalid characters."
    else -> null
}
