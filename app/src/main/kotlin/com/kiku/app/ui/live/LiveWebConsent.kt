package com.kiku.app.ui.live

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.canSearch
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.components.VoyageConsent
import com.kiku.app.ui.components.VoyagePermission
import com.kiku.pipeline.gateway.SearchProvider

@Composable
internal fun LiveVoyageConsent(state: AppSnapshot, setVoyage: (String, String?, Boolean) -> Unit) {
    val id = state.liveSessionId ?: return
    if (!state.canSearch(id) || !state.knowledgeLinked || state.voyageIndexing) return
    val permission = if (state.voyageReady) VoyagePermission.MEETING_QUERY else VoyagePermission.RERANK_ONLY
    var confirm by remember(id, permission, state.voyageActive) { mutableStateOf(false) }
    QuietTextAction(if (state.voyageActive) "Turn off Voyage" else "Voyage AI", {
        if (state.voyageActive) setVoyage(id, null, false) else confirm = true
    }, Modifier.testTag("live-voyage"))
    if (confirm) {
        VoyageConsent(permission, onDismiss = { confirm = false }) { key, rerank ->
            setVoyage(id, key, rerank)
        }
    }
}

@Composable
internal fun LiveWebConsent(state: AppSnapshot, controller: AppController) {
    val id = state.liveSessionId ?: return
    val provider = state.searchAvailable ?: return
    if (!state.canSearch(id)) return
    val name = if (provider == SearchProvider.CONTEXT) "Context.dev" else "DeepSeek"
    var confirm by remember(id, provider) { mutableStateOf(false) }
    QuietTextAction(if (state.searchEnabled) "Web on · Turn off" else "Web search", {
        if (state.searchEnabled) controller.setWebSearch(id, null) else confirm = true
    }, Modifier.testTag("live-web"))
    if (confirm) {
        val detail = if (provider == SearchProvider.CONTEXT) {
            "Your model stays on this phone, but Context.dev receives the query without an API key."
        } else "DeepSeek Search uses your DeepSeek key and may incur charges."
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Use $name for this meeting?") },
            text = {
                Text("Live prompts and Ask may send a short spoken or typed question to ${provider.endpoint}. " +
                    "This includes words spoken by others and may contain private details. $detail\n\n" +
                    "Try ‘search the web for Apollo 11’ or ask ‘What is the latest Android release?’ " +
                    "Up to 12 searches. Search access ends with this meeting.")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    controller.setWebSearch(id, provider)
                }, modifier = Modifier.testTag("allow-web")) { Text("Allow this meeting") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Keep off") } }
        )
    }
}
