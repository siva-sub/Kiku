package com.kiku.app.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.OptionalEngineRow
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietSecondaryButton

/**
 * Optional engines that this build compiled in (Desert Ant Voz and Who).
 *
 * The row is honest about the three states that matter: not included in this build, included but not
 * downloaded, downloaded and selectable. Nothing appears when the build has no optional engine, so a normal
 * build's settings look unchanged.
 */
@Composable
fun OptionalEnginesSection(
    rows: List<OptionalEngineRow>,
    onToggle: (String, Boolean) -> Unit,
    onDownload: (String) -> Unit
) {
    val visible = rows.filter { it.available }
    if (visible.isEmpty()) return
    SettingsHeading(
        title = "Optional engines",
        caption = "Compiled into this build only. Downloaded and selected here; a meeting uses them when selected."
    )
    visible.forEachIndexed { index, row ->
        if (index > 0) Spacer(Modifier.height(12.dp))
        EngineCard(row, onToggle, onDownload)
    }
}

@Composable
private fun EngineCard(
    row: OptionalEngineRow,
    onToggle: (String, Boolean) -> Unit,
    onDownload: (String) -> Unit
) {
    SettingsCard(Modifier.testTag("engine-${row.id}")) {
        Text(row.label, color = KikuTheme.colors.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        EngagementNote(row.id)
        Text(
            when {
                row.busy -> "Downloading…"
                row.downloaded -> "On this device"
                else -> "Not downloaded"
            },
            fontSize = 12.sp
        )
        QuietSecondaryButton(
            modifier = Modifier.fillMaxWidth(),
            label = when {
                row.busy -> "Downloading…"
                row.downloaded -> "Downloaded"
                else -> "Download model"
            },
            onClick = { onDownload(row.id) },
            enabled = !row.busy && !row.downloaded
        )
        QuietSecondaryButton(
            modifier = Modifier.fillMaxWidth(),
            label = if (row.enabled) "Selected: on — stop using" else "Use for new meetings",
            onClick = { onToggle(row.id, !row.enabled) },
            enabled = row.downloaded && !row.busy
        )
    }
}

@Composable
private fun EngagementNote(id: String) {
    val note = when (id) {
        "who" -> "Best speaker labels in our phone test (10.6 % DER vs 18–20 % for the local diarizer). " +
            "Desert Ant's SDK sends vendor telemetry, so it is never on by default."
        "voz" -> "Alternative final-pass ASR. Not yet measured on this phone."
        else -> null
    }
    if (note != null) {
        Text(note, fontSize = 12.sp, color = KikuTheme.colors.inkMuted)
    }
}
