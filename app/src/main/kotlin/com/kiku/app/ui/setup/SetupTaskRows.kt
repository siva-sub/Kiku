package com.kiku.app.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.ProviderSetting
import com.kiku.app.models.OfflineSpeech
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.cloudSpeechDetails
import com.kiku.app.ui.components.ChipTone
import com.kiku.app.ui.components.QuietChip
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.settings.SettingsCard
import com.kiku.app.ui.providerClassLabel
import com.kiku.app.ui.roleLabel
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderReadiness
import com.kiku.pipeline.gateway.Role

/**
 * One compact row per task. This is the join the old Settings screen never showed: which provider answers
 * the task, and which installed pack (if any) stands behind the on-device choice.
 */
@Composable
fun SetupTaskRows(
    snapshot: AppSnapshot,
    onConfigure: (ProviderSetting) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(KikuSpacing.medium)) {
        setupTasks().forEach { task ->
            val setting = snapshot.providers.firstOrNull { it.role == task.role } ?: return@forEach
            val selected = task.slot?.let { snapshot.selectedModels[it.name] }
            val model = snapshot.models.firstOrNull { it.pack.id == selected }
            SetupTaskRow(
                task = task,
                setting = setting,
                modelName = model?.pack?.displayName,
                modelInstalled = model?.installed == true,
                onConfigure = { onConfigure(setting) }
            )
        }
    }
}

@Composable
private fun SetupTaskRow(
    task: SetupTask,
    setting: ProviderSetting,
    modelName: String?,
    modelInstalled: Boolean,
    onConfigure: () -> Unit
) {
    val colors = KikuTheme.colors
    val localPack = setting.providerClass == ProviderClass.ON_DEVICE
    val caution = setting.providerClass != ProviderClass.ON_DEVICE
    SettingsCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painterResource(task.icon),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = if (caution) colors.warn else colors.ink
            )
            Spacer(Modifier.width(KikuSpacing.medium))
            Column(Modifier.weight(1f)) {
                Text(
                    roleLabel(task.role),
                    color = colors.ink,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(KikuSpacing.hairline))
                Text(productLabel(task), color = colors.inkMuted, fontSize = 13.sp)
            }
        }
        QuietChip(
            when (setting.providerClass) {
                ProviderClass.ON_DEVICE -> "on device"
                ProviderClass.SYSTEM_RECOGNIZER -> "may use network"
                else -> providerClassLabel(setting.providerClass)
            },
            tone = if (caution) ChipTone.WARN else ChipTone.SUCCESS
        )
        Text(
            setting.describeModel(modelName, modelInstalled),
            color = if (localPack && !modelInstalled) colors.warn else colors.inkMuted,
            fontSize = 13.sp
        )
        val readiness = setting.configuration?.readiness
        if (task.role == Role.ASR && readiness is ProviderReadiness.NotReady) {
            Text("Needs setup: ${readiness.code.name.lowercase().replace('_', ' ')}",
                color = colors.warn, fontSize = 13.sp)
        }
        QuietTextAction("Choose provider", onConfigure, modifier = Modifier.fillMaxWidth())
    }
}

private fun ProviderSetting.describeModel(localModel: String?, installed: Boolean): String = when (providerClass) {
    ProviderClass.ON_DEVICE -> when {
        localModel == null -> "No local model selected"
        installed -> localModel
        OfflineSpeech.bundled -> "$localModel · not ready"
        else -> "$localModel · not downloaded"
    }
    ProviderClass.SYSTEM_RECOGNIZER -> "Android's recogniser; offline operation is not guaranteed"
    else -> cloudSpeechDetails() ?: "Model ${model.ifBlank { "not set" }} at ${endpoint.ifBlank { "no endpoint" }}"
}

/** The concrete label a reader recognises, without turning the row into a product catalogue. */
private fun productLabel(task: SetupTask): String = when (task.role) {
    Role.ASR -> "Transcription"
    Role.NOTES -> "Summaries"
    Role.CHAT -> "Chat across meetings"
    Role.SUGGESTIONS -> "Live prompts and Ask"
    Role.EMBEDDINGS -> "Search across notes"
}
