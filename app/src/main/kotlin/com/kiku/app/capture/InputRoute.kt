package com.kiku.app.capture

/** [outputs] contains communication sinks only. Their source port IDs need not match their sink IDs. */
internal interface InputPorts {
    val inputs: List<MicrophonePort>
    val outputs: List<MicrophonePort>
    val communication: MicrophonePort?
    val current: MicrophonePort?
    fun prefer(port: MicrophonePort): Boolean
    fun request(port: MicrophonePort): Boolean
    fun clear()
}

internal class InputUnavailable(message: String) : Exception(message)

/**
 * A single recorder, from prepare through close. Pause cancels a pending Bluetooth start, but does not
 * forget the verified input: resume cannot pick up an unrelated device plugged in during a pause.
 * The lifecycle thread serializes start/stop with the deferred start, never with the blocking PCM read.
 */
internal class InputRoute(
    private val input: MicrophoneInput,
    private val ports: InputPorts,
    private val nowMs: () -> Long,
    private val report: (MicrophoneStatus?) -> Unit
) {
    private var pinned: MicrophonePort? = null
    private var pending: (() -> Unit)? = null
    private var target: MicrophonePort? = null
    private var requested = false
    private var verifyBy = 0L
    private var lastReported: MicrophonePort? = null
    private var deadline = 0L
    private var nextCheck = 0L
    private var active = false
    private var closed = false
    @Volatile private var verified = false

    @Synchronized
    fun start(startRecording: () -> Unit) {
        check(!closed && !active)
        when (input) {
            MicrophoneInput.UNAVAILABLE -> throw InputUnavailable("Choose a microphone in Recording settings.")
            MicrophoneInput.AUTOMATIC -> startRecording()
            MicrophoneInput.BLUETOOTH -> connect(startRecording)
            else -> {
                preferInput()
                startRecording()
            }
        }
        active = true
        verifyBy = nowMs() + VERIFY_TIMEOUT_MS
        report(MicrophoneStatus(input))
    }

    private fun connect(startRecording: () -> Unit) {
        val current = ports.communication
        val chosen = ports.outputs.headset(current)?.takeIf { target == null || target == it }
            ?: throw InputUnavailable(if (target != null) "Reconnect the original Bluetooth headset or stop and save."
                else "Connect one Bluetooth headset with call audio enabled, then retry.")
        val now = nowMs()
        if (chosen != current) {
            if (!ports.request(chosen)) throw InputUnavailable("Android could not switch to the Bluetooth headset.")
            requested = true
        }
        target = chosen
        pending = startRecording
        nextCheck = now
        deadline = now + CONNECT_TIMEOUT_MS
    }

    private fun preferInput(): Boolean {
        val choices = ports.inputs.filter { it.input == input && (target == null || it.type == target?.type) }
        // Some phones publish the communication sink first and its microphone in a later device callback.
        if (choices.isEmpty() && input == MicrophoneInput.BLUETOOTH) return false
        val chosen = when {
            pinned != null -> choices.firstOrNull { it == pinned }
            input == MicrophoneInput.BUILT_IN -> choices.firstOrNull()
            else -> choices.singleOrNull()
        } ?: throw InputUnavailable("${input.label} unavailable. Check the connection and choose one microphone.")
        if (!ports.prefer(chosen)) throw InputUnavailable("Android rejected the selected ${chosen.label}.")
        pinned = chosen
        return true
    }

    /**
     * Runs only on KikuCapture-me. A zero read uses the reader’s existing cancellable retry, without
     * blocking prepare on an asynchronous headset negotiation. Never admit an unverified block to tape.
     */
    fun read(block: () -> Int): Int {
        if (!ready()) return 0
        val strict = input != MicrophoneInput.AUTOMATIC
        val before = if (strict) ports.current else null
        if (strict && (verified || before != null)) verify(before)
        val count = block()
        return synchronized(this) {
            if (!active) return 0
            if (count < 0) return count
            val actual = ports.current
            if (strict && !confirmed(before, actual)) return 0
            if (count > 0) publish(actual)
            count
        }
    }

    /** Some devices report a stable SCO source ID even when the active communication sink changes. */
    private fun confirmed(before: MicrophonePort?, actual: MicrophonePort?): Boolean {
        if (target != null && ports.communication != target) {
            throw InputUnavailable("Bluetooth headset changed. Reconnect the original headset or stop and save.")
        }
        // A new recorder may need a few reads before Android reports its route. Never save those reads.
        if (!verified && actual == null && nowMs() < verifyBy) return false
        verify(actual)
        return before != null
    }

    private fun publish(actual: MicrophonePort?) {
        if (verified && actual == lastReported) return
        verified = true
        lastReported = actual
        report(MicrophoneStatus(input, actual?.label, pending = false))
    }

    private fun verify(actual: MicrophonePort?) {
        if (actual != null && pinned == actual) return
        val source = actual?.label ?: "an unknown input"
        throw InputUnavailable("Expected ${input.label}, but Android reported $source. Check the connection.")
    }

    @Synchronized
    private fun ready(): Boolean {
        if (!active) return false
        val begin = pending ?: return true
        val now = nowMs()
        if (now >= deadline) {
            stop()
            throw InputUnavailable("Bluetooth headset did not connect. Check call audio and try again.")
        }
        if (now < nextCheck) return false
        nextCheck = now + CHECK_INTERVAL_MS
        if (ports.communication != target || !preferInput()) return false
        begin()
        pending = null
        verifyBy = nowMs() + VERIFY_TIMEOUT_MS
        return true
    }

    @Synchronized
    fun stop() {
        active = false
        verified = false
        pending = null
        // Keep the selected Bluetooth sink pinned across mute and pause, like the source port.
        report(null)
        if (requested) {
            // Release our own request back to Android. Re-selecting a stale speaker would override user changes.
            ports.clear()
            requested = false
        }
    }

    @Synchronized
    fun close() {
        closed = true
        stop()
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val VERIFY_TIMEOUT_MS = 500L
        const val CHECK_INTERVAL_MS = 50L
    }
}
