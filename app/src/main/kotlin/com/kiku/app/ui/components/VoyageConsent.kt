package com.kiku.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.kiku.app.ui.KikuTheme

private const val EMBEDDINGS = "api.voyageai.com/v1/embeddings (voyage-4-lite)"
private const val RERANK = "api.voyageai.com/v1/rerank (rerank-2.5-lite)"

/** Separate, short-lived consent. Never put the key in a snapshot, saved-instance state or navigation. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VoyageConsent(
    permission: VoyagePermission,
    onDismiss: () -> Unit,
    onAllow: (key: String, rerank: Boolean) -> Unit
) {
    val indexing = permission == VoyagePermission.INDEX_ONCE
    val key = remember { TextFieldState() }
    var rerank by remember { mutableStateOf(false) }
    val dismiss = { key.clearText(); onDismiss() }
    val valid = key.text.length in 1..4096 && key.text.all { it in '!'..'~' }
    val consented = permission != VoyagePermission.RERANK_ONLY || rerank
    AlertDialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(if (indexing) "Index with Voyage AI?" else "Use Voyage AI this meeting?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (indexing) IndexDisclosure() else MeetingDisclosure(permission, rerank) { rerank = it }
                Text("Share only what you have permission to send. Voyage may charge your account.",
                    color = KikuTheme.colors.warn)
                Text("Kiku doesn’t save this key. This won’t enable web search.")
                OutlinedSecureTextField(
                    state = key, label = { Text("Voyage API key") },
                    textObfuscationMode = TextObfuscationMode.Hidden,
                    isError = key.text.isNotEmpty() && !valid,
                    modifier = Modifier.fillMaxWidth().testTag("voyage-key")
                )
                if (key.text.isNotEmpty() && !valid) Text("Check the key for spaces or invalid characters.",
                    color = KikuTheme.colors.error)
            }
        },
        confirmButton = {
            QuietPrimaryButton(
                if (indexing) "Send & index once" else "Allow this meeting",
                onClick = {
                    val apiKey = key.text.toString()
                    dismiss()
                    onAllow(apiKey, rerank)
                },
                enabled = valid && consented, modifier = Modifier.testTag("voyage-confirm")
            )
        },
        dismissButton = { QuietSecondaryButton("Cancel", dismiss, Modifier.testTag("voyage-cancel")) }
    )
}

@Composable
private fun IndexDisclosure() {
    Text("For this pass only, send paragraphs and headings from new or changed .md and .txt files " +
        "in your knowledge folder to $EMBEDDINGS. Kiku won’t include file names or paths.")
    Text("Kiku stores the returned search vectors privately on this phone. No automatic sync. " +
        "Using Voyage in a meeting needs separate permission.")
}

@Composable
private fun MeetingDisclosure(permission: VoyagePermission, rerank: Boolean, setRerank: (Boolean) -> Unit) {
    val query = permission == VoyagePermission.MEETING_QUERY
    Text("Up to 12 lookups for live suggestions and Ask, this meeting only. " +
        "The query can be a spoken question, claim, decision or other triggering remark, or your typed Ask. " +
        "It can include other speakers’ private information.")
    if (query) {
        Text("Send the query to $EMBEDDINGS to search the Voyage index on this phone.")
    } else {
        Text("No matching Voyage index. Kiku can only ask Voyage to reorder local matches. " +
            "No files will be indexed.")
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
            value = rerank, role = Role.Checkbox, onValueChange = setRerank
        ).testTag("voyage-rerank"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Checkbox(checked = rerank, onCheckedChange = null)
        Text(if (query) "Also share excerpts for reranking" else "Share excerpts for reranking")
    }
    Text("Reranking sends the query and up to 12 matching excerpts per lookup to $RERANK. " +
        "Kiku won’t include file paths.")
}
