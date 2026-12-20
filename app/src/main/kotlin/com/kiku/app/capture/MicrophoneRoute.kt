package com.kiku.app.capture

import android.content.Context
import android.media.AudioManager
import android.media.AudioRecord
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The single active microphone publishes only a generic device class. No paired-device APIs, scanning,
 * Bluetooth identifiers or extra runtime grants are needed to use Android’s existing audio endpoints.
 */
internal class MicrophoneRoute(context: Context, input: MicrophoneInput) {
    private val ports = AndroidInputPorts(context)
    private val route = InputRoute(input, ports, SystemClock::elapsedRealtime) { actual.value = it }

    fun start(record: AudioRecord, begin: () -> Unit) = checked {
        ports.record = record
        route.start {
            begin()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw InputUnavailable("Android did not start the microphone.")
            }
        }
    }

    /** Called only by KikuCapture-me. A route check must finish before the reader can append the block. */
    fun read(record: AudioRecord, block: () -> Int): Int = checked {
        check(record === ports.record)
        route.read(block)
    }

    fun stop() = route.stop()

    fun close() = route.close()

    @Suppress("SwallowedException") // OEM messages can expose headset identifiers; replace with safe errors.
    private inline fun <T> checked(action: () -> T): T = try {
        action()
    } catch (failure: InputUnavailable) {
        stop()
        throw CaptureSourceException(CaptureErrorCode.MIC_UNAVAILABLE, failure.message.orEmpty())
    } catch (_: RuntimeException) {
        // OEM exception messages can contain Bluetooth names or addresses. Do not surface the cause.
        stop()
        throw CaptureSourceException(CaptureErrorCode.MIC_UNAVAILABLE, "Android could not use the microphone.")
    }

    companion object {
        private val actual = MutableStateFlow<MicrophoneStatus?>(null)
        val current = actual.asStateFlow()
    }
}

private class AndroidInputPorts(context: Context) : InputPorts {
    private val audio by lazy { checkNotNull(context.getSystemService(AudioManager::class.java)) }
    lateinit var record: AudioRecord

    override val inputs: List<MicrophonePort>
        get() = audio.getDevices(AudioManager.GET_DEVICES_INPUTS).map { it.port() }

    override val outputs: List<MicrophonePort>
        get() = audio.availableCommunicationDevices.map { it.port() }

    override val communication: MicrophonePort?
        get() = audio.communicationDevice?.port()

    override val current: MicrophonePort?
        get() = try {
            record.routedDevice?.port()
        } catch (_: RuntimeException) {
            // Metadata is optional for Automatic. A strict selection treats an unknown route as a failure.
            null
        }

    override fun prefer(port: MicrophonePort): Boolean {
        val source = audio.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.port() == port }
            ?: return false
        return record.setPreferredDevice(source)
    }

    override fun request(port: MicrophonePort): Boolean {
        // Never take over an active call or change audio mode, speakerphone or media routing.
        if (audio.mode != AudioManager.MODE_NORMAL) return false
        val sink = audio.availableCommunicationDevices.firstOrNull { it.port() == port } ?: return false
        return audio.setCommunicationDevice(sink)
    }

    override fun clear() {
        try {
            audio.clearCommunicationDevice()
        } catch (_: RuntimeException) {
            // An audio service restart can remove the route. Recorder stop/release must still run.
        }
    }
}
