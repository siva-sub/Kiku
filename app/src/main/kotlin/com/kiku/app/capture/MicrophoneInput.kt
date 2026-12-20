package com.kiku.app.capture

import android.content.SharedPreferences
import android.media.AudioDeviceInfo

/** Only the input category is saved. Android port IDs are transient and device names can be personal. */
enum class MicrophoneInput(val label: String) {
    AUTOMATIC("Automatic"),
    BUILT_IN("Built-in microphone"),
    BLUETOOTH("Bluetooth headset"),
    EXTERNAL("Wired, USB or line input"),
    UNAVAILABLE("Choose a microphone");

    internal fun save(preferences: SharedPreferences) {
        preferences.edit().putString(KEY, name).apply()
    }

    companion object {
        private const val KEY = "microphone-input"

        internal fun load(preferences: SharedPreferences): MicrophoneInput = try {
            decode(preferences.getString(KEY, null))
        } catch (_: ClassCastException) {
            UNAVAILABLE
        }

        internal fun decode(value: String?): MicrophoneInput = when (value) {
            null -> AUTOMATIC
            else -> entries.firstOrNull { it.name == value } ?: UNAVAILABLE
        }
    }
}

/** No product name, address, audio or stable hardware identifier enters capture state or diagnostics. */
internal data class MicrophonePort(val id: Int, val type: Int) {
    val input: MicrophoneInput?
        get() = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> MicrophoneInput.BUILT_IN
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> MicrophoneInput.BLUETOOTH
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY,
            AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL -> MicrophoneInput.EXTERNAL
            else -> null
        }

    val label: String
        get() = when (type) {
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headset"
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB microphone"
            AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL -> "Line input"
            AudioDeviceInfo.TYPE_BLE_HEADSET -> "Bluetooth LE headset"
            else -> input?.label ?: "Other Android input"
        }
}

internal fun AudioDeviceInfo.port() = MicrophonePort(id, type)

/** With two active headsets only an existing Android selection is unambiguous. A2DP is output only. */
internal fun List<MicrophonePort>.headset(current: MicrophonePort?): MicrophonePort? {
    val choices = filter { it.input == MicrophoneInput.BLUETOOTH }
    return choices.firstOrNull { it == current } ?: choices.singleOrNull()
}

/** A headset sink can be available before Android creates its recording port. */
internal fun microphoneChoices(
    inputs: List<MicrophonePort>,
    outputs: List<MicrophonePort>,
    current: MicrophonePort?
): Map<MicrophoneInput, String> = buildMap {
    inputs.firstOrNull { it.input == MicrophoneInput.BUILT_IN }?.let { put(MicrophoneInput.BUILT_IN, it.label) }
    inputs.singleOrNull { it.input == MicrophoneInput.EXTERNAL }?.let { put(MicrophoneInput.EXTERNAL, it.label) }
    outputs.headset(current)?.let { sink ->
        // Zero is valid until SCO connects. Multiple matching sources cannot be pinned safely.
        if (inputs.count { it.type == sink.type } <= 1) put(MicrophoneInput.BLUETOOTH, sink.label)
    }
}
