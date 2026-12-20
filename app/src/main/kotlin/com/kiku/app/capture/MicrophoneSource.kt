// Platform boundaries catch OEM-thrown runtime exceptions and map them to named CaptureErrors; Error is not caught.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import com.kiku.core.Stream

/** Never fall back to irreversible communication processing unless the reader explicitly requested it. */
internal fun microphoneSources(communication: Boolean, unprocessed: Boolean): List<Int> = when {
    communication -> listOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
    unprocessed -> listOf(MediaRecorder.AudioSource.UNPROCESSED, MediaRecorder.AudioSource.VOICE_RECOGNITION)
    else -> listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION)
}

/**
 * The microphone stream (ADR-0002's *Me*). The communication preset is opt-in because Android may
 * permanently apply echo cancellation, noise suppression and automatic gain before we see any PCM.
 *
 * [recordContext] is the context the AudioRecord is attributed to; a `RecognitionService` passes the caller's
 * attribution source there and Kiku's own context as [permissionContext], so the mic use is blamed on the caller
 * (docs/design/android-api-contracts.md) while the permission check remains Kiku's own.
 *
 * The AudioRecord read runs on the caller's named capture thread; open/stop are called from the session's
 * lifecycle thread. Only one instance exists per session.
 */
class MicrophoneSource(
    private val recordContext: Context,
    private val permissionContext: Context = recordContext,
    microphoneInput: MicrophoneInput = MicrophoneInput.AUTOMATIC,
    private val communicationEffects: Boolean = false
) : PcmSource {

    override val stream: Stream = Stream.ME
    override var onPlatformStop: ((String) -> Unit)? = null

    private val route = MicrophoneRoute(permissionContext, microphoneInput)
    private var record: AudioRecord? = null

    override val silenced: Boolean
        get() = record?.activeRecordingConfiguration?.isClientSilenced == true

    override fun open() {
        if (permissionContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            throw CaptureSourceException(
                CaptureErrorCode.RECORD_AUDIO_PERMISSION,
                "RECORD_AUDIO is not granted; the Basic tier cannot start"
            )
        }
        val minBuffer = AudioRecord.getMinBufferSize(
            CaptureAudio.SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) {
            throw CaptureSourceException(
                CaptureErrorCode.MIC_UNAVAILABLE,
                "AudioRecord.getMinBufferSize returned $minBuffer"
            )
        }
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(CaptureAudio.SAMPLE_RATE_HZ)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val bufferBytes = CaptureAudio.recordBufferBytes(minBuffer)
        val unprocessed = try {
            permissionContext.getSystemService(AudioManager::class.java)
                ?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED).toBoolean()
        } catch (_: RuntimeException) {
            false
        }
        var failure: Exception? = null
        for (source in microphoneSources(communicationEffects, unprocessed)) {
            val created = try {
                AudioRecord.Builder()
                    .setContext(recordContext)
                    .setAudioSource(source)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferBytes)
                    .build()
            } catch (rejected: RuntimeException) {
                failure = rejected
                continue
            }
            if (created.state == AudioRecord.STATE_INITIALIZED) {
                record = created
                return
            }
            created.release()
        }
        throw CaptureSourceException(CaptureErrorCode.MIC_UNAVAILABLE, "Microphone could not be opened", failure)
    }

    override fun start() {
        val active = record ?: throw CaptureSourceException(CaptureErrorCode.MIC_UNAVAILABLE, "microphone not open")
        if (active.recordingState == AudioRecord.RECORDSTATE_RECORDING) return
        try {
            route.start(active) { active.startRecording() }
        } catch (failure: CaptureSourceException) {
            throw failure
        } catch (failure: Exception) {
            throw CaptureSourceException(
                CaptureErrorCode.MIC_UNAVAILABLE,
                "Microphone could not start",
                failure
            )
        }
    }

    override fun stop() {
        route.stop()
        val active = record ?: return
        if (active.recordingState != AudioRecord.RECORDSTATE_RECORDING) return
        runCatching { active.stop() }
    }

    override fun read(buffer: ShortArray): Int {
        val active = record ?: return -1
        return route.read(active) { active.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING) }
    }

    override fun close() {
        runCatching { route.close() }
        val active = record ?: return
        record = null
        runCatching { active.stop() }
        active.release()
    }
}
