package com.kiku.app.ui.settings

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kiku.app.capture.MicrophoneInput
import com.kiku.app.capture.MicrophoneRoute
import com.kiku.app.capture.microphoneChoices
import com.kiku.app.capture.port
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietRadioOption
import com.kiku.app.ui.components.QuietRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** The setup row changes the next request only. Actual capture is reported by AudioRecord. */
@Composable
internal fun MeetingMicChoice(enabled: Boolean, modifier: Modifier = Modifier) {
    var expanded by remember(enabled) { mutableStateOf(false) }
    MicrophonePicker(active = !enabled, compact = true, modifier = modifier, expanded = expanded) {
        expanded = !expanded
    }
}

@Composable
internal fun MicrophoneInputSettings(active: Boolean) {
    SettingsHeading("Meeting microphone", caption = "The recorder confirms the actual input after starting.")
    SettingsCard { MicrophonePicker(active) }
}

/** A meeting freezes the saved category at prepare. Plugging in a device never changes that choice. */
@Composable
private fun MicrophonePicker(
    active: Boolean, compact: Boolean = false, modifier: Modifier = Modifier,
    expanded: Boolean = true, toggle: () -> Unit = {}
) {
    val context = LocalContext.current.applicationContext
    val preferences = remember(context) { context.getSharedPreferences("kiku.settings", Context.MODE_PRIVATE) }
    var selected by remember(preferences) { mutableStateOf(MicrophoneInput.load(preferences)) }
    val choices by remember(context) { microphoneDevices(context) }.collectAsStateWithLifecycle(initialValue = null)
    val actual by MicrophoneRoute.current.collectAsStateWithLifecycle()
    val missing = choices?.let { selected != MicrophoneInput.AUTOMATIC && selected !in it } == true
    if (compact) {
        QuietRow(title = "Meeting microphone", modifier = modifier.testTag("now-microphone"),
            detail = if (missing) "${selected.label} · unavailable" else "Requested: ${selected.label}",
            onClick = if (active) null else toggle) {
            if (!active) Text(if (expanded) "Done" else "Change", color = KikuTheme.colors.info, fontSize = 14.sp)
        }
    }
    if (!expanded) return
    Column(Modifier.selectableGroup().testTag("microphone-input")) {
        MicrophoneOptions(selected, choices.orEmpty(), active) {
            it.save(preferences)
            selected = it
            if (compact) toggle()
        }
        val colors = KikuTheme.colors
        if (active) {
            Text(actual?.line ?: "Microphone inactive", color = colors.ink, fontSize = 14.sp)
        } else if (missing) {
            Text("Connect the selected input or choose another before recording.",
                color = colors.warn, fontSize = 13.sp)
        }
        if (selected == MicrophoneInput.BLUETOOTH) {
            Text("Enable call audio for one headset. Android may also route call sound to it.",
                color = colors.inkMuted, fontSize = 13.sp)
        }
        Text("Only Automatic can switch inputs. Losing a selected mic pauses recording. " +
            "Reconnect it to resume, or stop and save.", color = colors.inkMuted, fontSize = 13.sp)
    }
}

@Composable
private fun MicrophoneOptions(
    selected: MicrophoneInput, choices: Map<MicrophoneInput, String>, active: Boolean,
    select: (MicrophoneInput) -> Unit
) {
    MicrophoneInput.entries.filterNot { it == MicrophoneInput.UNAVAILABLE }.forEach { input ->
        val available = input == MicrophoneInput.AUTOMATIC || input in choices
        QuietRadioOption(
            label = input.label, selected = selected == input, enabled = !active && available,
            detail = input.detail(choices[input]), onSelect = { select(input) },
            modifier = Modifier.testTag("microphone-${input.name}")
        )
    }
}

private fun MicrophoneInput.detail(connected: String?): String? = when (this) {
    MicrophoneInput.AUTOMATIC -> "Follow Android’s input, including headset changes."
    MicrophoneInput.BUILT_IN -> if (connected == null) "Not available" else "Keep using the phone mic."
    MicrophoneInput.EXTERNAL -> connected ?: "Connect one wired, USB or line input."
    MicrophoneInput.BLUETOOTH -> connected ?: "Connect one headset with call audio enabled."
    MicrophoneInput.UNAVAILABLE -> null
}

/** Callbacks only invalidate the list. Enumeration and registration run off the UI thread while visible. */
private fun microphoneDevices(context: Context): Flow<Map<MicrophoneInput, String>> = callbackFlow {
    val audio = checkNotNull(context.getSystemService(AudioManager::class.java))
    val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) { trySend(audio) }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) { trySend(audio) }
    }
    val route = AudioManager.OnCommunicationDeviceChangedListener { trySend(audio) }
    audio.registerAudioDeviceCallback(devices, null)
    try {
        val observing = try {
            audio.addOnCommunicationDeviceChangedListener(context.mainExecutor, route)
            true
        } catch (_: RuntimeException) {
            false
        }
        trySend(audio)
        awaitClose { if (observing) audio.removeOnCommunicationDeviceChangedListener(route) }
    } finally {
        audio.unregisterAudioDeviceCallback(devices)
    }
}.conflate().map { audio ->
    val inputs = audio.getDevices(AudioManager.GET_DEVICES_INPUTS).map { it.port() }
    try {
        val sinks = audio.availableCommunicationDevices.map { it.port() }
        microphoneChoices(inputs, sinks, audio.communicationDevice?.port())
    } catch (_: RuntimeException) {
        // A device policy blocking communication routes must not hide the wired and built-in microphones.
        microphoneChoices(inputs, emptyList(), null)
    }
}.catch { failure ->
    if (failure !is RuntimeException) throw failure
    emit(emptyMap())
}.flowOn(Dispatchers.IO)
