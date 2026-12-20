package com.kiku.app.ui.onboarding

import com.kiku.app.models.OfflineSpeech
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.ProviderSetting
import com.kiku.app.controller.offersKroko
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.captureTierConsequence
import com.kiku.app.ui.captureTierLabel
import com.kiku.app.ui.components.QuietIconAction
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietSurface
import com.kiku.app.ui.components.SectionHeader
import com.kiku.app.ui.components.rememberMicrophonePermission
import com.kiku.app.ui.components.rememberNotificationPermission
import com.kiku.app.ui.now.CaptureTierSheet
import com.kiku.app.ui.setup.SetupModelsStep
import com.kiku.app.ui.setup.SetupReadinessLine
import com.kiku.app.ui.setup.SetupTaskRows
import com.kiku.app.ui.settings.ProviderEditor

/**
 * Setup is four explicit steps: consent, permissions, task and model choices, then the first meeting.
 * Downloads and the microphone start from their own controls; finishing setup only records that the reader
 * saw the choices. Existing installations skip this flow and review it from Settings instead.
 */
@Composable
fun OnboardingScreen(
    controller: AppController,
    snapshot: AppSnapshot,
    modifier: Modifier = Modifier
) {
    var step by rememberSaveable { mutableIntStateOf(if (snapshot.consentAccepted) 1 else 0) }
    var editingProvider by remember { mutableStateOf<ProviderSetting?>(null) }
    var showTier by remember { mutableStateOf(false) }
    val microphone = rememberMicrophonePermission { controller.refreshCaptureSettings() }
    val notifications = rememberNotificationPermission()
    val models = if (OfflineSpeech.bundled) "On this device" else "Models and providers"
    val steps = listOf("Consent", "Permissions", models, "First meeting")

    BackHandler(enabled = step > 0) { step -= 1 }
    Box(modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = KikuSpacing.section, vertical = KikuSpacing.screen)
        ) {
            OnboardingHeader(
                step = step,
                total = steps.size,
                label = steps[step],
                onBack = { if (step > 0) step -= 1 }
            )
            Spacer(Modifier.height(KikuSpacing.section))
            when (step) {
                0 -> ConsentStep {
                    controller.acknowledgeRecordingConsent()
                    step = 1
                }
                1 -> PermissionsStep(
                    microphone = microphone,
                    notifications = notifications,
                    onContinue = { step = 2 }
                )
                2 -> ModelsAndProvidersStep(
                    snapshot = snapshot,
                    onInstall = controller::installModel,
                    onCancel = controller::cancelModel,
                    onConfigure = { editingProvider = it },
                    onKroko = controller::setKrokoEnabled,
                    onAssistance = controller::setAiEnabled,
                    onContinue = { step = 3 }
                )
                else -> FirstMeetingStep(
                    snapshot = snapshot,
                    controller = controller,
                    microphoneGranted = microphone.granted,
                    onChooseTier = { microphone.refresh(); showTier = true },
                    onFinish = controller::completeSetup
                )
            }
        }
        editingProvider?.let { setting ->
            ProviderEditor(
                setting = setting,
                loadModels = controller::listProviderModels,
                onSave = { updated, key ->
                    controller.configureProvider(updated, key)
                    editingProvider = null
                },
                onDismiss = { editingProvider = null }
            )
        }
    }
    if (showTier) {
        CaptureTierSheet(
            current = snapshot.captureTier,
            microphone = microphone,
            availability = snapshot.captureUi,
            onChoose = controller::chooseCaptureTier,
            onDismiss = { showTier = false }
        )
    }
}

@Composable
private fun OnboardingHeader(step: Int, total: Int, label: String, onBack: () -> Unit) {
    val colors = KikuTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (step > 0) {
            QuietIconAction("Back to the previous setup step", onBack, icon = com.kiku.app.R.drawable.ic_chevron_left)
        }
        Column(Modifier.weight(1f)) {
            Text("Kiku", color = colors.ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(
                "On-device by default. Cloud and private-server tasks require your explicit choice.",
                color = colors.inkMuted,
                fontSize = 14.sp
            )
        }
    }
    Spacer(Modifier.height(KikuSpacing.medium))
    Text(
        "Step ${step + 1} of $total · $label",
        color = colors.info,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.testTag("onboarding-step")
    )
    Spacer(Modifier.height(KikuSpacing.small))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        repeat(total) { index ->
            androidx.compose.foundation.layout.Box(
                Modifier
                    .weight(1f)
                    .height(4.dp)
                    .background(
                        if (index <= step) colors.live else colors.edge,
                        androidx.compose.foundation.shape.RoundedCornerShape(2.dp)
                    )
            )
        }
    }
}

@Composable
private fun ModelsAndProvidersStep(
    snapshot: AppSnapshot,
    onInstall: (String) -> Unit,
    onCancel: (String) -> Unit,
    onConfigure: (ProviderSetting) -> Unit,
    onKroko: (Boolean) -> Unit,
    onAssistance: (Boolean) -> Unit,
    onContinue: () -> Unit
) {
    val colors = KikuTheme.colors
    if (OfflineSpeech.bundled) {
        SectionHeader(title = "Included on this device", caption = "No model downloads or access tokens needed.")
        SetupModelsStep(snapshot = snapshot, onInstall = onInstall, onCancel = onCancel)
        Spacer(Modifier.height(KikuSpacing.medium))
        if (snapshot.offersKroko) com.kiku.app.ui.setup.KrokoChoice(snapshot, onKroko)
        com.kiku.app.ui.components.QuietToggleRow(
            label = "AI assistance", checked = snapshot.aiEnabled, onCheckedChange = onAssistance,
            detail = "Notes, live prompts and chat. Your own notes and transcription always work."
        )
        Spacer(Modifier.height(KikuSpacing.section))
        QuietPrimaryButton("Continue to first meeting", onContinue,
            modifier = Modifier.fillMaxWidth().testTag("onboarding-continue"))
        return
    }
    val anyMissing = com.kiku.app.ui.setup.requiredModelRows(snapshot).any { !it.installed }
    SectionHeader(
        title = "Models you will use",
        caption = "Only what a first meeting needs is shown here; the full catalogue stays in Settings."
    )
    SetupModelsStep(snapshot = snapshot, onInstall = onInstall, onCancel = onCancel)
    SectionHeader(
        title = "Where the work runs",
        caption = "On device is the default. Choose a local server or a cloud provider separately for each task."
    )
    SetupTaskRows(snapshot = snapshot, onConfigure = onConfigure)
    Spacer(Modifier.height(KikuSpacing.section))
    QuietPrimaryButton(
        if (anyMissing) "Continue without the missing downloads" else "Continue to first meeting",
        onContinue,
        modifier = Modifier.fillMaxWidth().testTag("onboarding-continue")
    )
    Spacer(Modifier.height(KikuSpacing.small))
    Text(
        "Skipping a download is allowed. Kiku reports the missing model when a task needs it and never " +
            "downloads in the background.",
        color = colors.inkMuted,
        fontSize = 12.sp
    )
}

@Composable
private fun FirstMeetingStep(
    snapshot: AppSnapshot,
    controller: AppController,
    microphoneGranted: Boolean,
    onChooseTier: () -> Unit,
    onFinish: () -> Unit
) {
    val colors = KikuTheme.colors
    QuietSurface(Modifier.testTag("first-meeting-card")) {
        Text("Your first meeting", color = colors.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(KikuSpacing.hairline))
        Text(
            "Start a meeting from Now. Voice setup is optional and only starts when you ask.",
            color = colors.inkMuted,
            fontSize = 13.sp
        )
        Spacer(Modifier.height(KikuSpacing.medium))
        SetupReadinessLine(snapshot)
        com.kiku.app.ui.setup.OwnerSetup(controller, snapshot, microphoneGranted)
        Spacer(Modifier.height(KikuSpacing.medium))
        Text(
            "Capture: ${captureTierLabel(snapshot.captureTier)}",
            color = colors.ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium
        )
        Text(captureTierConsequence(snapshot.captureTier), color = colors.inkMuted, fontSize = 12.sp)
        Spacer(Modifier.height(KikuSpacing.small))
        QuietSecondaryButton("Change what Kiku hears", onChooseTier)
    }
    Spacer(Modifier.height(KikuSpacing.section))
    QuietPrimaryButton(
        "Finish setup",
        onFinish,
        modifier = Modifier.fillMaxWidth().testTag("setup-finish")
    )
    Spacer(Modifier.height(KikuSpacing.small))
    Text(
        "You can change these choices in Settings.",
        color = colors.inkMuted,
        fontSize = 12.sp
    )
}
