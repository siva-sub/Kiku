package com.kiku.app.overlay

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kiku.app.R
import com.kiku.app.controller.LiveSurfaceAction
import com.kiku.app.controller.LiveSurfaceState
import com.kiku.app.controller.SurfaceModelHealth
import com.kiku.app.controller.SurfaceNotice
import com.kiku.app.controller.SurfaceNoticeKind
import com.kiku.app.ui.KikuTheme
import com.kiku.core.CaptureTier

/** Compact controls: elapsed, two levels, source, notice, suggestion badge, pause/mute/open/stop. */
@Composable
fun CompactControls(
    state: LiveSurfaceState,
    onAction: (LiveSurfaceAction) -> Unit,
    onDismiss: () -> Unit,
    onExpandOptions: () -> Unit,
    onPrompt: () -> Unit,
    revealed: Boolean,
    drag: LiveSurfaceDragCallbacks,
    modifier: Modifier = Modifier
) {
    SurfacePanel(modifier = modifier.widthIn(min = 280.dp, max = 320.dp).testTag("live-surface-controls")) {
        RecordingHeader(state, drag, onDismiss)
        SurfaceControlsRow(state, onAction)
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            if (state.aiEnabled && state.suggestion != null) {
                Spacer(Modifier.height(8.dp))
                SuggestionLine(state, revealed, onPrompt, onAction)
            }
            SourceLine(state = state, onOpen = onExpandOptions)
            CompactMeters(state = state, onAction = onAction)
            state.notice?.let { notice ->
                Spacer(Modifier.height(8.dp))
                NoticeLine(notice = notice, onAction = onAction)
            }
            if (!state.notificationAvailable && state.notice?.action != LiveSurfaceAction.OpenNotificationSettings) {
                Spacer(Modifier.height(8.dp))
                NoticeLine(
                    notice = SurfaceNotice(
                        kind = SurfaceNoticeKind.WARN,
                        text = "Notifications are off. Some apps hide overlays; keep Kiku reachable for controls.",
                        actionLabel = "Settings",
                        action = LiveSurfaceAction.OpenNotificationSettings
                    ),
                    onAction = onAction
                )
            }
        }
    }
}

@Composable
internal fun RecordingHeader(
    state: LiveSurfaceState,
    drag: LiveSurfaceDragCallbacks,
    onDismiss: () -> Unit,
    onShowControls: (() -> Unit)? = null
) {
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        val handle = if (onShowControls == null) "live-surface-drag-handle" else "live-surface-expanded-drag-handle"
        DragHandle(Modifier.weight(1f).testTag(handle), drag, state)
        if (onShowControls != null) {
            SurfaceTextAction("Back", "Show compact controls", onShowControls)
        }
        SurfaceTextAction(
            "Hide", "Collapse controls to the bubble", onDismiss, Modifier.testTag("live-surface-dismiss")
        )
    }
}

@Composable
private fun CompactMeters(state: LiveSurfaceState, onAction: (LiveSurfaceAction) -> Unit) {
    StreamMeter(
        label = "Mic",
        level = state.micLevel,
        dimmed = state.paused || state.muted,
        silent = state.micSilent,
        tint = KikuTheme.colors.live,
        tag = "live-surface-meter-mic"
    )
    val hasSystem = state.captureTier != CaptureTier.MIC_ONLY
    if (hasSystem) {
        StreamMeter(
            label = "System",
            level = state.systemLevel,
            dimmed = state.paused,
            silent = state.systemSilent,
            tint = KikuTheme.colors.info,
            tag = "live-surface-meter-system"
        )
    }
    if (state.micSilent || (hasSystem && state.systemSilent)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            SurfaceTextAction(
                label = "Check input",
                description = "Open microphone diagnostics",
                onClick = { onAction(LiveSurfaceAction.OpenDiagnostics) }
            )
        }
    }
}

/** Pause, mute and stop are session-bound; Open Kiku is the only action that remains useful after a stop. */
@Composable
fun SurfaceControlsRow(
    state: LiveSurfaceState,
    onAction: (LiveSurfaceAction) -> Unit,
    modifier: Modifier = Modifier
) {
    val sessionId = state.sessionId
    val active = state.isCaptureActive && sessionId != null
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        RecordingAction(
            label = if (state.paused) "Resume" else "Pause",
            icon = if (state.paused) R.drawable.ic_play else R.drawable.ic_pause,
            description = if (state.paused) "Resume recording" else "Pause recording",
            modifier = Modifier.weight(1f).testTag("live-surface-pause"), enabled = active
        ) { sessionId?.let { onAction(LiveSurfaceAction.TogglePause(it)) } }
        RecordingAction(
            label = if (state.muted) "Unmute" else "Mute",
            icon = if (state.muted) R.drawable.ic_mic else R.drawable.ic_mic_off,
            description = if (state.muted) "Unmute microphone" else "Mute microphone",
            modifier = Modifier.weight(1f).testTag("live-surface-mute"), enabled = active
        ) { sessionId?.let { onAction(LiveSurfaceAction.ToggleMute(it)) } }
        RecordingAction(
            "Open", R.drawable.ic_now, "Open Kiku", Modifier.weight(1f).testTag("live-surface-open-kiku")
        ) { onAction(LiveSurfaceAction.OpenKiku) }
        RecordingAction(
            "Stop & save", R.drawable.ic_stop, "Stop recording and save",
            Modifier.weight(1.6f).testTag("live-surface-stop"),
            enabled = active, stop = true
        ) { sessionId?.let { onAction(LiveSurfaceAction.Stop(it)) } }
    }
    if (active && sessionId != null) SurfaceDiscard(sessionId, onAction)
}

/** Overlay windows have no Activity token for a dialog. Keep Stop & save available above this choice. */
@Composable
private fun SurfaceDiscard(sessionId: String, onAction: (LiveSurfaceAction) -> Unit) {
    var confirming by remember(sessionId) { mutableStateOf(false) }
    if (confirming) {
        Text("Stop and move this recording to Trash? You can restore it in Sessions.",
            color = KikuTheme.colors.ink, style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            SurfaceTextAction("Cancel", "Keep recording", { confirming = false })
            SurfaceTextAction("Move to Trash", "Confirm discard recording", {
                confirming = false
                onAction(LiveSurfaceAction.Discard(sessionId))
            }, Modifier.testTag("live-surface-confirm-discard"))
        }
    } else {
        SurfaceTextAction("Discard", "Discard recording", { confirming = true },
            Modifier.testTag("live-surface-discard"))
    }
}

@Composable
private fun RecordingAction(
    label: String,
    @DrawableRes icon: Int,
    description: String,
    modifier: Modifier,
    enabled: Boolean = true,
    stop: Boolean = false,
    onClick: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val background = if (stop) scheme.errorContainer else scheme.primaryContainer
    val ink = when {
        !enabled -> scheme.onSurfaceVariant
        stop -> scheme.onErrorContainer
        else -> scheme.onPrimaryContainer
    }
    Column(
        modifier.heightIn(min = 56.dp).clip(MaterialTheme.shapes.large)
            .background(if (enabled) background else scheme.surfaceContainer)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(painterResource(icon), null, Modifier.size(24.dp), tint = ink)
        if (LocalDensity.current.fontScale <= 1.25f) {
            Text(label, color = ink, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun SourceLine(state: LiveSurfaceState, onOpen: () -> Unit) {
    val colors = KikuTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
            Text(
                SurfaceText.sourceLabel(state.captureTier),
                color = colors.ink,
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                SurfaceText.modelHealthLabel(state.modelHealth),
                color = modelHealthTone(state.modelHealth),
                style = MaterialTheme.typography.labelMedium
            )
        }
        SurfaceTextAction(
            label = "Options",
            description = "Show recording options",
            onClick = onOpen, modifier = Modifier.testTag("live-surface-expand")
        )
    }
}

@Composable
private fun modelHealthTone(health: SurfaceModelHealth): Color = when (health) {
    SurfaceModelHealth.READY -> KikuTheme.colors.success
    SurfaceModelHealth.CHECKING, SurfaceModelHealth.LOADING -> KikuTheme.colors.info
    SurfaceModelHealth.MISSING, SurfaceModelHealth.FAILED -> KikuTheme.colors.error
    SurfaceModelHealth.NOT_CHECKED -> KikuTheme.colors.inkMuted
}
