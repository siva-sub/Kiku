package com.kiku.app.ui.live

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.capture.AudioLevels
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietPrimaryButton
import com.kiku.app.ui.components.QuietIconAction
import com.kiku.app.ui.formatClock
import com.kiku.app.ui.now.importSlots
import com.kiku.app.ui.now.rememberAudioPicker
import com.kiku.app.ui.phaseLabel
import com.kiku.app.ui.providerClassLabel
import com.kiku.core.SessionPhase
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.speechEndpoint

/**
 * Keep the cloud destination visible above the controls, including when the user changes tabs.
 * The recording controls keep an 88 dp minimum (ADR-0025) and grow to fit enlarged system text.
 */
@Composable
fun LiveDock(
    snapshot: AppSnapshot,
    onPauseResume: () -> Unit,
    onToggleMute: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
    onDiscard: ((String) -> Unit)? = null
) {
    val speech = snapshot.providers.firstOrNull { it.role == Role.ASR }?.providerClass
    Column(modifier) {
        if (speech?.speechEndpoint != null) {
            Text(
                providerClassLabel(speech), color = KikuTheme.colors.warn, fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth().background(KikuTheme.colors.surfaceRaised)
                    .padding(start = KikuSpacing.medium, top = KikuSpacing.small).testTag("cloud-speech-status")
            )
        }
        if (snapshot.importingAudio) FileDock(snapshot, onStop)
        else RecordingDock(snapshot, onPauseResume, onToggleMute, onStop, onDiscard)
    }
}

@Composable
private fun RecordingDock(
    snapshot: AppSnapshot, onPauseResume: () -> Unit, onToggleMute: () -> Unit, onStop: () -> Unit,
    onDiscard: ((String) -> Unit)?
) {
    val colors = KikuTheme.colors
    val status = dockStatus(snapshot)
    val recording = status.recording
    Column(
        Modifier.fillMaxWidth().heightIn(min = 88.dp).testTag("live-dock")
            .background(colors.surfaceRaised).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 4.dp)) {
                BasicText(
                    formatClock(snapshot.elapsedMs), maxLines = 1, softWrap = false,
                    style = TextStyle(color = colors.ink, fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold),
                    autoSize = TextAutoSize.StepBased(10.sp, 17.sp, 0.5.sp)
                )
                Text(status.words, color = status.tone, fontSize = 12.sp, lineHeight = 16.sp)
            }
            QuietIconAction(
                contentDescription = if (snapshot.paused) "Resume recording" else "Pause recording",
                onClick = onPauseResume,
                icon = if (snapshot.paused) com.kiku.app.R.drawable.ic_play else com.kiku.app.R.drawable.ic_pause,
                enabled = recording
            )
            QuietIconAction(
                contentDescription = if (snapshot.muted) "Unmute microphone" else "Mute microphone",
                onClick = onToggleMute,
                icon = if (snapshot.muted) com.kiku.app.R.drawable.ic_mic_off else com.kiku.app.R.drawable.ic_mic,
                enabled = recording
            )
            val id = snapshot.liveSessionId
            if (recording && id != null && onDiscard != null) DiscardButton(id, onDiscard)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 16.dp)) {
                Meter("Mic", snapshot.micLevel, snapshot.muted || snapshot.paused, colors.live, Modifier.fillMaxWidth())
                if (snapshot.captureTier != com.kiku.core.CaptureTier.MIC_ONLY) {
                    Meter("Phone audio", snapshot.remoteLevel, snapshot.paused, colors.info, Modifier.fillMaxWidth())
                }
            }
            QuietPrimaryButton(
                "Stop & save",
                onStop,
                enabled = recording,
                minHeight = 48.dp,
                icon = com.kiku.app.R.drawable.ic_stop
            )
        }
    }
}

@Composable
private fun DiscardButton(id: String, onDiscard: (String) -> Unit) {
    var confirming by remember(id) { mutableStateOf(false) }
    TextButton(onClick = { confirming = true }, modifier = Modifier.testTag("live-discard")) {
        Text("Discard", color = KikuTheme.colors.error)
    }
    if (confirming) AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text("Discard this recording?") },
        text = { Text("Stop recording and move this meeting’s audio and transcript to Trash. " +
            "You can restore them from Sessions.") },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } },
        confirmButton = {
            TextButton(onClick = { confirming = false; onDiscard(id) }) {
                Text("Move to Trash", color = KikuTheme.colors.error)
            }
        }
    )
}

private data class DockStatus(val words: String, val tone: androidx.compose.ui.graphics.Color, val recording: Boolean)

internal fun AppSnapshot.fileProgressLabel(): String {
    val task = if (reprocessing) "New transcript" else "File $importPosition of ${importPosition + importRemaining}"
    val percent = (finalProgress?.times(100)?.toInt() ?: 0).coerceIn(0, 100)
    return listOfNotNull("$task · $percent%", speechBacklog).joinToString(" · ")
}

@Composable
private fun FileDock(snapshot: AppSnapshot, cancel: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(KikuTheme.colors.surfaceRaised)
        .padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(snapshot.fileProgressLabel(), color = KikuTheme.colors.ink, fontWeight = FontWeight.SemiBold)
        Text("${formatClock(snapshot.elapsedMs)} · Microphone off", color = KikuTheme.colors.inkMuted,
            fontSize = 12.sp, lineHeight = 16.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (!snapshot.reprocessing) {
                TextButton(onClick = rememberAudioPicker(), enabled = snapshot.importSlots > 0) {
                    Text("Add files")
                }
            }
            TextButton(onClick = cancel, enabled = snapshot.phase != SessionPhase.SAVING) {
                Text(if (snapshot.importRemaining > 0) "Stop queue" else "Cancel")
            }
        }
    }
}

@Composable
private fun dockStatus(snapshot: AppSnapshot): DockStatus {
    val colors = KikuTheme.colors
    val stopped = snapshot.phase == SessionPhase.STOPPING ||
        snapshot.phase == SessionPhase.TRANSCRIBING ||
        snapshot.phase == SessionPhase.SAVING
    val recording = snapshot.phase == SessionPhase.RECORDING
    val words = when {
        stopped -> phaseLabel(snapshot.phase)
        snapshot.paused -> "Paused"
        snapshot.muted -> "Mic muted"
        else -> "Recording"
    }
    val tone = when {
        stopped -> colors.info
        snapshot.paused || snapshot.muted -> colors.warn
        else -> colors.live
    }
    return DockStatus(words, tone, recording)
}

/** One thin bar per stream. Two, not one, because "is their audio coming through?" is the field question. */
@Composable
private fun Meter(label: String, level: Float, dimmed: Boolean, tint: Color, modifier: Modifier) {
    val colors = KikuTheme.colors
    val value = if (dimmed) 0f else AudioLevels.meter(level)
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = colors.inkMuted, fontSize = 11.sp, lineHeight = 15.sp,
            modifier = Modifier.padding(end = 6.dp))
        Box(
            Modifier
                .weight(1f)
                .height(6.dp)
                .testTag(if (label == "Mic") "meter-mic" else "meter-system")
                .clip(RoundedCornerShape(3.dp))
                .background(colors.edge.copy(alpha = 0.55f))
                .clearAndSetSemantics {}
        ) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(value)
                    .clip(RoundedCornerShape(3.dp))
                    .background(if (dimmed) colors.inkMuted else tint)
            )
        }
    }
}
