package com.kiku.app.capture

import android.content.Context
import java.io.File

/**
 * The per-session state the service keeps between commands: the prepared session, its request and the one
 * MediaProjection grant. It lives outside the service class so the service stays a command/foreground shell and
 * so the session slot is reset explicitly between record-stop-record cycles (the service remains bound).
 */
internal class CaptureServiceSession(
    private val context: Context,
    private val filesDir: File
) {

    @Volatile
    var session: CaptureSession? = null
        private set

    @Volatile
    var request: CaptureRequest? = null
        private set

    @Volatile
    private var grant: ProjectionGrant? = null

    fun prepare(request: CaptureRequest, onState: (CaptureState) -> Unit): CaptureError? {
        val root = request.outputRoot ?: File(filesDir, CAPTURE_DIR)
        val directory = File(root, request.sessionId)
        if (directory.exists()) {
            return CaptureError(CaptureErrorCode.OUTPUT_UNAVAILABLE, "session directory already exists")
        }
        this.request = request
        val created = CaptureSessionFactory.create(
            context = context,
            request = request,
            directory = directory,
            grant = { grant },
            onState = onState
        )
        session = created
        val error = created.open()
        if (error != null) {
            session = null
            directory.deleteRecursively()
        }
        return error
    }

    fun stageGrant(grant: ProjectionGrant?) {
        this.grant = grant
    }

    fun hasFreshGrant(): Boolean {
        val active = grant ?: return false
        return !active.isConsumed
    }

    @Synchronized
    fun reset() {
        session = null
        request = null
        grant = null
    }

    private companion object {
        const val CAPTURE_DIR = "captures"
    }
}
