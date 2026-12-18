package com.kiku.app.ui.settings

import com.kiku.app.models.OfflineSpeech
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.ModelCheckUiState
import com.kiku.app.controller.ModelRow
import com.kiku.app.controller.ModelUiState
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.ChipTone
import com.kiku.app.ui.components.QuietChip
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.formatBytes
import com.kiku.app.ui.modelStateDetail
import com.kiku.app.ui.modelStateLabel
import com.kiku.app.ui.slotLabel
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.model.VoxNexusDownload

@Composable
internal fun ModelCard(
    row: ModelRow,
    selected: Boolean,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
    onVerify: () -> Unit,
    onDelete: () -> Unit,
    onSelect: () -> Unit,
    checks: ModelCheckUiState,
    onCheck: () -> Unit,
    onCancelCheck: () -> Unit
) {
    val colors = KikuTheme.colors
    val pack = row.pack
    SettingsCard(Modifier.padding(top = 12.dp).testTag("model-${pack.id}")) {
        ModelCardSummary(pack, selected)
        ModelTechnicalDetails(pack)
        row.fitReason?.let {
            Text(it, color = colors.error, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
        row.progress?.let { progress ->
            LinearProgressIndicator(
                progress = { progress.coerceIn(0.0, 1.0).toFloat() },
                modifier = Modifier.fillMaxWidth().height(6.dp),
                color = colors.live,
                trackColor = colors.edge
            )
        }
        val accessError = pack.id == VoxNexusDownload.PACK_ID &&
            row.state is ModelUiState.Failed && row.state.code == "http_error"
        if (OfflineSpeech.bundled) {
            if (!row.installed) com.kiku.app.ui.setup.LocalInstallStatus(row, onInstall) else {
                Text("Included · verified", color = colors.success, fontSize = 12.sp)
                ModelRuntimePanel(pack.id, checks.results[pack.id], checks.runningPackId == pack.id,
                    checks.runningPackId != null && checks.runningPackId != pack.id, onCheck, onCancelCheck)
                QuietTextAction("Verify files", onVerify)
            }
            return@SettingsCard
        }
        if (accessError) {
            Text(
                "Download failed. Check both model licences and your Hugging Face read token, then try again.",
                color = colors.error,
                fontSize = 12.sp
            )
        } else if (row.state != ModelUiState.NotDownloaded) {
            Text(modelStateLabel(row.state), color = colors.ink, fontSize = 12.sp)
            modelStateDetail(row.state)?.let {
                Text(it, color = colors.inkMuted, fontSize = 12.sp)
            }
        }
        if (row.installed) ModelRuntimePanel(
            pack.id, checks.results[pack.id], checks.runningPackId == pack.id,
            checks.runningPackId != null && checks.runningPackId != pack.id, onCheck, onCancelCheck
        )
        ModelCardActions(
            row = row,
            selected = selected,
            onInstall = onInstall,
            onCancel = onCancel,
            onVerify = onVerify,
            onDelete = onDelete,
            onSelect = onSelect
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelCardSummary(pack: ModelPack, selected: Boolean) {
    val colors = KikuTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(pack.displayName, color = colors.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (pack.experimental) QuietChip("Experimental", tone = ChipTone.WARN)
            if (selected) QuietChip("Selected", tone = ChipTone.SUCCESS)
            if (!pack.experimental || selected) {
                Text(ModelGroups.note(pack.id, pack.experimental, selected), color = colors.inkMuted, fontSize = 13.sp)
            }
        }
        if (pack.description.isNotBlank()) {
            Text(pack.description, color = colors.inkMuted, fontSize = 13.sp)
        }
    }
    Text(
        if (OfflineSpeech.bundled) "Included · ${formatBytes(pack.downloadBytes)}"
        else "Download ${formatBytes(pack.downloadBytes)} · RAM ${formatBytes(pack.residentBytes)}",
        color = colors.ink,
        fontSize = 13.sp
    )
}

@Composable
private fun ModelTechnicalDetails(pack: ModelPack) {
    val colors = KikuTheme.colors
    var details by remember(pack.id) { mutableStateOf(false) }
    QuietTextAction(
        if (details) "Hide technical details" else "Technical details",
        { details = !details },
        modifier = Modifier.testTag("model-details-${pack.id}")
    )
    if (!details) return
    Text(slotLabel(pack.slot), color = colors.inkMuted, fontSize = 12.sp)
    pack.artifacts.firstOrNull()?.let { artifact ->
        Text(
            "${artifact.name} · sha256 ${artifact.deliverable.sha256.take(12)}",
            color = colors.inkMuted,
            fontSize = 12.sp,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
        )
    }
    pack.artifacts.map { it.deliverable.licence.shown }.distinct().forEach { licence ->
        QuietChip(licence, tone = ChipTone.NEUTRAL)
    }
    pack.artifacts.map { it.deliverable.credit }.filter { it.isNotBlank() }.distinct().forEach { credit ->
        Text(credit, color = colors.inkMuted, fontSize = 12.sp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelCardActions(
    row: ModelRow,
    selected: Boolean,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
    onVerify: () -> Unit,
    onDelete: () -> Unit,
    onSelect: () -> Unit
) {
    val colors = KikuTheme.colors
    val pack = row.pack
    if (row.installed) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!selected) {
                QuietSecondaryButton("Use this model", onSelect, modifier = Modifier.testTag("model-select-${pack.id}"))
            }
            QuietTextAction("Verify", onVerify, modifier = Modifier.testTag("model-verify-${pack.id}"))
            QuietTextAction("Delete", onDelete, modifier = Modifier.testTag("model-delete-${pack.id}"))
        }
    } else if (row.state is ModelUiState.Downloading || row.state is ModelUiState.Verifying) {
        QuietSecondaryButton("Cancel download", onCancel, modifier = Modifier.fillMaxWidth())
    } else {
        val retry = row.state.canRetry && row.state != ModelUiState.NotDownloaded
        QuietPrimaryButton(
            when {
                pack.id == VoxNexusDownload.PACK_ID -> "Review access & download"
                retry -> "Retry download"
                else -> "Download & use"
            },
            onInstall,
            enabled = row.fitReason == null,
            modifier = Modifier.fillMaxWidth().testTag("model-install-${pack.id}"),
            icon = com.kiku.app.R.drawable.ic_download
        )
        if (row.fitReason != null) {
            Text(
                "This entry is disabled because it does not fit this device; the reason is above.",
                color = colors.inkMuted,
                fontSize = 12.sp
            )
        }
    }
}
