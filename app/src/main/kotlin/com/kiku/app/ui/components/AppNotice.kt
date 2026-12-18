package com.kiku.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kiku.app.R
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.ui.KikuTheme

/** A single bounded message below the header. Never stack a stale success on a failure. */
@Composable
internal fun AppNotice(
    snapshot: AppSnapshot,
    modifier: Modifier = Modifier,
    onRefresh: (() -> Unit)? = null,
    startError: String? = null,
    onDismissStart: () -> Unit = {}
) {
    val error = startError ?: snapshot.error?.takeIf { it.isNotBlank() }
    val message = error ?: snapshot.status.takeUnless {
        it.isBlank() || it == "Ready" || (it == "Recording" && snapshot.liveSessionId != null)
    } ?: return
    var dismissed by remember(message, error) { mutableStateOf(false) }
    if (!dismissed) {
        InlineNotice(message, error != null, modifier,
            onDismiss = { if (startError == null) dismissed = true else onDismissStart() },
            onRefresh = onRefresh.takeIf { error != null && startError == null })
    }
}

@Composable
internal fun InlineNotice(
    message: String,
    isError: Boolean,
    modifier: Modifier,
    onDismiss: () -> Unit,
    onRefresh: (() -> Unit)? = null
) {
    var details by remember(message, isError) { mutableStateOf(false) }
    val tone = if (isError) KikuTheme.colors.error else MaterialTheme.colorScheme.primary
    Surface(
        modifier = modifier.fillMaxWidth().testTag("app-notice"),
        shape = RoundedCornerShape(16.dp), color = tone.copy(alpha = 0.10f)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).heightIn(min = 48.dp).testTag("app-notice-message")
                    .clickable(onClickLabel = "Read full message") { details = true }
                    .padding(start = 12.dp, top = 8.dp, bottom = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(painterResource(if (isError) R.drawable.ic_warning else R.drawable.ic_info),
                    contentDescription = null, modifier = Modifier.size(20.dp), tint = tone)
                Text(message, modifier = Modifier.padding(start = 10.dp), color = KikuTheme.colors.ink,
                    style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                Icon(painterResource(R.drawable.ic_close), "Dismiss message", Modifier.size(20.dp),
                    tint = KikuTheme.colors.inkMuted)
            }
        }
    }
    if (details) {
        AlertDialog(
            onDismissRequest = { details = false },
            title = { Text(if (isError) "Error details" else "Status") },
            text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { details = false }) { Text("Close") } },
            dismissButton = {
                if (onRefresh != null) {
                    TextButton(onClick = { details = false; onRefresh() }) { Text("Refresh") }
                }
            }
        )
    }
}
