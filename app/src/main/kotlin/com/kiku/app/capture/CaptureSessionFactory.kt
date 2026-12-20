package com.kiku.app.capture

import android.content.Context
import android.os.SystemClock
import com.kiku.app.platform.shizuku.ShizukuRemoteSource
import com.kiku.core.CaptureTier
import java.io.File

/** Builds the real, platform-backed session for [CaptureService]; keeps the service's command surface small. */
internal object CaptureSessionFactory {

    fun create(
        context: Context,
        request: CaptureRequest,
        directory: File,
        grant: () -> ProjectionGrant?,
        onState: (CaptureState) -> Unit
    ): CaptureSession = CaptureSession(
        sessionId = request.sessionId,
        tier = request.tier,
        directory = directory,
        baseName = request.baseName,
        meSource = MicrophoneSource(context, microphoneInput = request.microphoneInput,
            communicationEffects = request.communicationEffects),
        remoteFactory = remoteFactory(context, request, grant),
        finalizer = M4aMuxer(),
        clock = SessionTimebase(SystemClock::elapsedRealtimeNanos),
        diagnostics = CaptureLog,
        sink = request.sink,
        onState = onState,
        wallClockMs = System::currentTimeMillis
    )

    private fun remoteFactory(
        context: Context,
        request: CaptureRequest,
        grant: () -> ProjectionGrant?
    ): (() -> PcmSource)? = when (request.tier) {
        CaptureTier.MIC_ONLY -> null
        CaptureTier.PLAYBACK -> {
            {
                val active = grant() ?: throw CaptureSourceException(
                    CaptureErrorCode.PROJECTION_REQUIRED,
                    "a screen-capture consent is required for the playback tier"
                )
                PlaybackSource(context, active, scope = request.captureScope)
            }
        }
        CaptureTier.PRIVILEGED -> { { ShizukuRemoteSource(context) } }
    }
}
