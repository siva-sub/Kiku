package com.kiku.app.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.SurfaceAccess
import com.kiku.app.platform.shizuku.ShizukuStatus
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.LocalReduceMotion
import com.kiku.app.ui.components.MicrophoneAccess
import com.kiku.app.ui.components.QuietDivider
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.components.QuietToggleRow
import com.kiku.app.ui.components.rememberMicrophonePermission
import com.kiku.core.CaptureScope
import com.kiku.core.CaptureTier

/** Capture capabilities are shown before selection; special access is requested only by its explicit button. */
@Composable
fun CaptureSettingsSection(controller: AppController, snapshot: AppSnapshot) {
    val colors = KikuTheme.colors
    val capture = snapshot.captureUi
    val active = snapshot.liveSessionId != null
    var appsOpen by remember { mutableStateOf(false) }
    FloatingControlOptions(snapshot, controller)
    SettingsHeading(title = "Audio source", caption = "Changes apply to the next recording.")
    val microphone = if (active) null else rememberMicrophonePermission { controller.refreshCaptureSettings() }
    if (microphone != null) MicrophoneAccess(microphone)
    SettingsCard(Modifier.testTag("capture-settings")) {
        Column(Modifier.selectableGroup()) {
            CaptureTier.entries.forEach { tier ->
                CaptureTierChoice(tier, snapshot.captureTier, capture, enabled = microphone?.granted == true,
                    onChoose = controller::chooseCaptureTier)
            }
        }
        if (active) Text("Stop recording before changing the source or audio apps.",
            color = colors.warn, fontSize = 12.sp)
        if (snapshot.captureTier == CaptureTier.PLAYBACK) {
            QuietDivider()
            Text(
                when (val scope = capture.scope) {
                    CaptureScope.AllEligible -> "System audio scope: all eligible apps"
                    is CaptureScope.SelectedApps -> "System audio scope: ${scope.packages.size} selected app(s)"
                }, color = colors.inkMuted, fontSize = 13.sp
            )
            QuietSecondaryButton("Choose audio apps", { appsOpen = true }, enabled = !active,
                modifier = Modifier.fillMaxWidth().testTag("capture-apps"))
            Text("Android calls the required consent screen capture. Kiku uses it for audio, saves no video, " +
                "and applies this separate app filter. The screen-share app picker does not select audio scope.",
                color = colors.inkMuted, fontSize = 12.sp)
        }
        capture.warnings.forEach { Text(it.message, color = colors.warn, fontSize = 13.sp) }
        capture.error?.let { Text(it, color = colors.error, fontSize = 13.sp) }
    }
    MicrophoneInputSettings(active)
    SettingsHeading(title = "Microphone processing", caption = "Off by default. Applies to new recordings.")
    SettingsCard {
        QuietToggleRow(
            label = "Noise suppression",
            detail = "Reduce steady background noise on this device. Use cleaned audio for transcription and " +
                "playback. Keep the original too. This uses extra storage.",
            checked = capture.noiseSuppression, onCheckedChange = controller::setNoiseSuppression,
            enabled = !active, modifier = Modifier.testTag("capture-noise-suppression")
        )
        QuietDivider()
        QuietToggleRow(
            label = "Android communication effects",
            detail = "Request echo cancellation, noise reduction and automatic gain. These changes to the " +
                "original cannot be undone. When off, Kiku requests unprocessed or voice-recognition audio.",
            checked = capture.communicationEffects, onCheckedChange = controller::setCommunicationEffects,
            enabled = !active, modifier = Modifier.testTag("capture-communication-effects")
        )
    }
    ShizukuOptions(snapshot, controller)
    if (appsOpen) {
        CaptureAppsSheet(capture, onSave = {
            controller.chooseCaptureScope(it)
            appsOpen = false
        }, onDismiss = { appsOpen = false })
    }
}

@Composable
private fun FloatingControlOptions(snapshot: AppSnapshot, controller: AppController) {
    val state = snapshot.liveSurface
    val granted = state.overlayAccess == SurfaceAccess.GRANTED
    val colors = KikuTheme.colors
    SettingsCard {
        QuietToggleRow(
            label = "Floating recording controls",
            detail = "Show a movable bubble while recording outside Kiku.",
            checked = state.floatingControlsEnabled,
            onCheckedChange = controller::setFloatingControlsEnabled,
            modifier = Modifier.testTag("floating-controls")
        )
        RecordingDisclosure(state.floatingControlsEnabled) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                QuietDivider()
                Text(
                    if (granted) "Tap the bubble for controls or drag to move it."
                    else "Allow Kiku to display over other apps to show the bubble.",
                    color = if (granted) colors.inkMuted else colors.warn, fontSize = 14.sp
                )
                QuietSecondaryButton(
                    if (granted) "Manage display access" else "Open display settings",
                    controller::requestOverlayAccess, modifier = Modifier.fillMaxWidth().testTag("overlay-access")
                )
                QuietToggleRow(
                    label = if (snapshot.aiEnabled) "Show transcript and suggestion previews"
                        else "Show transcript previews",
                    checked = state.previewEnabled,
                    onCheckedChange = controller::setFloatingPreviewEnabled,
                    detail = "People nearby can see the text. Never shown on the lock screen.",
                    modifier = Modifier.testTag("floating-preview")
                )
            }
        }
        state.notice?.let { Text(it.text, color = colors.warn, fontSize = 13.sp) }
    }
}

@Composable
private fun ShizukuOptions(snapshot: AppSnapshot, controller: AppController) {
    val active = snapshot.liveSessionId != null
    val capture = snapshot.captureUi
    val colors = KikuTheme.colors
    var expanded by rememberSaveable { mutableStateOf(snapshot.captureTier == CaptureTier.PRIVILEGED) }
    QuietSecondaryButton(
        if (expanded) "Hide Shizuku settings" else "Advanced · Shizuku",
        onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
    )
    RecordingDisclosure(expanded) {
        SettingsCard(Modifier.padding(top = 12.dp)) {
            Text(
                when (val status = capture.shizukuStatus) {
                    is ShizukuStatus.Ready -> "Access granted; this is not proof that call audio works on this phone"
                    is ShizukuStatus.Unavailable -> status.reason
                    is ShizukuStatus.PermissionRequired -> status.reason
                }, color = colors.inkMuted, fontSize = 12.sp
            )
            QuietSecondaryButton("Request Shizuku access", controller::requestShizukuAccess,
                enabled = !active && (capture.shizukuStatus as? ShizukuStatus.PermissionRequired)?.requestable == true,
                modifier = Modifier.fillMaxWidth().testTag("shizuku-request"))
            QuietSecondaryButton("Open Shizuku", controller::openShizukuManager,
                enabled = capture.managerIntentAvailable && !active, modifier = Modifier.fillMaxWidth())
            QuietSecondaryButton("Refresh capture availability",
                { controller.refreshCaptureSettings(includeCatalog = true) },
                modifier = Modifier.fillMaxWidth())
            Text("Kiku never grants access or starts Shizuku automatically. Call audio is not guaranteed.",
                color = colors.warn, fontSize = 12.sp)
        }
    }
}

@Composable
private fun RecordingDisclosure(visible: Boolean, content: @Composable () -> Unit) {
    if (LocalReduceMotion.current) {
        if (visible) content()
    } else {
        AnimatedVisibility(
            visible = visible,
            enter = expandVertically(tween(180)) + fadeIn(tween(140)),
            exit = shrinkVertically(tween(140)) + fadeOut(tween(100))
        ) { content() }
    }
}
