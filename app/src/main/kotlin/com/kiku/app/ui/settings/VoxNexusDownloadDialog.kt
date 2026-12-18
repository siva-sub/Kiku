package com.kiku.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.pipeline.model.VoxNexusDownload

private const val HUB = "https://huggingface.co"

/** Only the explicit Download action hands a credential to the install job. Never save it across recreation. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VoxNexusDownloadDialog(onDismiss: () -> Unit, onInstall: (String) -> Unit) {
    // rememberTextFieldState uses saved instance state, which is inappropriate for this one-shot secret.
    val token = remember { TextFieldState() }
    val dismiss = { token.clearText(); onDismiss() }
    val valid = VoxNexusDownload.validToken(token.text)
    val colors = KikuTheme.colors
    AlertDialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("VoxNexus access") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Sign in to Hugging Face and accept the licence for each model.")
                AccessLink("English licence", "$HUB/voxnexusai/VoxNexus-ASR-en-24M-v1", "voxnexus-english")
                AccessLink("Chinese licence", "$HUB/voxnexusai/VoxNexus-ASR-zh-28M-v1", "voxnexus-chinese")
                Text("Commercial use requires registration with VoxNexus.")
                AccessLink(
                    "Register with VoxNexus", "https://voxnexus.ai/community-license/register", "voxnexus-register"
                )
                Text(
                    "Use a read-only token from the same account. Kiku sends it only to Hugging Face " +
                        "for this download and never saves it."
                )
                AccessLink("Create a read token", "$HUB/settings/tokens", "voxnexus-create-token")
                OutlinedSecureTextField(
                    state = token,
                    label = { Text("Hugging Face read token") },
                    textObfuscationMode = TextObfuscationMode.Hidden,
                    isError = token.text.isNotEmpty() && !valid,
                    modifier = Modifier.fillMaxWidth().testTag("voxnexus-token")
                )
                if (token.text.isNotEmpty() && !valid) Text("Enter a token starting with hf_", color = colors.error)
            }
        },
        confirmButton = {
            QuietPrimaryButton(
                "Download & use",
                onClick = {
                    val readToken = token.text.toString()
                    token.clearText()
                    onInstall(readToken)
                },
                modifier = Modifier.testTag("voxnexus-confirm"),
                enabled = valid
            )
        },
        dismissButton = { QuietSecondaryButton("Cancel", dismiss, Modifier.testTag("voxnexus-cancel")) },
        containerColor = colors.surfaceRaised,
        titleContentColor = colors.ink,
        textContentColor = colors.inkMuted
    )
}

@Composable
private fun AccessLink(label: String, url: String, tag: String) {
    val browser = LocalUriHandler.current
    var unavailable by remember { mutableStateOf(false) }
    QuietTextAction(label, onClick = {
        try {
            browser.openUri(url)
        } catch (_: IllegalArgumentException) {
            unavailable = true
        }
    }, modifier = Modifier.testTag(tag))
    if (unavailable) Text("No browser available. Visit $url")
}
