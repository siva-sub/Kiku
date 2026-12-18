// Platform boundaries catch OEM-thrown runtime exceptions and map them to named CaptureErrors; Error is not caught.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.platform.shizuku

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Binder
import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import java.io.FileOutputStream
import kotlin.system.exitProcess

/**
 * Runs inside the shell process Shizuku starts. The app never holds CAPTURE_AUDIO_OUTPUT; this class does, in
 * the shell UID, and records `VOICE_DOWNLINK` (the other side of a telephony call) into the pipe the app reads.
 *
 * The technique is the shell-UID AudioRecord one described in ADR-0003 (read from ShizuCallRecorder's approach,
 * reimplemented here): clear the caller identity/work source so the audio framework attributes the record to the
 * shell process, ask AudioRecord for the platform source, and fall back to the legacy constructor on OEMs where
 * the Builder path is broken.
 *
 * Kept for R8 and instantiated by Shizuku via the no-arg and Context constructors.
 */
@Keep
class RemoteAudioCaptureService : IRemoteAudioCapture.Stub {

    @Keep
    constructor() : this(null)

    @Keep
    constructor(context: Context?) {
        this.shellContext = context
    }

    private val shellContext: Context?

    @Volatile
    private var record: AudioRecord? = null

    @Volatile
    private var output: FileOutputStream? = null

    @Volatile
    private var worker: Thread? = null

    @Volatile
    private var running = false

    @Volatile
    private var lastErrorMessage = ""

    override fun start(
        sink: ParcelFileDescriptor,
        audioSource: Int,
        sampleRate: Int,
        channelCount: Int
    ): Boolean = withShellIdentity {
        stopInternal()
        if (channelCount != 1) {
            lastErrorMessage = "only mono shell capture is supported"
            return@withShellIdentity false
        }
        try {
            val active = createRecord(audioSource, sampleRate)
            val stream = FileOutputStream(sink.fileDescriptor)
            active.startRecording()
            record = active
            output = stream
            lastErrorMessage = ""
            running = true
            val thread = Thread({ readLoop(active, stream) }, "KikuShizukuCapture")
            thread.isDaemon = true
            worker = thread
            thread.start()
            true
        } catch (failure: Exception) {
            lastErrorMessage = failure.message ?: failure.javaClass.simpleName
            stopInternal()
            false
        }
    }

    override fun stop() = withShellIdentity { stopInternal() }

    override fun isSilenced(): Boolean =
        record?.activeRecordingConfiguration?.isClientSilenced == true

    override fun lastError(): String = lastErrorMessage

    override fun destroy() {
        stop()
        exitProcess(0)
    }

    private fun readLoop(active: AudioRecord, stream: FileOutputStream) {
        val buffer = ShortArray(CHUNK_SAMPLES)
        val bytes = ByteArray(CHUNK_SAMPLES * BYTES_PER_SAMPLE)
        while (running) {
            val read = readChunk(active, buffer)
            if (read == 0) Thread.sleep(READ_RETRY_MS)
            val wrote = read > 0 && writeChunk(stream, bytes, buffer, read)
            if (read < 0 || (read > 0 && !wrote)) running = false
        }
    }

    private fun readChunk(active: AudioRecord, buffer: ShortArray): Int = try {
        val read = active.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
        if (read < 0) lastErrorMessage = "AudioRecord read returned $read"
        read
    } catch (failure: Exception) {
        lastErrorMessage = failure.message ?: failure.javaClass.simpleName
        -1
    }

    private fun writeChunk(stream: FileOutputStream, bytes: ByteArray, buffer: ShortArray, count: Int): Boolean {
        for (i in 0 until count) {
            val value = buffer[i].toInt()
            bytes[i * 2] = (value and 0xFF).toByte()
            bytes[i * 2 + 1] = ((value shr 8) and 0xFF).toByte()
        }
        return try {
            stream.write(bytes, 0, count * BYTES_PER_SAMPLE)
            true
        } catch (failure: Exception) {
            lastErrorMessage = "pipe closed: ${failure.message ?: failure.javaClass.simpleName}"
            false
        }
    }

    @SuppressLint("MissingPermission", "DEPRECATION")
    private fun createRecord(audioSource: Int, sampleRate: Int): AudioRecord {
        val minBuffer = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) error("getMinBufferSize returned $minBuffer")
        val bufferBytes = maxOf(minBuffer * 2, CHUNK_SAMPLES * BYTES_PER_SAMPLE * 5)
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val builder = AudioRecord.Builder()
            .setAudioSource(audioSource)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferBytes)
            .setPrivacySensitive(false)
        shellContext?.let { builder.setContext(it) }
        val created = runCatching { builder.build() }.getOrElse {
            AudioRecord(
                audioSource,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes
            )
        }
        if (created.state != AudioRecord.STATE_INITIALIZED) {
            created.release()
            error("AudioRecord is not initialised for source $audioSource")
        }
        return created
    }

    private fun stopInternal() {
        running = false
        val active = record
        record = null
        runCatching { active?.stop() }
        runCatching { active?.release() }
        val stream = output
        output = null
        runCatching { stream?.close() }
        val thread = worker
        worker = null
        if (thread != null && thread !== Thread.currentThread()) thread.join(STOP_TIMEOUT_MS)
    }

    private inline fun <T> withShellIdentity(block: () -> T): T {
        val identity = Binder.clearCallingIdentity()
        val workSource = Binder.clearCallingWorkSource()
        return try {
            block()
        } finally {
            Binder.restoreCallingWorkSource(workSource)
            Binder.restoreCallingIdentity(identity)
        }
    }

    private companion object {
        const val CHUNK_SAMPLES = 320
        const val BYTES_PER_SAMPLE = 2
        const val READ_RETRY_MS = 2L
        const val STOP_TIMEOUT_MS = 2_000L
    }
}
