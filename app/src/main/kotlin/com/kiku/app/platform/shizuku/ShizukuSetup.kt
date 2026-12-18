@file:Suppress("TooGenericExceptionCaught", "SwallowedException")

package com.kiku.app.platform.shizuku

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Owns the Shizuku permission/result and binder listeners for one setup surface (ADR-0030).
 *
 * [start] registers the listeners and reads the first status; [release] removes every listener. [requestAccess]
 * is the only permission entry point: it asks only while the state is [ShizukuStatus.PermissionRequired], and it
 * never grants, starts a server, or launches the manager on its own. The parent launches the factory intents.
 */
class ShizukuSetup(
    private val gateway: ShizukuGateway,
    private val requestCode: Int = DEFAULT_REQUEST_CODE
) {
    private val lock = Any()
    private var started = false
    private val _status = MutableStateFlow<ShizukuStatus>(
        ShizukuStatus.Unavailable(
            "Shizuku has not been checked",
            ShizukuSetupAction.NONE,
            ShizukuUnavailableReason.NOT_CHECKED
        )
    )

    val status: StateFlow<ShizukuStatus> = _status.asStateFlow()

    private val binderReceived = ShizukuBinderListener { refresh() }
    private val binderDead = ShizukuBinderListener { refresh() }
    private val permissionResult = ShizukuPermissionListener { resultCode, grantResult ->
        if (resultCode == requestCode) {
            if (grantResult == GRANTED) refresh()
            else _status.value = ShizukuStatus.PermissionRequired(
                "Shizuku access was denied",
                ShizukuSetupAction.GRANT_ACCESS,
                requestable = true
            )
        }
    }

    /** Registers the three listeners once and publishes the current setup state. Idempotent. */
    fun start() {
        synchronized(lock) {
            if (started) return
            started = true
            gateway.addBinderReceivedListener(binderReceived)
            gateway.addBinderDeadListener(binderDead)
            gateway.addPermissionResultListener(permissionResult)
        }
        refresh()
    }

    /** Re-reads the platform facts; safe from any listener thread because [status] is a StateFlow. */
    fun refresh(): ShizukuStatus {
        val next = try {
            ShizukuStatusEvaluator.evaluate(gateway.facts())
        } catch (failure: Exception) {
            ShizukuStatus.Unavailable(
                "Shizuku check failed: ${failure.message ?: failure.javaClass.simpleName}",
                ShizukuSetupAction.NONE,
                ShizukuUnavailableReason.CHECK_FAILED
            )
        }
        _status.value = next
        return next
    }

    /**
     * Dispatches one user-driven permission request. Returns false when there is nothing to request; the result
     * arrives through the listener and updates [status].
     */
    fun requestAccess(): Boolean {
        start()
        val required = _status.value as? ShizukuStatus.PermissionRequired ?: return false
        if (!required.requestable) return false
        return try {
            gateway.requestPermission(requestCode)
            true
        } catch (failure: Exception) {
            refresh()
            false
        }
    }

    /** Removes every listener; late binder/permission callbacks must not reach a released setup surface. */
    fun release() {
        synchronized(lock) {
            if (!started) return
            started = false
            runCatching { gateway.removeBinderReceivedListener(binderReceived) }
            runCatching { gateway.removeBinderDeadListener(binderDead) }
            runCatching { gateway.removePermissionResultListener(permissionResult) }
        }
    }

    companion object {
        const val DEFAULT_REQUEST_CODE = 4_211
        const val GRANTED = 0
    }
}
