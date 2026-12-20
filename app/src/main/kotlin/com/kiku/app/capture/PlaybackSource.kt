// Platform boundaries catch OEM-thrown runtime exceptions and map them to named CaptureErrors; Error is not caught.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.kiku.core.ResolvedCaptureScope
import com.kiku.core.Stream

/**
 * The Basic+playback tier: the platform's `AudioPlaybackCapture` after one MediaProjection consent (ADR-0003).
 *
 * Only `USAGE_MEDIA`, `USAGE_GAME` and `USAGE_UNKNOWN` from apps whose capture policy allows it are audible;
 * voice-communication audio is system-only. This tier must never claim it captures calls, and the privileged
 * telephony-downlink tier does not make VoIP capture true either (ADR-0030).
 *
 * The consent token is single-use: [grant] is consumed once, and `getMediaProjection()` is called once per
 * session. `MediaProjection.Callback.onStop` is mandatory and is how a locked screen / status-bar chip becomes a
 * reported [onPlatformStop] instead of an unexplained silent stream.
 *
 * [scope] is frozen by the visible activity. A selected scope is re-verified against the current `PackageManager`
 * before the grant is consumed, so an uninstall/reinstall cannot silently capture the replacement app's audio.
 * While the source is open, [SelectedUidScopeMonitor] watches only the selected packages; a UID change or removal
 * stops the remote stream with a content-free reason instead of widening back to every eligible player.
 */
class PlaybackSource(
    private val context: Context,
    private val grant: ProjectionGrant,
    private val usages: IntArray = DEFAULT_USAGES,
    private val scope: ResolvedCaptureScope = ResolvedCaptureScope.AllEligible,
    private val uidLookup: AppUidLookup = AndroidAppUidLookup(context)
) : PcmSource {

    override val stream: Stream = Stream.THEM
    override var onPlatformStop: ((String) -> Unit)? = null

    private var record: AudioRecord? = null
    private var projection: MediaProjection? = null
    private val rules = PlaybackCaptureRules.of(scope, usages.toList())
    private var callback: MediaProjection.Callback? = null
    private var scopeMonitor: SelectedUidScopeMonitor? = null
    private var openedAtMs = 0L
    private var started = false
    private var closing = false
    private var stopLogged = false

    override val silenced: Boolean
        get() = record?.activeRecordingConfiguration?.isClientSilenced == true

    override fun open() {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw CaptureSourceException(
                CaptureErrorCode.RECORD_AUDIO_PERMISSION,
                "RECORD_AUDIO is required for playback capture"
            )
        }
        CaptureScopeResolver.verify(scope, uidLookup)?.let { error ->
            throw CaptureSourceException(error.code, error.message)
        }
        if (!grant.consume()) {
            throw CaptureSourceException(
                CaptureErrorCode.PROJECTION_ALREADY_USED,
                "MediaProjection consent is single-use; request a fresh consent"
            )
        }
        val manager = context.getSystemService(MediaProjectionManager::class.java)
            ?: throw CaptureSourceException(CaptureErrorCode.PROJECTION_DENIED, "no MediaProjectionManager")
        val active = try {
            manager.getMediaProjection(grant.resultCode, grant.data)
        } catch (failure: SecurityException) {
            throw CaptureSourceException(
                CaptureErrorCode.PROJECTION_DENIED,
                "MediaProjection was refused or the token was already used: ${failure.message}",
                failure
            )
        } ?: throw CaptureSourceException(CaptureErrorCode.PROJECTION_DENIED, "MediaProjection was null")
        projection = active
        val stopCallback = object : MediaProjection.Callback() {
            override fun onStop() {
                if (closing) return
                CaptureLog.playbackStopped("projection-stopped", elapsedSeconds())
                stopLogged = true
                onPlatformStop?.invoke("projection-stopped")
            }
        }
        callback = stopCallback
        active.registerCallback(stopCallback, Handler(Looper.getMainLooper()))
        record = createRecord(active)
        (scope as? ResolvedCaptureScope.SelectedApps)?.let { selected ->
            // The frozen UID was verified before the grant was consumed. A later uninstall/reinstall can still
            // change it, so the selected filter is watched only while this source is open.
            scopeMonitor = SelectedUidScopeMonitor(context, uidLookup, selected.apps) { reason ->
                onPlatformStop?.invoke(reason)
            }.also { it.start() }
        }
        openedAtMs = SystemClock.elapsedRealtime()
        CaptureLog.playbackStarted(usageNames(), rules.uidCount)
    }

    override fun start() {
        val active = record ?: throw CaptureSourceException(
            CaptureErrorCode.TIER_UNAVAILABLE,
            "playback capture is not open"
        )
        try {
            active.startRecording()
            started = true
        } catch (failure: SecurityException) {
            throw CaptureSourceException(
                CaptureErrorCode.PROJECTION_DENIED,
                "playback could not start: ${failure.message}",
                failure
            )
        }
    }

    override fun stop() {
        val active = record ?: return
        if (active.recordingState == AudioRecord.RECORDSTATE_RECORDING) runCatching { active.stop() }
    }

    override fun read(buffer: ShortArray): Int {
        val active = record ?: return -1
        return active.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
    }

    override fun close() {
        if (closing) return
        closing = true
        scopeMonitor?.stop()
        scopeMonitor = null
        val active = record
        record = null
        runCatching { active?.stop() }
        runCatching { active?.release() }
        val projectionToStop = projection
        projection = null
        val registered = callback
        callback = null
        if (registered != null) runCatching { projectionToStop?.unregisterCallback(registered) }
        runCatching { projectionToStop?.stop() }
        if (started && !stopLogged) {
            stopLogged = true
            CaptureLog.playbackStopped("session-stop", elapsedSeconds())
        }
    }

    private fun createRecord(active: MediaProjection): AudioRecord {
        val config = AudioPlaybackCaptureConfiguration.Builder(active).apply {
            rules.usages.forEach { addMatchingUsage(it) }
            // Repeated addMatchingUid calls are OR; exclusion is never mixed in (ADR-0030).
            rules.uids.forEach { addMatchingUid(it) }
        }.build()
        val minBuffer = playbackMinBuffer()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(CaptureAudio.SAMPLE_RATE_HZ)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val bufferBytes = CaptureAudio.recordBufferBytes(minBuffer)
        val created = try {
            AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .setAudioPlaybackCaptureConfig(config)
                .build()
        } catch (failure: SecurityException) {
            throw CaptureSourceException(CaptureErrorCode.RECORD_AUDIO_PERMISSION,
                "Android revoked playback capture access", failure)
        } catch (failure: Exception) {
            CaptureLog.playbackError("AudioRecord creation failed: ${failure.message}")
            throw CaptureSourceException(
                CaptureErrorCode.TIER_UNAVAILABLE,
                "playback AudioRecord could not be created: ${failure.message}",
                failure
            )
        }
        return requireInitialized(created)
    }

    private fun requireInitialized(created: AudioRecord): AudioRecord {
        if (created.state != AudioRecord.STATE_INITIALIZED) {
            created.release()
            throw CaptureSourceException(CaptureErrorCode.TIER_UNAVAILABLE, "playback AudioRecord is not initialised")
        }
        return created
    }

    private fun playbackMinBuffer(): Int {
        val minBuffer = AudioRecord.getMinBufferSize(
            CaptureAudio.SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) {
            throw CaptureSourceException(
                CaptureErrorCode.TIER_UNAVAILABLE,
                "playback AudioRecord.getMinBufferSize returned $minBuffer"
            )
        }
        return minBuffer
    }

    private fun usageNames(): String = rules.usages.joinToString(",") {
        when (it) {
            AudioAttributes.USAGE_MEDIA -> "USAGE_MEDIA"
            AudioAttributes.USAGE_GAME -> "USAGE_GAME"
            AudioAttributes.USAGE_UNKNOWN -> "USAGE_UNKNOWN"
            else -> "USAGE_$it"
        }
    }

    private fun elapsedSeconds(): Long =
        if (openedAtMs == 0L) 0L else (SystemClock.elapsedRealtime() - openedAtMs) / 1000L

    private companion object {
        val DEFAULT_USAGES = intArrayOf(
            AudioAttributes.USAGE_MEDIA,
            AudioAttributes.USAGE_GAME,
            AudioAttributes.USAGE_UNKNOWN
        )
    }
}
