// Platform boundaries catch OEM-thrown runtime exceptions and map them to named CaptureErrors; Error is not caught.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.kiku.core.Stream

/**
 * The microphone stream (ADR-0002's *Me*). `VOICE_COMMUNICATION` is deliberate: it asks the platform for its
 * echo canceller, noise suppressor and gain control, which is the only AEC a meeting app can rely on when the
 * remote side is played through the same phone's speaker (ADR-0003, recording-ux §3).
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
    private val permissionContext: Context = recordContext
) : PcmSource {

    override val stream: Stream = Stream.ME
    override var onPlatformStop: ((String) -> Unit)? = null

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
        val bufferBytes = maxOf(minBuffer * 2, CaptureAudio.CHUNK_SAMPLES * CaptureAudio.BYTES_PER_SAMPLE * 5)
        val created = try {
            AudioRecord.Builder()
                .setContext(recordContext)
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .build()
        } catch (failure: Exception) {
            throw CaptureSourceException(
                CaptureErrorCode.MIC_UNAVAILABLE,
                "AudioRecord could not be created: ${failure.message}",
                failure
            )
        }
        if (created.state != AudioRecord.STATE_INITIALIZED) {
            created.release()
            throw CaptureSourceException(CaptureErrorCode.MIC_UNAVAILABLE, "AudioRecord is not initialised")
        }
        record = created
    }

    override fun start() {
        val active = record ?: throw CaptureSourceException(CaptureErrorCode.MIC_UNAVAILABLE, "microphone not open")
        if (active.recordingState == AudioRecord.RECORDSTATE_RECORDING) return
        try {
            active.startRecording()
        } catch (failure: Exception) {
            throw CaptureSourceException(
                CaptureErrorCode.MIC_UNAVAILABLE,
                "microphone could not start: ${failure.message}",
                failure
            )
        }
    }

    override fun stop() {
        val active = record ?: return
        if (active.recordingState != AudioRecord.RECORDSTATE_RECORDING) return
        runCatching { active.stop() }
    }

    override fun read(buffer: ShortArray): Int {
        val active = record ?: return -1
        return active.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
    }

    override fun close() {
        val active = record ?: return
        record = null
        runCatching { active.stop() }
        active.release()
    }
}
