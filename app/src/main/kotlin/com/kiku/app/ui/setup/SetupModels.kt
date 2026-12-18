package com.kiku.app.ui.setup

import com.kiku.app.models.OfflineSpeech
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.ModelRow
import com.kiku.app.controller.ModelUiState
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.ChipTone
import com.kiku.app.ui.components.QuietChip
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSurface
import com.kiku.app.ui.formatBytes
import com.kiku.app.ui.modelStateLabel
import com.kiku.app.ui.slotLabel
import com.kiku.core.SlotName
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.model.VoxNexusDownload

/**
 * The explicit model step: every byte is named before it moves, and nothing downloads without a tap.
 * "Skip for now" stays available and states what will be missing, so a reader is never trapped by a
 * multi-gigabyte download they did not choose.
 */
@Composable
fun SetupModelsStep(
    snapshot: AppSnapshot,
    onInstall: (String) -> Unit,
    onCancel: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (OfflineSpeech.bundled) {
        OfflineModelStatus(snapshot, onInstall, modifier)
        return
    }
    val colors = KikuTheme.colors
    val required = requiredModelRows(snapshot)
    val missing = setupDownloads(required)
    val missingBytes = missing.sumOf { it.pack.downloadBytes }
    val busy = required.any { it.state is ModelUiState.Downloading || it.state is ModelUiState.Verifying }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(KikuSpacing.medium)) {
        Text(
            "Live meetings need local voice activity detection even with cloud speech. " +
                "On-device transcription and notes use local models. Downloads start only when you ask.",
            color = colors.inkMuted,
            fontSize = 13.sp
        )
        if (required.isEmpty()) {
            QuietSurface {
                Text("No model catalogue yet", color = colors.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Refresh in Settings → Models & storage once the catalogue is available. Nothing has " +
                        "been downloaded.",
                    color = colors.inkMuted,
                    fontSize = 13.sp
                )
            }
        }
        required.forEach { row ->
            SetupModelRow(
                row = row,
                onInstall = { onInstall(row.pack.id) },
                onCancel = { onCancel(row.pack.id) }
            )
        }
        if (required.isNotEmpty() && required.all { it.installed }) {
            Text(
                "All required models are downloaded and digest-checked.",
                color = colors.success,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
        }
        if (busy) {
            Text(
                "A required download is running. Cancel one below or wait for it to finish.",
                color = colors.inkMuted,
                fontSize = 12.sp
            )
        } else if (missing.isNotEmpty()) {
            QuietPrimaryButton(
                "Download required models (${formatBytes(missingBytes)})",
                onClick = { missing.forEach { onInstall(it.pack.id) } },
                modifier = Modifier.fillMaxWidth().testTag("setup-download-required")
            )
            Text(
                "Choosing this downloads ${missing.size} pack${if (missing.size == 1) "" else "s"} and " +
                    "shows byte progress per pack. You can cancel one without cancelling the others.",
                color = colors.inkMuted,
                fontSize = 12.sp
            )
        }
        Text(
            "Skip for now? Kiku will still open, but a meeting reports the missing model instead of " +
                "transcribing or generating notes. You can download it later in Settings → Models & storage.",
            color = colors.warn,
            fontSize = 12.sp
        )
    }
}

/** The catalogue rows behind the required slots, in slot order; optional packs stay in Settings. */
fun requiredModelRows(snapshot: AppSnapshot): List<ModelRow> = REQUIRED_SETUP_SLOTS.mapNotNull { slot ->
    val speech = snapshot.providers.firstOrNull { it.role == Role.ASR }?.providerClass ?: ProviderClass.ON_DEVICE
    if (slot == SlotName.LIVE_ASR && speech != ProviderClass.ON_DEVICE) return@mapNotNull null
    val selectedId = snapshot.selectedModels[slot.name]
    snapshot.models.firstOrNull { row ->
        val matches = if (selectedId == null) row.pack.id != VoxNexusDownload.PACK_ID else row.pack.id == selectedId
        row.pack.slot == slot && matches
    }
}

/** A previous selection can be missing, but only its Settings dialog can authorize another download. */
internal fun setupDownloads(required: List<ModelRow>) = required.filterNot {
    it.installed || it.pack.id == VoxNexusDownload.PACK_ID
}

@Composable
private fun SetupModelRow(row: ModelRow, onInstall: () -> Unit, onCancel: () -> Unit) {
    val colors = KikuTheme.colors
    QuietSurface(Modifier.testTag("setup-model-${row.pack.id}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(row.pack.displayName, color = colors.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "${slotLabel(row.pack.slot)} · download ${formatBytes(row.pack.downloadBytes)} · " +
                        "RAM ${formatBytes(row.pack.residentBytes)}",
                    color = colors.inkMuted,
                    fontSize = 12.sp
                )
            }
            QuietChip(
                if (row.installed) "installed" else "missing",
                tone = if (row.installed) ChipTone.SUCCESS else ChipTone.WARN
            )
        }
        Spacer(Modifier.height(KikuSpacing.hairline))
        Text(modelStateLabel(row.state), color = if (row.installed) colors.ink else colors.warn, fontSize = 12.sp)
        (row.progress ?: row.state.progressFraction)?.let { progress ->
            Spacer(Modifier.height(KikuSpacing.hairline))
            LinearProgressIndicator(
                progress = { progress.coerceIn(0.0, 1.0).toFloat() },
                modifier = Modifier.fillMaxWidth().height(6.dp),
                color = colors.live,
                trackColor = colors.edge
            )
        }
        row.fitReason?.let {
            Text(it, color = colors.error, fontSize = 12.sp)
        }
        if (!row.installed) {
            Spacer(Modifier.height(KikuSpacing.small))
            if (row.state is ModelUiState.Downloading || row.state is ModelUiState.Verifying) {
                QuietSecondaryButton("Cancel download", onCancel, modifier = Modifier.fillMaxWidth())
            } else if (row.pack.id == VoxNexusDownload.PACK_ID) {
                Text(
                    "Open Settings → Models → Live speech to download VoxNexus or choose a different model.",
                    color = colors.inkMuted,
                    fontSize = 12.sp
                )
            } else {
                QuietSecondaryButton(
                    if (row.state.canRetry && row.state != ModelUiState.NotDownloaded) "Retry" else "Download",
                    onInstall,
                    enabled = row.fitReason == null,
                    modifier = Modifier.fillMaxWidth().testTag("setup-model-install-${row.pack.id}")
                )
            }
        }
    }
}

/** Small summary used by Settings' non-destructive review sheet. */
@Composable
fun SetupReadinessLine(snapshot: AppSnapshot, modifier: Modifier = Modifier) {
    val colors = KikuTheme.colors
    val required = requiredModelRows(snapshot)
    val installed = required.count { it.installed }
    Text(
        when {
            required.isEmpty() -> "Model catalogue not loaded"
            installed == required.size -> "All ${required.size} required models installed"
            else -> "$installed of ${required.size} required models installed"
        },
        color = if (required.isNotEmpty() && installed == required.size) colors.success else colors.warn,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        modifier = modifier.padding(top = KikuSpacing.hairline)
    )
}
