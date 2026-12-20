package com.kiku.app.ui.now

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.meetingSpeechOptions
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.PermissionState
import com.kiku.app.ui.components.rememberMicrophonePermission
import com.kiku.app.ui.components.rememberNotificationPermission
import com.kiku.core.SlotName

private enum class NowSheet { CAPTURE, LANGUAGES }

/**
 * Idle Now: one start affordance, capture and speech settings, recovery, and the last meeting.
 *
 * Tap-down prepares capture and tap-up commits; a cancelled press (a drag) abandons silently and writes
 * nothing (recording-ux.md). The projection consent for the playback tier is requested after tap-up, and a
 * cancelled projection is a named zero instead of a silent microphone-only session.
 */
@Composable
fun NowScreen(controller: AppController, snapshot: AppSnapshot, onOpenSession: (String) -> Unit) {
    val colors = KikuTheme.colors
    val microphone = rememberMicrophonePermission { controller.refreshCaptureSettings() }
    val notifications = rememberNotificationPermission()
    var sheet by remember { mutableStateOf<NowSheet?>(null) }
    var armed by remember { mutableStateOf(false) }
    // Consume on press, even for a refused or cancelled prepare. Never save across a tier or screen change.
    var personalMic by remember(snapshot.captureTier, snapshot.recordOnly, snapshot.roomRecovery) {
        mutableStateOf(false)
    }
    fun takePersonalMic() = personalMic.also { personalMic = false }
    var startError by remember { mutableStateOf<String?>(null) }
    val pickAudio = rememberAudioPicker()
    val start = rememberStarter(controller, snapshot, microphone) { startError = it }
    val speech = if (start.canStart) meetingSpeechOptions(snapshot) else null
    val livePack = snapshot.selectedModels[SlotName.LIVE_ASR.name]
    val canWarm = start.canStart && !snapshot.recordOnly &&
        snapshot.models.any { it.installed && it.pack.id == livePack }
    LaunchedEffect(controller, canWarm, snapshot.selectedModels, snapshot.providers) {
        if (canWarm) controller.warmLiveSpeech()
    }
    Column(Modifier.fillMaxSize().background(colors.surface)) {
        NowHeader(snapshot)
        LazyColumn(
            modifier = Modifier.weight(1f).testTag("now-list"),
            contentPadding = PaddingValues(
                start = KikuSpacing.screen,
                end = KikuSpacing.screen,
                bottom = KikuSpacing.section
            ),
            verticalArrangement = Arrangement.spacedBy(KikuSpacing.medium)
        ) {
            nowStartItems(
                controller = controller,
                onOpenSession = onOpenSession,
                snapshot = snapshot,
                microphone = microphone,
                notifications = notifications,
                label = start.label(armed, snapshot.recordOnly, personalMic),
                armed = armed,
                canStart = start.canStart,
                startError = startError,
                personalMic = personalMic,
                onPersonalMicChange = { personalMic = it },
                onStart = { armed = start.start(takePersonalMic()) },
                onCommit = {
                    if (armed || !microphone.granted) start.commit()
                    armed = false
                },
                onCancelStart = {
                    if (armed) controller.cancelStart()
                    armed = false
                },
                onAccessibilityStart = { start.accessibilityStart(takePersonalMic()) },
                onImportAudio = pickAudio,
                speech = speech,
                onShowLanguages = { sheet = NowSheet.LANGUAGES },
                onFastOverlapChange = controller::setFastOverlap,
                onShowTier = { microphone.refresh(); sheet = NowSheet.CAPTURE },
                onDismissError = { startError = null },
                onRefresh = controller::refresh
            )
            nowHistoryItems(snapshot = snapshot, onOpenSession = onOpenSession)
        }
    }
    sheet?.let { NowSettingsSheet(it, controller, snapshot, microphone) { sheet = null } }
}

@Composable
private fun rememberStarter(
    controller: AppController, snapshot: AppSnapshot, microphone: PermissionState, onError: (String?) -> Unit
): NowStarter {
    val context = LocalContext.current
    var projecting by rememberSaveable { mutableStateOf<String?>(null) }
    val starterRef = remember { NowStarterRef() }
    val projectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (projecting == controller.pendingCaptureId) {
            starterRef.value?.projectionResult(result.resultCode, result.data)
        }
        projecting = null
    }
    val start = NowStarter(
        controller = controller,
        microphone = microphone,
        context = context,
        tier = snapshot.captureTier,
        launchProjection = {
            projecting = controller.pendingCaptureId
            projectionLauncher.launch(it)
        },
        setError = onError
    )
    starterRef.value = start
    return start
}

@Composable
private fun NowSettingsSheet(
    sheet: NowSheet, controller: AppController, snapshot: AppSnapshot, microphone: PermissionState, dismiss: () -> Unit
) {
    when (sheet) {
        NowSheet.CAPTURE -> CaptureTierSheet(
            current = snapshot.captureTier,
            microphone = microphone,
            availability = snapshot.captureUi,
            onChoose = controller::chooseCaptureTier,
            onDismiss = dismiss
        )
        NowSheet.LANGUAGES -> MeetingLanguagesSheet(
            current = snapshot.meetingLanguages,
            amberNet = meetingSpeechOptions(snapshot)?.amberNet,
            onSave = controller::chooseMeetingLanguages,
            onDismiss = dismiss
        )
    }
}

@Composable
private fun NowHeader(snapshot: AppSnapshot) {
    val colors = KikuTheme.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = KikuSpacing.screen),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Kiku", color = colors.ink, style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.weight(1f))
        SpeechBadge(snapshot)
    }
}
