package com.kiku.app.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.BuildConfig
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.ModelRow
import com.kiku.app.controller.ModelUiState
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSurface
import com.kiku.app.ui.formatBytes
import com.kiku.app.ui.modelStateLabel
import com.kiku.app.ui.slotLabel

@Composable
internal fun OfflineModelStatus(snapshot: AppSnapshot, restore: (String) -> Unit, modifier: Modifier) {
    val colors = KikuTheme.colors
    val ready = snapshot.models.count { it.installed }
    val full = BuildConfig.OFFLINE_EDITION == "full"
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(KikuSpacing.medium)) {
        Text(
            "English, Mandarin, Malay and Tamil are included. " + if (full) {
                "Notes and search also run on this device."
            } else {
                "This smaller edition leaves out the notes and search models."
            },
            color = colors.inkMuted, fontSize = 13.sp
        )
        QuietSurface {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (snapshot.models.isEmpty()) Text("Opening included models…", color = colors.inkMuted)
                snapshot.models.forEach { row ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(slotLabel(row.pack.slot), Modifier.weight(1f), color = colors.ink, fontSize = 14.sp)
                        Text(if (row.installed) "Ready" else formatBytes(row.pack.downloadBytes),
                            color = if (row.installed) colors.success else colors.inkMuted, fontSize = 13.sp)
                    }
                    if (!row.installed) LocalInstallStatus(row) { restore(row.pack.id) }
                }
            }
        }
        if (ready < snapshot.models.size) Text(
            "Checking the included files on this device. You can continue while setup finishes.",
            color = colors.inkMuted, fontSize = 13.sp
        )
    }
}

@Composable
internal fun LocalInstallStatus(row: ModelRow, restore: () -> Unit) {
    val colors = KikuTheme.colors
    when (val state = row.state) {
        is ModelUiState.Downloading -> {
            Text("Preparing file ${state.fileIndex} of ${state.fileCount}", color = colors.inkMuted, fontSize = 12.sp)
            LinearProgressIndicator(progress = { (state.progressFraction ?: 0.0).toFloat() },
                modifier = Modifier.fillMaxWidth(), color = colors.live, trackColor = colors.edge)
        }
        ModelUiState.NotDownloaded, ModelUiState.Verifying ->
            Text("Preparing on this device…", color = colors.inkMuted, fontSize = 12.sp)
        is ModelUiState.Installed -> Unit
        else -> {
            Text(row.fitReason ?: modelStateLabel(state), color = colors.warn, fontSize = 12.sp)
            QuietSecondaryButton("Restore from app", restore, enabled = row.fitReason == null)
        }
    }
}
