package com.kiku.app.ui.session

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kiku.app.BuildConfig
import com.kiku.app.R
import com.kiku.app.audio.AudioVersion
import com.kiku.app.audio.AudioVersions
import com.kiku.app.controller.SessionDocument
import com.kiku.app.player.ListenTrack
import com.kiku.app.player.SessionPlayer
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietRadioOption
import com.kiku.app.ui.components.QuietTextAction

@Composable
internal fun AudioCleanupControls(player: SessionPlayer, document: SessionDocument) {
    val copies = player.audioVersions ?: return
    var options by remember(player) { mutableStateOf(false) }
    val canListen = document.dualRecording
    val label = if (copies.available.size > 1) "Compare audio" else "Audio options"
    TurnIcon(R.drawable.ic_input_mix, "$label · ${player.selectedAudio.label}", { options = true },
        Modifier.testTag("switch-audio-version"), enabled = player.processingAudio == null)
    if (options) PlaybackSheet(player, copies, canListen) { options = false }
}

@Composable
internal fun AudioSummary(counts: Pair<Int, Int>, player: SessionPlayer) {
    val (room, phone) = counts
    val description = when {
        room == 0 -> "No microphone lines · Phone audio $phone"
        phone == 0 -> "Microphone $room · No phone audio lines"
        else -> "Microphone $room  ·  Phone audio $phone"
    }
    var options by remember(player) { mutableStateOf(false) }
    val copies = player.audioVersions
    val enabled = copies != null && player.processingAudio == null
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled, onClickLabel = "Audio options",
        role = androidx.compose.ui.semantics.Role.Button) { options = true }.padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(description, Modifier.weight(1f).testTag("turn-input-counts"), color = KikuTheme.colors.inkMuted,
            fontSize = 12.sp, lineHeight = 16.sp)
        if (enabled) Text("Audio options", color = KikuTheme.colors.info, fontSize = 13.sp)
    }
    if (options && copies != null) PlaybackSheet(player, copies, true) { options = false }
}

@Composable
private fun PlaybackSheet(player: SessionPlayer, copies: AudioVersions, dual: Boolean, close: () -> Unit) {
    AudioOptionsDialog(copies, player.selectedAudio, BuildConfig.AUDIO_QUALITY,
        onSelect = { close(); player.selectAudio(it) },
        onCreate = { close(); player.cleanAudio(it) },
        onDismiss = close, dual = dual, listening = player.listening,
        onListen = { close(); player.listen(it) })
}

@Composable
internal fun AudioProgress(player: SessionPlayer) {
    val colors = KikuTheme.colors
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(player, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) player.cancelCleanup()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            player.cancelCleanup()
        }
    }
    val percent by player.cleanupProgress.collectAsState()
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        player.cleanupError?.let { Text(it, color = colors.error, fontSize = 12.sp, lineHeight = 16.sp) }
        val processing = player.processingAudio
        if (processing != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${processing.label} copy · ${percent ?: 0}%", Modifier.weight(1f), color = colors.ink)
                QuietTextAction("Cancel", player::cancelCleanup, Modifier.testTag("cancel-audio-cleanup"))
            }
            LinearProgressIndicator(progress = { (percent ?: 0) / 100f }, modifier = Modifier.fillMaxWidth(),
                color = colors.live, trackColor = colors.edge)
        } else if (player.selectedAudio != AudioVersion.ORIGINAL || player.listening != ListenTrack.BOTH) {
            val track = if (player.listening == ListenTrack.BOTH) "" else " · ${player.listening.label}"
            Text("Playing ${player.selectedAudio.label}$track", Modifier.testTag("playback-audio-version"),
                color = colors.inkMuted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun AudioOptionsDialog(
    copies: AudioVersions, selected: AudioVersion, canEnhance: Boolean,
    onSelect: (AudioVersion) -> Unit, onCreate: (AudioVersion) -> Unit, onDismiss: () -> Unit,
    dual: Boolean = copies.canRecoverRoom, listening: ListenTrack = ListenTrack.BOTH,
    onListen: ((ListenTrack) -> Unit)? = null
) {
    ActionListSheet(onDismiss) {
        val inset = Modifier.padding(horizontal = 20.dp, vertical = 5.dp)
        Text("Playback audio", inset, style = MaterialTheme.typography.titleLarge)
        if (dual) AudioDetail("Computer speakers reach the microphone through the room. Phone audio comes from " +
            "eligible apps on this phone. Line counts show recognized turns, not recording levels.")
        if (dual && onListen != null) {
            Column(Modifier.padding(horizontal = 14.dp).selectableGroup()) {
                for (track in ListenTrack.entries) {
                    QuietRadioOption(track.label, track == listening, { onListen(track) })
                }
            }
            ActionDivider()
            Text("Recording version", inset, style = MaterialTheme.typography.titleMedium)
        }
        RecordingChoices(copies, selected, onSelect)
        AudioDetail("Playback doesn’t change your transcript. For an on-device rerun, open Meeting actions → " +
            "Transcript versions → Run again from audio and choose a copy.")
        ActionDivider()
        if (copies.canRecoverRoom && copies.room == null) {
            SheetAction("Recover room speech", R.drawable.ic_mic, { onCreate(AudioVersion.ROOM) },
                Modifier.testTag("start-room-recovery"), caption = "Reduce phone speaker echo on a separate copy. " +
                    "Quiet words can still be missed.")
        }
        if (copies.cleaned == null) SheetAction("Reduce noise on a copy", R.drawable.ic_input_mix,
            { onCreate(AudioVersion.CLEANED) }, Modifier.testTag("start-audio-cleanup"))
        if (canEnhance && copies.enhanced == null) SheetAction("Enhance a copy · FRCRN", R.drawable.ic_device_audio,
            { onCreate(AudioVersion.ENHANCED) }, Modifier.testTag("start-audio-enhancement"),
            caption = "Runs offline and may take longer than standard cleanup.")
        AudioDetail("Copies use extra space. Keep this screen open until processing finishes.")
    }
}

@Composable
private fun RecordingChoices(
    copies: AudioVersions, selected: AudioVersion, onSelect: (AudioVersion) -> Unit
) {
    if (copies.communicationEffects) AudioDetail("Android call effects were requested and cannot be undone.")
    if (copies.legacyCapture) AudioDetail("Older recording. Any Android microphone effects are permanent.")
    Column(Modifier.padding(horizontal = 14.dp).selectableGroup()) {
        for (version in copies.available) {
            val detail = when {
                version == AudioVersion.ROOM -> "Reduced phone leakage on the mic · phone track unchanged"
                version == AudioVersion.ENHANCED -> "FRCRN · processed offline"
                version == AudioVersion.CLEANED && copies.personalMic && copies.useCleaned ->
                    "Personal mic · NearField may suppress other voices"
                version == AudioVersion.CLEANED -> "Standard noise suppression"
                else -> null
            }
            QuietRadioOption(version.label, version == selected, { onSelect(version) }, detail = detail)
        }
    }
}

@Composable
private fun AudioDetail(message: String) {
    Text(message, Modifier.padding(horizontal = 20.dp, vertical = 5.dp), color = KikuTheme.colors.inkMuted,
        style = MaterialTheme.typography.bodyMedium)
}
