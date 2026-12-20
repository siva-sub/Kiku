package com.kiku.app.capture

/** Only a generic input label may leave the recorder. No device IDs, names or addresses. */
internal data class MicrophoneStatus(
    val requested: MicrophoneInput,
    val actual: String? = null,
    val pending: Boolean = true
) {
    val line: String get() = when {
        pending && requested == MicrophoneInput.BLUETOOTH -> "Mic · Connecting Bluetooth headset…"
        pending -> "Mic · Checking ${requested.label}…"
        actual == null -> "Mic · Automatic · Android did not report an input"
        requested == MicrophoneInput.AUTOMATIC -> "Mic · $actual · Automatic"
        else -> "Mic · $actual · Verified"
    }
}
