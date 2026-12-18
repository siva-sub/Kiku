// Platform boundaries catch OEM-thrown runtime exceptions and map them to named CaptureErrors; Error is not caught.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.capture

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.kiku.core.CaptureTier
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * The controller's capture entry point: a bound, in-process command channel to [CaptureService] plus the state
 * the recording dock reads. There is no global singleton — the service is reached through its binder, and the
 * coordinator is created by whoever owns the session (the AppController in the app).
 *
 * The tap-down/tap-up contract is [prepare] then [commit]; a drag-off is [cancel]. Both prepare and commit are
 * safe when the binder is still connecting: they are queued and the state flow tells the truth afterwards.
 * Commands are serialized on the main thread; an off-main prepare/commit queues there and returns Binding.
 */
class CaptureCoordinator(context: Context) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(CaptureState())
    private var service: CaptureService? = null
    private var request: CaptureRequest? = null
    private val pending = ArrayDeque<(CaptureService) -> Unit>()
    private var bound = false
    private var preparedSessionId: String? = null
    private var completion: CompletableDeferred<CaptureResult?>? = null
    private var sawActiveState = false

    val state: StateFlow<CaptureState> = _state.asStateFlow()

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder?) = onMain {
            val local = binder as? CaptureService.LocalBinder ?: return@onMain
            service = local.service()
            bound = true
            while (pending.isNotEmpty()) pending.removeFirst()(local.service())
        }

        override fun onServiceDisconnected(name: ComponentName) = onMain {
            service = null
            bound = false
            completion?.complete(null)
            if (_state.value.phase != CapturePhase.IDLE) {
                _state.value = _state.value.copy(
                    phase = CapturePhase.FAILED,
                    error = CaptureError(CaptureErrorCode.SERVICE_UNAVAILABLE, "the capture service disconnected")
                )
            }
        }
    }

    init {
        try {
            bound = appContext.bindService(
                Intent(appContext, CaptureService::class.java),
                connection,
                Context.BIND_AUTO_CREATE
            )
            if (!bound) {
                _state.value = _state.value.copy(
                    phase = CapturePhase.FAILED,
                    error = CaptureError(CaptureErrorCode.SERVICE_UNAVAILABLE, "the capture service is not declared")
                )
            }
        } catch (failure: Exception) {
            _state.value = _state.value.copy(
                phase = CapturePhase.FAILED,
                error = CaptureError(CaptureErrorCode.SERVICE_UNAVAILABLE, failure.message ?: "bind failed")
            )
        }
    }

    /**
     * Tap-down: open the microphone now. Returns [PrepareOutcome.Binding] when the binder is still connecting or
     * the call arrived off the main thread (it is then queued there; the state flow tells the truth afterwards).
     */
    fun prepare(request: CaptureRequest): PrepareOutcome {
        if (request.sessionId.isBlank()) {
            return PrepareOutcome.Rejected(CaptureError(CaptureErrorCode.INTERNAL, "sessionId is blank"))
        }
        if (!isMainThread()) {
            mainHandler.post { prepareOnMain(request) }
            return PrepareOutcome.Binding
        }
        return prepareOnMain(request)
    }

    private fun prepareOnMain(request: CaptureRequest): PrepareOutcome {
        completion?.complete(null)
        this.request = request
        preparedSessionId = request.sessionId
        completion = CompletableDeferred()
        sawActiveState = false
        _state.value = CaptureState(phase = CapturePhase.IDLE, tier = request.tier, sessionId = request.sessionId)
        val active = service
        if (active == null) {
            pending += { queued ->
                val error = runCatching { queued.prepare(request, ::onState) }.getOrElse {
                    CaptureError(CaptureErrorCode.INTERNAL, it.message ?: "capture could not prepare")
                }
                if (error != null) {
                    completion?.complete(null)
                    _state.value = CaptureState(
                        phase = CapturePhase.FAILED,
                        tier = request.tier,
                        sessionId = request.sessionId,
                        error = error
                    )
                }
            }
            return PrepareOutcome.Binding
        }
        return runPrepare(active, request)
    }

    /** Tap-up: commit the session and start the foreground service from the visible activity. */
    fun commit(projection: ProjectionGrant? = null): CommitOutcome {
        if (!isMainThread()) {
            mainHandler.post { commitOnMain(projection) }
            return CommitOutcome.Binding
        }
        return commitOnMain(projection)
    }

    private fun commitOnMain(projection: ProjectionGrant?): CommitOutcome {
        val prepared = request
            ?: return CommitOutcome.Rejected(CaptureError(CaptureErrorCode.INTERNAL, "prepare was not called"))
        val rejection = captureCommitRejection(prepared.tier, projection)
        if (rejection != null) {
            completion?.complete(null)
            return CommitOutcome.Rejected(rejection)
        }
        val active = service
        if (active == null) {
            pending += { serviceToUse ->
                serviceToUse.stageGrant(projection)
                try {
                    startForegroundCommit()
                } catch (failure: Exception) {
                    serviceToUse.cancel()
                    completion?.complete(null)
                    _state.value = CaptureState(
                        phase = CapturePhase.FAILED,
                        tier = prepared.tier,
                        sessionId = prepared.sessionId,
                        error = CaptureError(
                            CaptureErrorCode.SERVICE_UNAVAILABLE,
                            "the microphone foreground service could not start: ${failure.message}"
                        )
                    )
                }
            }
            return CommitOutcome.Binding
        }
        active.stageGrant(projection)
        return try {
            startForegroundCommit()
            CommitOutcome.Committed
        } catch (failure: Exception) {
            active.cancel()
            completion?.complete(null)
            CommitOutcome.Rejected(
                CaptureError(
                    CaptureErrorCode.SERVICE_UNAVAILABLE,
                    "the microphone foreground service could not start: ${failure.message}"
                )
            )
        }
    }

    fun cancel() = onMain {
        request = null
        pending.clear()
        val active = service
        if (active != null && sawActiveState) {
            // The service publishes IDLE after its readers have stopped; completing earlier would let the caller
            // start a new session while the old microphone is still open.
            active.cancel()
        } else {
            preparedSessionId = null
            completion?.complete(null)
            completion = null
            if (active != null) active.cancel() else _state.value = CaptureState(phase = CapturePhase.IDLE)
        }
    }

    fun pause() = onMain { service?.pause() }
    fun resume() = onMain { service?.resume() }
    fun setMuted(muted: Boolean) = onMain { service?.setMuted(muted) }

    fun stop() = onMain {
        val active = service
        if (active != null) {
            active.stop()
        }
        if (active == null || _state.value.phase == CapturePhase.IDLE) completion?.complete(null)
    }

    /**
     * Keeps the capture service foreground for post-processing after the capture stop. Safe from any thread; a
     * binder that is still connecting queues the command in order with prepare/commit.
     */
    fun keepProcessing(sessionId: String, enabled: Boolean, message: String = "Refining meeting") = onMain {
        val active = service
        if (active == null) {
            pending += { queued -> queued.keepProcessing(sessionId, enabled, message) }
        } else {
            active.keepProcessing(sessionId, enabled, message)
        }
    }

    /** Suspends until *this* prepared session reaches a terminal phase; null when cancelled or never committed. */
    suspend fun awaitFinished(): CaptureResult? =
        withContext(Dispatchers.Main.immediate) { completion }?.await()

    fun createScreenCaptureIntent(): Intent {
        val manager = appContext.getSystemService(MediaProjectionManager::class.java)
            ?: error("MediaProjectionManager is unavailable on this device")
        return manager.createScreenCaptureIntent()
    }

    fun availability(tier: CaptureTier): TierAvailability = CaptureAvailability.of(appContext, tier)

    fun release() = onMain {
        completion?.complete(null)
        completion = null
        preparedSessionId = null
        if (bound) {
            runCatching { appContext.unbindService(connection) }
            bound = false
        }
        service = null
        pending.clear()
    }

    private fun runPrepare(active: CaptureService, request: CaptureRequest): PrepareOutcome {
        val error = try {
            active.prepare(request, ::onState)
        } catch (failure: Exception) {
            CaptureError(CaptureErrorCode.INTERNAL, failure.message ?: "capture could not prepare")
        }
        if (error != null) {
            completion?.complete(null)
            _state.value = CaptureState(
                phase = CapturePhase.FAILED,
                tier = request.tier,
                sessionId = request.sessionId,
                error = error
            )
            return PrepareOutcome.Rejected(error)
        }
        return PrepareOutcome.Prepared
    }

    private fun isMainThread(): Boolean = Looper.myLooper() == Looper.getMainLooper()

    private fun onMain(block: () -> Unit) {
        if (isMainThread()) block() else mainHandler.post(block)
    }

    private fun startForegroundCommit() {
        val intent = Intent(appContext, CaptureService::class.java).setAction(CaptureService.ACTION_COMMIT)
        appContext.startForegroundService(intent)
    }

    private fun onState(state: CaptureState) {
        if (!isMainThread()) {
            mainHandler.post { onState(state) }
            return
        }
        val expected = preparedSessionId
        if (expected != null && state.sessionId != expected) return
        if (state.phase != CapturePhase.IDLE) sawActiveState = true
        _state.value = state
        when {
            state.phase == CapturePhase.FINISHED || state.phase == CapturePhase.FAILED ->
                completion?.complete(state.result)
            state.phase == CapturePhase.IDLE && sawActiveState -> completion?.complete(null)
        }
    }
}
