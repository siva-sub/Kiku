package com.kiku.app.ui.settings

import com.kiku.app.models.OfflineSpeech
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.ModelCheckUiState
import com.kiku.app.controller.ModelRow
import com.kiku.app.controller.offersKroko
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.LocalReduceMotion
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSuccess
import com.kiku.app.ui.storageLabel
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.model.VoxNexusDownload

/** Every catalogue entry with both sizes, licence, credit and fit verdict; no hidden entries (ADR-0005). */
@Composable
fun ModelsSection(
    snapshot: AppSnapshot,
    onInstall: (String) -> Unit,
    onInstallGated: (String, String) -> Unit,
    onCancel: (String) -> Unit,
    onVerify: (String) -> Unit,
    onCheckRuntime: (String) -> Unit,
    onCancelRuntimeCheck: () -> Unit,
    onDelete: (String) -> Unit,
    onSelect: (String) -> Unit,
    onRefresh: () -> Unit,
    onKroko: (Boolean) -> Unit = {}
) {
    var deletePack by remember { mutableStateOf<ModelPack?>(null) }
    var installedBefore by remember {
        mutableStateOf(snapshot.models.filter { it.installed }.map { it.pack.id }.toSet())
    }
    var completed by remember { mutableStateOf<List<ModelPack>>(emptyList()) }
    var pendingSelect by remember { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(snapshot.models) {
        val installedNow = snapshot.models.filter { it.installed }.map { it.pack.id }.toSet()
        val newly = snapshot.models.filter { it.pack.id in installedNow - installedBefore }
        if (!OfflineSpeech.bundled && newly.isNotEmpty()) completed = completed + newly.map { it.pack }
        installedBefore = installedNow
        val ready = pendingSelect.filter { it in installedNow }
        if (ready.isNotEmpty()) {
            ready.forEach(onSelect)
            pendingSelect = pendingSelect - ready
        }
    }
    completed.forEach { pack ->
        QuietSuccess(
            "${pack.displayName} downloaded and digest-checked",
            modifier = Modifier.padding(top = 8.dp),
            onDismiss = { completed = completed.filterNot { it.id == pack.id } }
        )
    }
    SettingsHeading(
        title = "Models", top = 0.dp,
        caption = if (OfflineSpeech.bundled) "These models are included in the app and verified on this device."
            else "Pick what runs each job. Installed models switch immediately; a download explains its size first."
    )
    if (OfflineSpeech.privateFull) SpecialistBundleCard()
    snapshot.modelChecks.error?.let { Text(it, color = KikuTheme.colors.error, fontSize = 13.sp) }
    snapshot.modelStorage?.let { storage ->
        Text(storageLabel(storage), color = KikuTheme.colors.inkMuted, fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
    }
    if (snapshot.models.isEmpty()) {
        SettingsCard {
            Text("No catalogue entries loaded", color = KikuTheme.colors.ink, fontSize = 15.sp)
            Text(
                "Refresh the catalogue projection. Inference follows the provider chosen for each task.",
                color = KikuTheme.colors.inkMuted,
                fontSize = 13.sp
            )
            QuietPrimaryButton("Refresh catalogue", onRefresh, icon = com.kiku.app.R.drawable.ic_refresh)
        }
        return
    }
    val callbacks = ModelCallbacks(
        install = { id -> pendingSelect += id; onInstall(id) },
        installGated = { id, token -> pendingSelect += id; onInstallGated(id, token) },
        cancel = onCancel,
        verify = onVerify,
        delete = { deletePack = it },
        select = onSelect,
        check = onCheckRuntime,
        cancelCheck = onCancelRuntimeCheck
    )
    val groups = ModelGroups.ordered.filter { group ->
        snapshot.models.any { row -> row.pack.slot in group.slots }
    }
    var groupId by rememberSaveable { mutableStateOf(ModelGroups.ordered.first { it.id == "live" }.id) }
    val active = groups.firstOrNull { it.id == groupId } ?: groups.first()
    LaunchedEffect(active.id, snapshot.models) {
        if (groups.none { it.id == groupId }) groupId = groups.first().id
    }
    ModelRoleTabs(groups, active, onSelected = { groupId = it.id })
    CurrentModelLine(active, snapshot)
    if (snapshot.offersKroko && active.id == "live") {
        SettingsCard(Modifier.padding(top = 12.dp)) {
            com.kiku.app.ui.setup.KrokoChoice(snapshot, onKroko)
        }
    }
    val rows = snapshot.models.filter { row -> row.pack.slot in active.slots }
        .sortedWith(
            compareByDescending<ModelRow> { snapshot.selectedModels[it.pack.slot.name] == it.pack.id }
                .thenBy { it.pack.experimental }
                .thenBy { it.pack.id }
        )
    rows.forEach { row -> ModelCardFor(row, snapshot.selectedModels, snapshot.modelChecks, callbacks) }
    Spacer(Modifier.height(12.dp))
    deletePack?.let { pack ->
        DeletePackDialog(pack, onDelete = onDelete, onDismiss = { deletePack = null })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelRoleTabs(groups: List<ModelGroup>, active: ModelGroup, onSelected: (ModelGroup) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth().selectableGroup().testTag("model-roles")
    ) {
        groups.forEach { group ->
            val selected = group.id == active.id
            val colors = KikuTheme.colors
            val fill by animateColorAsState(
                colors.live.copy(alpha = if (selected) 0.14f else 0f),
                tween(if (LocalReduceMotion.current) 0 else 140), label = "Selected model group"
            )
            Box(
                modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(fill)
                    .selectable(selected, role = Role.Tab, onClick = { onSelected(group) })
                    .heightIn(min = 48.dp).testTag("model-role-${group.id}")
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(group.title, color = if (selected) colors.live else colors.ink,
                    fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun CurrentModelLine(group: ModelGroup, snapshot: AppSnapshot) {
    val selected = group.slots.firstNotNullOfOrNull { slot -> snapshot.selectedModels[slot.name] }
    val name = snapshot.models.firstOrNull { it.pack.id == selected }?.pack?.displayName ?: "None selected"
    Text(
        "Current · $name",
        color = KikuTheme.colors.ink,
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(top = 8.dp).testTag("model-current-${group.id}")
    )
}

private data class ModelCallbacks(
    val install: (String) -> Unit,
    val installGated: (String, String) -> Unit,
    val cancel: (String) -> Unit,
    val verify: (String) -> Unit,
    val delete: (ModelPack) -> Unit,
    val select: (String) -> Unit,
    val check: (String) -> Unit,
    val cancelCheck: () -> Unit
)

@Composable
private fun ModelCardFor(
    row: ModelRow,
    selected: Map<String, String>,
    checks: ModelCheckUiState,
    callbacks: ModelCallbacks
) {
    val id = row.pack.id
    var prompt by remember(id) { mutableStateOf(false) }
    if (prompt) {
        VoxNexusDownloadDialog(
            onDismiss = { prompt = false },
            onInstall = { token ->
                prompt = false
                callbacks.installGated(id, token)
            }
        )
    }
    ModelCard(
        row = row,
        selected = selected[row.pack.slot.name] == row.pack.id,
        onInstall = {
            if (!OfflineSpeech.bundled && id == VoxNexusDownload.PACK_ID) prompt = true else callbacks.install(id)
        },
        onCancel = { callbacks.cancel(id) },
        onVerify = { callbacks.verify(id) },
        onDelete = { callbacks.delete(row.pack) },
        onSelect = { callbacks.select(id) },
        checks = checks,
        onCheck = { callbacks.check(id) },
        onCancelCheck = callbacks.cancelCheck
    )
}

@Composable
private fun DeletePackDialog(pack: ModelPack, onDelete: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete ${pack.displayName}?") },
        text = {
            Text(
                "The installed bytes are removed. A session holding a lease is skipped, never deleted mid-use."
            )
        },
        confirmButton = {
            QuietPrimaryButton("Delete", {
                onDelete(pack.id)
                onDismiss()
            })
        },
        dismissButton = { QuietSecondaryButton("Cancel", onDismiss) },
        containerColor = KikuTheme.colors.surfaceRaised,
        titleContentColor = KikuTheme.colors.ink,
        textContentColor = KikuTheme.colors.inkMuted
    )
}
