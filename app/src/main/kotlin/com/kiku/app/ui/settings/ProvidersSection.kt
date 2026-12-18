package com.kiku.app.ui.settings

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.ProviderConnectionCheck
import com.kiku.app.controller.ProviderSetting
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.LocalReduceMotion
import com.kiku.app.ui.cloudSpeechDetails
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietTextAction
import com.kiku.app.ui.providerClassLabel
import com.kiku.app.ui.roleLabel
import com.kiku.app.ui.visibleWithAi
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderConnectionResult
import com.kiku.pipeline.gateway.ProviderFailureCode
import com.kiku.pipeline.gateway.ProviderProbeOutcome
import com.kiku.pipeline.gateway.ProviderReadiness
import com.kiku.pipeline.gateway.Role

/** The task's selected class, configuration completeness and actual connection result are separate states. */
@Composable
fun ProvidersSection(snapshot: AppSnapshot, onEdit: (ProviderSetting) -> Unit, onCheck: (Role) -> Unit) {
    val tasks = snapshot.providers.filter { it.role.visibleWithAi(snapshot.aiEnabled) }
    val showTests = tasks.any { it.providerClass.mayEgress }
    if (showTests) {
        SettingsHeading(title = "Connection tests", top = if (snapshot.aiEnabled) 20.dp else 0.dp,
            caption = "Speech tests check the connection without sending audio. Other tests use sample text, " +
                "never your meeting. Provider charges may apply.")
    }
    val gap = if (snapshot.aiEnabled && !showTests) 12.dp else 0.dp
    Column(Modifier.padding(top = gap), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        tasks.forEach { setting ->
            ProviderCard(setting, snapshot.providerChecks[setting.role], { onEdit(setting) }, { onCheck(setting.role) })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderCard(
    setting: ProviderSetting,
    check: ProviderConnectionCheck?,
    onConfigure: () -> Unit,
    onCheck: () -> Unit
) {
    val colors = KikuTheme.colors
    val motion = if (LocalReduceMotion.current) Modifier else Modifier.animateContentSize()
    SettingsCard(Modifier.testTag("provider-${setting.role.name}").then(motion)) {
        val remote = setting.providerClass.mayEgress
        val readiness = setting.configuration?.readiness
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier = if (remote) Modifier.fillMaxWidth() else Modifier.padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(roleLabel(setting.role), color = colors.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(providerClassLabel(setting.providerClass), color = colors.inkMuted, fontSize = 14.sp)
                if (remote) ConnectionDetails(setting, check)
            }
            QuietTextAction("Configure", onConfigure, Modifier.testTag("provider-configure-${setting.role.name}"))
            if (remote && readiness !is ProviderReadiness.NotReady) {
                QuietSecondaryButton(
                    "Test connection", onCheck,
                    enabled = check !is ProviderConnectionCheck.Running && readiness == ProviderReadiness.Ready,
                    modifier = Modifier.testTag("provider-test-${setting.role.name}")
                )
            }
        }
    }
}

@Composable
private fun ConnectionDetails(setting: ProviderSetting, check: ProviderConnectionCheck?) {
    val colors = KikuTheme.colors
    val readiness = setting.configuration?.readiness
    val details = setting.cloudSpeechDetails()
        ?: listOf(setting.model, setting.endpoint).filter(String::isNotBlank).joinToString(" · ")
    if (details.isNotEmpty()) Text(details, color = colors.inkMuted, fontSize = 13.sp)
    if (setting.allowInsecureLocal) Text("Unencrypted HTTP", color = colors.warn, fontSize = 13.sp)
    if (readiness is ProviderReadiness.NotReady) {
        Text("Needs setup: ${readiness.code.name.lowercase().replace('_', ' ')}", color = colors.warn, fontSize = 13.sp)
    } else if (check != null && check !is ProviderConnectionCheck.Idle) {
        Text(providerCheckLabel(check), color = colors.ink, fontSize = 13.sp)
    }
}

fun providerCheckLabel(check: ProviderConnectionCheck?): String = when (check) {
    null, is ProviderConnectionCheck.Idle -> "Connection not tested"
    is ProviderConnectionCheck.Running -> if (check.role == Role.ASR) "Checking connection without audio…"
        else "Testing connection with generic input…"
    is ProviderConnectionCheck.Refused -> "Check refused: ${check.code.name.lowercase().replace('_', ' ')}"
    is ProviderConnectionCheck.Completed -> probeResultLabel(check.result)
}

private fun probeResultLabel(result: ProviderConnectionResult): String {
    val failure = result.reachability as? ProviderProbeOutcome.Failed
    return when {
        result.inference == ProviderProbeOutcome.Verified -> "Connection and inference test passed"
        result.inference is ProviderProbeOutcome.Failed -> "Connected, but inference test failed"
        result.providerClass == ProviderClass.ELEVENLABS && failure?.code == ProviderFailureCode.HTTP_UNAUTHORIZED ->
            "Model list denied. Check the key and model-list permission. Transcription not tested."
        failure != null -> "Connection test failed"
        result.role == Role.ASR && result.reachability == ProviderProbeOutcome.Verified ->
            "Endpoint reached; transcription not tested"
        result.reachability == ProviderProbeOutcome.Verified -> "Endpoint reached; inference not confirmed"
        else -> "No endpoint inference test was performed"
    }
}
