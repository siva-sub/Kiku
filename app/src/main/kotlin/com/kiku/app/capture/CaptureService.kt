package com.kiku.app.capture

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import com.kiku.core.CaptureTier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The foreground service that owns an active capture session. It is both bound (the controller issues commands
 * and reads state through [CaptureCoordinator]) and started (a foreground service keeps the microphone alive
 * when the reader leaves the app).
 *
 * A microphone foreground service cannot start from the background, so the controller starts the commit from
 * the visible activity on tap-up; this service never starts itself. All pause/mute/stop actions work from the
 * notification because the service is already running and does not need a while-in-use start.
 *
 * Prepare, stop, cancel, a failed commit and onDestroy all pass through [CaptureServiceState]; only the one
 * caller that claims a terminal transition closes the session's readers and tapes. A second prepare is refused
 * until that claim has reset the session slot, and a generation token keeps the old session's callbacks out of
 * the next session's state.
 */
class CaptureService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val binder = LocalBinder()
    private val sessions by lazy { CaptureServiceSession(this, filesDir) }
    private val lifecycle = CaptureServiceState()
    private val foreground by lazy {
        CaptureForeground(this, scope, { latest }, ::publishIfCurrent, { sessions.session })
    }
    private val processing by lazy { CaptureProcessing(CaptureProcessingPolicy(), foreground, ::onMain) { stopSelf() } }

    @Volatile private var stateListener: ((CaptureState) -> Unit)? = null
    @Volatile private var latest = CaptureState()
    private var commitStarted = false
    private val commitLock = Any()
    private val commandLock = Any()

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        CaptureNotification.createChannel(this)
    }

    /** Opens the microphone and writes pre-roll. Called while the activity is visible (warm start). */
    @Suppress("TooGenericExceptionCaught") // A platform factory may throw before the session names its own error.
    fun prepare(request: CaptureRequest, listener: (CaptureState) -> Unit): CaptureError? = synchronized(commitLock) {
        val claim = lifecycle.beginPrepare()
        if (claim is CaptureServiceState.PrepareClaim.Rejected) {
            return CaptureError(claim.code, claim.message)
        }
        val token = (claim as CaptureServiceState.PrepareClaim.Started).token
        stateListener = listener
        commitStarted = false
        latest = CaptureState(
            phase = CapturePhase.IDLE,
            tier = request.tier,
            sessionId = request.sessionId,
            notificationBlocked = !CaptureNotification.areNotificationsEnabled(this)
        )
        listener(latest)
        val error = try {
            sessions.prepare(request, sessionListener(token))
        } catch (failure: Exception) {
            CaptureError(CaptureErrorCode.INTERNAL, failure.message ?: "capture could not prepare")
        }
        if (error != null) {
            sessions.reset()
            lifecycle.abandonPrepare()
            return error
        }
        lifecycle.finishPrepare()
        processing.startSession(request.sessionId)
        null
    }

    fun stageGrant(grant: ProjectionGrant?) {
        sessions.stageGrant(grant)
    }

    @Suppress("TooGenericExceptionCaught") // ForegroundServiceStartNotAllowedException is a runtime exception.
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_COMMIT -> try {
                enterForeground()
                commitInBackground()
            } catch (failure: Exception) {
                failSession(
                    CaptureError(
                        CaptureErrorCode.SERVICE_UNAVAILABLE,
                        "the microphone foreground service could not start: ${failure.message}"
                    )
                )
            }
            ACTION_STOP -> if (intent.identifier != null && intent.identifier == latest.sessionId) requestStop()
            ACTION_TOGGLE_PAUSE -> togglePause()
            ACTION_TOGGLE_MUTE -> toggleMute()
        }
        return START_NOT_STICKY
    }

    fun pause() = sessionCommand { it.pause() }
    fun resume() = sessionCommand { it.resume() }
    fun setMuted(muted: Boolean) = sessionCommand { it.setMuted(muted) }

    fun stop() = requestStop()

    /**
     * Keeps the service foreground after a successful capture stop while the parent finalises, transcribes and
     * writes notes. The microphone type is replaced only after the terminal state; stale ids are ignored.
     */
    fun keepProcessing(sessionId: String, enabled: Boolean, message: String = "Refining meeting") =
        command { processing.keepProcessing(sessionId, enabled, message) }

    fun cancel() = command {
        if (!claimTeardown()) return@command
        foreground.cancelTicker()
        val active = sessions.session
        runCatching { active?.cancel() }
        val terminal = active?.state() ?: latest.copy(phase = CapturePhase.IDLE, result = null)
        onMain { finishTeardown(terminal) }
    }

    /** API 35+ caps dataSync/mediaProcessing at 6 hours; release the hold instead of risking an ANR. */
    override fun onTimeout(startId: Int, fgsType: Int) { processing.clear(); foreground.leave(); stopSelf(startId) }

    override fun onDestroy() {
        foreground.cancelTicker()
        val claimed = synchronized(commandLock) {
            if (!claimTeardown()) {
                false
            } else {
                // Last resort for an unexpected destroy. A teardown that already owns the session is left
                // to finish; cancelling its scope here would abandon the tapes half-closed.
                runCatching { sessions.session?.stop() }
                sessions.reset()
                processing.clear()
                lifecycle.finishTeardown()
                true
            }
        }
        if (claimed) scope.cancel()
        super.onDestroy()
    }

    private fun commitInBackground() = command {
        synchronized(commitLock) {
            if (commitStarted) return@command
            commitStarted = true
            if (lifecycle.isTearingDown()) return@command
            val active = sessions.session
            if (active == null) {
                failSession(CaptureError(CaptureErrorCode.SERVICE_UNAVAILABLE, "commit arrived before prepare"))
                return@command
            }
            if (active.state().phase != CapturePhase.PREPARED) return@command
            val tier = sessions.request?.tier ?: CaptureTier.MIC_ONLY
            val problem = CaptureCommitCheck.problem(tier, sessions.hasFreshGrant())
            if (problem != null) {
                failSession(problem)
                return@command
            }
            // On failure the session listener owns the terminal transition and rejects stale callbacks.
            if (active.commit() != null) return@command
        }
        onMain { publishCurrent() }
    }

    private fun requestStop() = command {
        if (!claimTeardown()) return@command
        foreground.cancelTicker()
        val active = sessions.session
        if (active == null) {
            val terminal = latest.copy(phase = CapturePhase.IDLE, result = null)
            onMain { finishTeardown(terminal) }
            return@command
        }
        publish(latest.copy(phase = CapturePhase.STOPPING, elapsedMs = active.elapsedMs()))
        val result = runCatching { active.stop() }.getOrNull()
        onMain {
            val terminal = active.state().let { state ->
                if (result == null) state.copy(phase = CapturePhase.IDLE) else state
            }
            finishTeardown(terminal)
        }
    }

    private fun togglePause() {
        when (latest.phase) {
            CapturePhase.RECORDING -> pause()
            CapturePhase.PAUSED -> resume()
            else -> Unit
        }
    }

    private fun toggleMute() = setMuted(!latest.muted)

    private fun enterForeground() {
        val tier = sessions.request?.tier ?: CaptureTier.MIC_ONLY
        latest = latest.copy(tier = tier, notificationBlocked = !CaptureNotification.areNotificationsEnabled(this))
        foreground.enter(tier)
    }

    private fun publishCurrent() {
        val active = sessions.session ?: return
        publishCurrent(active)
    }

    /** A command from the previous session must not publish over a session that replaced it. */
    private fun publishCurrent(session: CaptureSession) {
        if (lifecycle.isTearingDown() || sessions.session !== session) return
        publish(session.state().copy(elapsedMs = session.elapsedMs()))
    }

    private fun publishIfCurrent(session: CaptureSession, state: CaptureState) {
        if (lifecycle.isTearingDown() || sessions.session !== session) return
        publish(state)
    }

    @Synchronized
    private fun publish(state: CaptureState) {
        latest = state.copy(
            notificationBlocked = !CaptureNotification.areNotificationsEnabled(this),
            elapsedMs = sessions.session?.elapsedMs() ?: state.elapsedMs
        )
        val snapshot = latest
        onMain { stateListener?.invoke(snapshot) }
        foreground.update()
    }

    /** A terminal state is published only after the session slot is reset; the next prepare cannot interleave. */
    private fun finishTeardown(terminal: CaptureState) {
        synchronized(commitLock) {
            sessions.reset()
            publish(terminal)
            processing.finishSession(terminal.sessionId, terminal.result != null)
            lifecycle.finishTeardown()
        }
    }

    private fun failSession(error: CaptureError) {
        CaptureLog.error(error)
        command {
            if (!claimTeardown()) return@command
            foreground.cancelTicker()
            val active = sessions.session
            runCatching { active?.cancel() }
            val terminal = latest.copy(phase = CapturePhase.FAILED, error = error, result = null)
            onMain { finishTeardown(terminal) }
        }
    }

    private fun sessionListener(token: Long): (CaptureState) -> Unit = { state ->
        onMain {
            if (state.phase == CapturePhase.FAILED && lifecycle.claimFailedPrepare(token)) {
                foreground.cancelTicker()
                finishTeardown(state)
            } else if (lifecycle.accepts(token)) publish(state)
        }
    }

    private fun claimTeardown(): Boolean = synchronized(commitLock) { lifecycle.beginTeardown() }

    /** One command at a time: pause, mute, stop and cancel cannot interleave their stream operations. */
    private fun command(block: () -> Unit) = scope.launch {
        synchronized(commandLock) { if (isActive) block() }
    }

    private fun sessionCommand(block: (CaptureSession) -> Unit) = command {
        val active = sessions.session ?: return@command
        if (lifecycle.isTearingDown()) return@command
        block(active)
        onMain { publishCurrent(active) }
    }

    private fun onMain(block: () -> Unit) {
        android.os.Handler(mainLooper).post(block)
    }

    inner class LocalBinder : Binder() {
        fun service(): CaptureService = this@CaptureService
    }

    companion object {
        const val ACTION_COMMIT = "com.kiku.app.capture.action.COMMIT"
        const val ACTION_STOP = "com.kiku.app.capture.action.STOP"
        const val ACTION_TOGGLE_PAUSE = "com.kiku.app.capture.action.TOGGLE_PAUSE"
        const val ACTION_TOGGLE_MUTE = "com.kiku.app.capture.action.TOGGLE_MUTE"
    }
}
