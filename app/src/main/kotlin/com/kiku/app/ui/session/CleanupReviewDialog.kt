package com.kiku.app.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietDivider
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.pipeline.session.CleanupChange
import com.kiku.pipeline.session.CleanupPreview
import com.kiku.pipeline.session.CleanupRisk

/** Only visible proposals are composed. Nothing is checked by default, including punctuation. */
@Composable
internal fun CleanupReviewDialog(
    preview: CleanupPreview,
    saving: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onSave: (Set<String>) -> Unit
) {
    val selected = remember(preview) { mutableStateMapOf<String, Boolean>() }
    val colors = KikuTheme.colors
    Dialog(
        onDismissRequest = { if (!saving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth(0.94f).fillMaxHeight(0.9f),
            shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceRaised
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Review · ${preview.pass.label}", style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() }, color = colors.ink)
                LazyColumn(Modifier.weight(1f)) {
                    item { CleanupSummary(preview) }
                    items(preview.changes, key = { it.id }) { change ->
                        QuietDivider()
                        ChangeOption(change, change.id in selected, enabled = !saving) { approved ->
                            if (approved) selected[change.id] = true else selected.remove(change.id)
                        }
                    }
                }
                if (error != null) Text(error, color = colors.error)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuietSecondaryButton("Close", onDismiss, enabled = !saving)
                    if (preview.changes.isNotEmpty()) {
                        QuietPrimaryButton(
                            if (saving) "Saving…" else "Save version (${selected.size})",
                            onClick = { onSave(selected.keys.toSet()) },
                            modifier = Modifier.weight(1f).testTag("cleanup-save"),
                            enabled = !saving && selected.isNotEmpty()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CleanupSummary(preview: CleanupPreview) {
    val colors = KikuTheme.colors
    Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (preview.changes.isEmpty()) {
            Text("No changes to review. Your transcript is unchanged.", color = colors.ink)
        } else {
            Text("Check names, dates, numbers and negation. Only checked turns change in the new version.",
                color = colors.ink)
            Text("Restore the original in Meeting actions → Transcript versions.", color = colors.inkMuted)
        }
        Text("${preview.changes.size} suggested · ${preview.skipped} skipped · ${preview.rejected} blocked",
            style = MaterialTheme.typography.bodySmall, color = colors.inkMuted)
        if (preview.rejected > 0) {
            Text("Unsafe or incomplete rewrites were blocked.", color = colors.inkMuted)
        }
    }
}

@Composable
private fun ChangeOption(change: CleanupChange, selected: Boolean, enabled: Boolean, onSelect: (Boolean) -> Unit) {
    val colors = KikuTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth().testTag("cleanup-change-${change.id}")
            .toggleable(value = selected, enabled = enabled, role = Role.Checkbox, onValueChange = onSelect)
            .padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Checkbox(checked = selected, onCheckedChange = null, enabled = enabled)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${change.stamp} · ${change.speaker}", color = colors.inkMuted,
                style = MaterialTheme.typography.labelLarge)
            Text("Before: ${change.before}", color = colors.inkMuted)
            Text("After: ${change.after}", color = colors.ink)
            if (change.risks.isNotEmpty()) {
                val risks = change.risks.joinToString { risk ->
                    when (risk) {
                        CleanupRisk.WORDS -> "wording or names"
                        CleanupRisk.DATE -> "dates"
                        CleanupRisk.NUMBER -> "numbers"
                        CleanupRisk.NEGATION -> "negation"
                    }
                }
                Text("Check $risks", color = colors.info, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
