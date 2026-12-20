package com.kiku.app.controller

import android.content.pm.PackageManager
import com.kiku.app.models.runtime.ModelRuntimeChecker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** User-initiated checks borrow the one heavy-text slot and close every native resource before capture starts. */
internal class ModelRuntimeActions(
    private val env: AppEnvironment,
    private val exclusive: suspend (suspend () -> Unit) -> Unit
) {
    private val control = Mutex()
    private val checker = ModelRuntimeChecker()
    private var run: Job? = null

    fun check(packId: String) {
        env.scope.launch {
            control.withLock {
                run?.cancelAndJoin()
                val refusal = refusal()
                if (refusal != null) {
                    env.update { it.copy(modelChecks = it.modelChecks.copy(error = refusal)) }
                    return@withLock
                }
                env.update { it.copy(modelChecks = it.modelChecks.copy(runningPackId = packId, error = null)) }
                run = env.scope.launch(Dispatchers.IO + CoroutineName("kiku-model-check")) {
                    try {
                        env.withModelStage(ModelStage.CHECK) { exclusive { probe(packId) } }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        env.update {
                            it.copy(modelChecks = it.modelChecks.copy(
                                error = "Runtime check could not acquire or open the model"))
                        }
                    } finally {
                        env.update { it.copy(modelChecks = it.modelChecks.copy(runningPackId = null)) }
                    }
                }
            }
        }
    }

    suspend fun cancelAndDrain() {
        control.withLock {
            run?.cancelAndJoin()
            run = null
        }
    }

    fun forget(packId: String) {
        env.update { it.copy(modelChecks = it.modelChecks.copy(results = it.modelChecks.results - packId)) }
    }

    private fun refusal(): String? = when {
        RuntimeBudget.anyCaptureActive(env) || env.snapshot.value.liveSessionId != null ->
            "Stop recording before checking a model"
        env.enrolmentActive.get() || env.dictationActive.get() -> "Finish voice capture before checking a model"
        env.snapshot.value.notesProgress != null || env.snapshot.value.chat.busy ->
            "Wait for the current answer or notes to finish"
        else -> null
    }

    private suspend fun probe(packId: String) {
        // Recheck after waiting for the exclusive slot; the UI may have started another action meanwhile.
        refusal()?.let { message ->
            env.update { it.copy(modelChecks = it.modelChecks.copy(error = message)) }
            return
        }
        val pack = env.models.packs().firstOrNull { it.id == packId }
        if (pack == null) {
            env.update { it.copy(modelChecks = it.modelChecks.copy(error = "Model is no longer in the catalogue")) }
            return
        }
        val reservation = when (val admission = RuntimeBudget.admit(env, ModelOwner.NOTES, listOf(pack))) {
            is RuntimeAdmission.Granted -> admission.reservation
            is RuntimeAdmission.Refused -> {
                env.update { it.copy(modelChecks = it.modelChecks.copy(error = admission.reason)) }
                return
            }
        }
        try {
            val lease = env.models.lease(packId)
            if (lease == null) {
                env.update {
                    it.copy(modelChecks = it.modelChecks.copy(error = "Download and verify this model first"))
                }
                return
            }
            try {
                val token = installationToken()
                val result = checker.check(lease, runtimeVersionToken = token, installationToken = token)
                env.update {
                    it.copy(modelChecks = it.modelChecks.copy(results = it.modelChecks.results + (packId to result)))
                }
            } finally {
                lease.close()
            }
        } finally {
            reservation.close()
        }
    }

    @Suppress("DEPRECATION") // minSdk 31; the newer flags overload is API 33.
    private fun installationToken(): String = try {
        val info = env.context.packageManager.getPackageInfo(env.context.packageName, 0)
        "${env.context.packageName}:${info.lastUpdateTime}"
    } catch (_: PackageManager.NameNotFoundException) {
        // Results are process-local, never restored against this fallback token after an upgrade.
        "${env.context.packageName}:process-local"
    }
}
