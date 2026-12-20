package com.kiku.app.controller

import com.kiku.core.SlotName
import com.kiku.pipeline.asr.SpecialistAsr
import com.kiku.pipeline.asr.SpeechRoute
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.model.ModelRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred

private val AppSnapshot.canPreloadSpeech: Boolean
    get() = !importingAudio && !reprocessing && modelChecks.runningPackId == null

/** No capture, speaker identification or network contact. Open only the shared multilingual recognizer. */
internal fun AppEnvironment.warmSpeech(): Deferred<Boolean>? {
    val state = snapshot.value
    if (!state.canPreloadSpeech) return null
    if (state.recordOnly || RuntimeBudget.anyCaptureActive(this)) return null
    if (gateway.selected(Role.ASR).providerClass != ProviderClass.ON_DEVICE) return null
    val pack = selectedPack(SlotName.LIVE_ASR) ?: return null
    if (pack.runtime != ModelRuntime.SHERPA_ROUTED_TRANSDUCER) return null
    return modelLane.whenIdle { speechStandby.begin(pack.id) { tryWarmSpeech(pack) } }
}

@Suppress("TooGenericExceptionCaught") // Speculation only. Normal live startup reports actionable load errors.
private suspend fun AppEnvironment.tryWarmSpeech(pack: ModelPack): WarmSpeech? {
    var reservation: ModelReservation? = null
    var lease: ModelPackLease? = null
    var root: SpecialistAsr? = null
    var ready = false
    try {
        val admission = RuntimeBudget.admit(this, ModelOwner.LIVE, listOf(pack)) as? RuntimeAdmission.Granted
            ?: return null
        reservation = admission.reservation
        lease = models.lease(pack.id) ?: return null
        root = SpeechRuntimes.native(lease) as SpecialistAsr
        root.prepare({}, {})
        root.preload(setOf(SpeechRoute.REGIONAL)) { error(it) }
        val handle = WarmSpeech(root, lease, admission.reservation)
        ready = true
        return handle
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        return null
    } finally {
        if (!ready) releaseWarm(reservation, lease, root)
    }
}

private fun releaseWarm(reservation: ModelReservation?, lease: ModelPackLease?, root: SpecialistAsr?) {
    reservation.use { lease.use { root?.close() } }
}

internal class WarmSpeech(
    private val recognizer: SpecialistAsr, private val lease: ModelPackLease, private val reservation: ModelReservation
) : AutoCloseable {
    /** The live runtime must hold its own verified lease and admission before taking a stream. */
    fun forkFor(active: ModelPackLease): SpecialistAsr? =
        if (lease.pack == active.pack && lease.files == active.files) recognizer.fork() else null

    override fun close() {
        releaseWarm(reservation, lease, recognizer)
    }
}
