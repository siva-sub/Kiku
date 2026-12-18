// Platform boundaries catch OEM-thrown runtime exceptions and map them to named CaptureErrors; Error is not caught.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.platform.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.media.MediaRecorder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.kiku.app.capture.CaptureAudio
import com.kiku.app.capture.CaptureErrorCode
import com.kiku.app.capture.CaptureLog
import com.kiku.app.capture.CaptureSourceException
import com.kiku.app.capture.PcmSource
import com.kiku.core.Stream
import rikka.shizuku.Shizuku
import java.io.FileInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The Privileged tier's remote stream: a shell-UID `AudioRecord(VOICE_DOWNLINK)` in the Shizuku user
 * service, writing PCM into a pipe this app reads. The microphone stream still comes from
 * [com.kiku.app.capture.MicrophoneSource]; this source only replaces *Them*.
 *
 * Liveness is checked before and during capture. A dead binder is a reported `shizuku-died` stop, never a
 * fallback to the microphone tier. VoIP playback capture (hidden AudioPolicy) is not implemented and
 * [ShizukuCaptureSupport] says so.
 */
class ShizukuRemoteSource(private val context: Context) : PcmSource {

    override val stream: Stream = Stream.THEM
    override var onPlatformStop: ((String) -> Unit)? = null

    private var service: IRemoteAudioCapture? = null
    private var connection: ServiceConnection? = null
    private var readEnd: ParcelFileDescriptor? = null
    private var input: FileInputStream? = null
    private var deathRecipient: IBinder.DeathRecipient? = null
    private var stopReported = false

    override val silenced: Boolean
        get() = runCatching { service?.isSilenced == true }.getOrDefault(false)

    override fun open() {
        when (val status = ShizukuCaptureSupport.status()) {
            is ShizukuStatus.Ready -> CaptureLog.shizukuStatus(
                "READY version=${status.shizukuVersion} uid=${status.shellUid} " +
                    "telephonyDownlink=${status.capturesTelephonyDownlink} voipPlayback=false uplink=false"
            )
            is ShizukuStatus.PermissionRequired -> throw CaptureSourceException(
                CaptureErrorCode.SHIZUKU_PERMISSION,
                status.reason
            )
            is ShizukuStatus.Unavailable -> throw CaptureSourceException(
                CaptureErrorCode.TIER_UNAVAILABLE,
                status.reason
            )
        }
        val latch = CountDownLatch(1)
        val serviceConnection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder?) {
                if (binder == null) {
                    latch.countDown()
                    return
                }
                val remote = IRemoteAudioCapture.Stub.asInterface(binder)
                service = remote
                linkDeath(binder)
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) {
                handleShellGone("shizuku-died")
                latch.countDown()
            }
        }
        connection = serviceConnection
        try {
            Shizuku.bindUserService(ShizukuCaptureSupport.userServiceArgs(context), serviceConnection)
        } catch (failure: Exception) {
            unbind()
            throw CaptureSourceException(
                CaptureErrorCode.SHIZUKU_UNAVAILABLE,
                "could not bind the shell service: ${failure.message}",
                failure
            )
        }
        if (!latch.await(BIND_TIMEOUT_SECONDS, TimeUnit.SECONDS) || service == null) {
            unbind()
            throw CaptureSourceException(CaptureErrorCode.SHIZUKU_UNAVAILABLE, "the shell service did not connect")
        }
    }

    override fun start() {
        val remote = service ?: throw CaptureSourceException(
            CaptureErrorCode.SHIZUKU_DIED,
            "the shell service is not connected"
        )
        stopInput()
        val pipe = ParcelFileDescriptor.createPipe()
        val read = pipe[0]
        val write = pipe[1]
        val started = try {
            remote.start(
                write,
                MediaRecorder.AudioSource.VOICE_DOWNLINK,
                CaptureAudio.SAMPLE_RATE_HZ,
                CHANNEL_COUNT
            )
        } catch (failure: Exception) {
            read.close()
            throw CaptureSourceException(
                CaptureErrorCode.SHIZUKU_DIED,
                "the shell service could not start: ${failure.message}",
                failure
            )
        } finally {
            runCatching { write.close() }
        }
        if (!started) {
            read.close()
            val reason = runCatching { remote.lastError() }.getOrDefault("")
            throw CaptureSourceException(
                CaptureErrorCode.SHIZUKU_UNAVAILABLE,
                reason.ifBlank { "the shell service refused VOICE_DOWNLINK" }
            )
        }
        stopReported = false
        readEnd = read
        input = FileInputStream(read.fileDescriptor)
        CaptureLog.shizukuStatus(
            "CAPTURE source=VOICE_DOWNLINK uid=shell telephonyDownlink=true voipPlayback=false uplink=false"
        )
    }

    override fun stop() {
        runCatching { service?.stop() }
        stopInput()
    }

    override fun read(buffer: ShortArray): Int {
        val stream = input ?: return -1
        val bytes = ByteArray(buffer.size * BYTES_PER_SAMPLE)
        var read = 0
        try {
            while (read < bytes.size) {
                val count = stream.read(bytes, read, bytes.size - read)
                if (count < 0) break
                read += count
            }
        } catch (failure: Exception) {
            reportGone("shizuku-pipe-error: ${failure.message ?: failure.javaClass.simpleName}")
            return -1
        }
        if (read <= 0) {
            val reason = runCatching { service?.lastError() }.getOrNull()
            reportGone(if (reason.isNullOrBlank()) "shizuku-eof" else "shizuku: $reason")
            return -1
        }
        val samples = read / BYTES_PER_SAMPLE
        for (i in 0 until samples) {
            val low = bytes[i * 2].toInt() and 0xFF
            val high = bytes[i * 2 + 1].toInt()
            buffer[i] = ((high shl 8) or low).toShort()
        }
        return samples
    }

    override fun close() {
        stop()
        val recipient = deathRecipient
        val binder = service?.asBinder()
        deathRecipient = null
        if (recipient != null && binder != null) runCatching { binder.unlinkToDeath(recipient, 0) }
        service = null
        unbind()
    }

    private fun linkDeath(binder: IBinder) {
        val recipient = IBinder.DeathRecipient { handleShellGone("shizuku-died") }
        deathRecipient = recipient
        runCatching { binder.linkToDeath(recipient, 0) }.onFailure {
            handleShellGone("shizuku-death-unwatchable")
        }
    }

    private fun handleShellGone(reason: String) {
        stopInput()
        service = null
        reportGone(reason)
    }

    private fun reportGone(reason: String) {
        if (stopReported) return
        stopReported = true
        CaptureLog.shizukuStatus("STOPPED reason=$reason")
        onPlatformStop?.invoke(reason)
    }

    private fun stopInput() {
        runCatching { input?.close() }
        input = null
        runCatching { readEnd?.close() }
        readEnd = null
    }

    private fun unbind() {
        val serviceConnection = connection
        connection = null
        if (serviceConnection != null) {
            runCatching {
                Shizuku.unbindUserService(ShizukuCaptureSupport.userServiceArgs(context), serviceConnection, false)
            }
        }
    }

    private companion object {
        const val CHANNEL_COUNT = 1
        const val BYTES_PER_SAMPLE = 2
        const val BIND_TIMEOUT_SECONDS = 10L
    }
}
