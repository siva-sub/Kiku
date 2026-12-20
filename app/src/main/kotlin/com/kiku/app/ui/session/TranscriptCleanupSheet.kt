package com.kiku.app.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kiku.app.controller.CleanupUnavailable
import com.kiku.app.controller.TranscriptCleanupActions
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietRadioOption
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSheet
import com.kiku.app.ui.components.QuietTextField
import com.kiku.pipeline.session.CleanupPass
import com.kiku.pipeline.session.CleanupPreview
import com.kiku.pipeline.session.CleanupRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Never put the private glossary, turns or generated proposals into saved state. */
private class CleanupSession(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    var preview by mutableStateOf<CleanupPreview?>(null)
    var error by mutableStateOf<String?>(null)
    val progress = MutableStateFlow(0 to 0)
    private var job: Job? = null

    fun cancel() { job?.cancel() }

    @Suppress("TooGenericExceptionCaught") // A native exception may include input. Show only content-free failures.
    fun run(failure: String, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        progress.value = 0 to 0
        job = scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unavailable: CleanupUnavailable) {
                error = unavailable.reason
            } catch (_: LinkageError) {
                error = "This build can’t load the on-device model."
            } catch (_: Exception) {
                error = failure
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun TranscriptCleanupSheet(sessionId: String, actions: TranscriptCleanupActions, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val session = remember(sessionId, actions) { CleanupSession(scope) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val dismiss = { session.cancel(); onDismiss() }
    DisposableEffect(session, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) dismiss() }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            session.cancel()
        }
    }
    val preview = session.preview
    if (preview == null) {
        CleanupOptions(session, dismiss) { request ->
            session.run("Preview failed. Your transcript hasn’t changed. Check the specialist pack and try again.") {
                session.preview = actions.preview(sessionId, request) { done, total ->
                    session.progress.value = done to total
                }
            }
        }
    } else {
        CleanupReviewDialog(preview, session.busy, session.error, dismiss) { approved ->
            session.run("Couldn’t save this version. Close and preview the current transcript again.") {
                actions.save(preview, approved)
                onDismiss()
            }
        }
    }
}

@Composable
private fun CleanupOptions(session: CleanupSession, onDismiss: () -> Unit, onPreview: (CleanupRequest) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<CleanupPass?>(null) }
    var glossary by remember { mutableStateOf("") }
    val request = remember(selected, glossary) {
        selected?.let { pass ->
            try {
                CleanupRequest(pass, if (pass == CleanupPass.LECTIO) glossary else "")
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
    val focus = LocalFocusManager.current
    QuietSheet(
        title = "Clean up transcript", onDismiss = onDismiss, expanded = expanded, fraction = 0.9f,
        onExpandedChange = { expanded = it },
        footer = {
            if (session.busy) QuietSecondaryButton("Cancel", onDismiss, Modifier.fillMaxWidth())
            else QuietPrimaryButton("Preview changes", {
                focus.clearFocus()
                request?.let(onPreview)
            }, Modifier.fillMaxWidth(), enabled = request != null)
        }
    ) {
        if (session.busy) {
            CleanupProgress(session)
        } else {
            val colors = KikuTheme.colors
            session.error?.let { Text(it, color = colors.error, modifier = Modifier.padding(bottom = 8.dp)) }
            Text("Choose one on-device pass. Typed turns and manual corrections are skipped. " +
                "Nothing changes until you save.", color = colors.inkMuted)
            Column(Modifier.selectableGroup()) {
                for (pass in CleanupPass.entries) {
                    QuietRadioOption(pass.label, selected == pass, { selected = pass }, detail = pass.detail)
                }
            }
            if (selected == CleanupPass.LECTIO) {
                QuietTextField(glossary, { if (it.length <= CleanupRequest.MAX_GLOSSARY_INPUT) glossary = it },
                    label = "Glossary (required)", singleLine = false, minLines = 2,
                    modifier = Modifier.testTag("cleanup-glossary"))
                Text("Enter 1–64 terms separated by commas or new lines. Up to 80 characters each, " +
                    "1,024 total. Used only for this preview.",
                    color = if (request == null && glossary.isNotBlank()) colors.error else colors.inkMuted,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private val CleanupPass.detail: String
    get() = when (this) {
        CleanupPass.SPOKENLY -> "Clean up spoken English or Mandarin."
        CleanupPass.HORIZON -> "Punctuation and casing only · English, Mandarin, Malay or Tamil."
        CleanupPass.LECTIO -> "Correct English names and terms using your glossary."
    }

@Composable
private fun CleanupProgress(session: CleanupSession) {
    val progress by session.progress.collectAsState()
    val (done, total) = progress
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (total < 0) {
            Text("Waiting for the current model to finish…", color = KikuTheme.colors.ink)
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        } else if (total == 0) {
            Text("Preparing the on-device model…", color = KikuTheme.colors.ink)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            Text("Checked $done of $total turns", color = KikuTheme.colors.ink)
            LinearProgressIndicator(progress = { done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
        }
    }
}
