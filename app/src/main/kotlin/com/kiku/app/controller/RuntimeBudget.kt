package com.kiku.app.controller

import android.app.ActivityManager
import android.content.Context
import com.kiku.core.SlotName
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.model.KikuCatalogue
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.model.ModelRuntime

/** What is holding a pack resident. The owner is recorded so a leak has a name in diagnostics. */
internal enum class ModelOwner { LIVE, FINAL, NOTES, QUERY, EMBEDDING, ENROLMENT, DICTATION, IMPORT, PLAYBACK, CLEANUP }

internal sealed interface RuntimeAdmission {
    data class Granted(val reservation: ModelReservation) : RuntimeAdmission
    data class Refused(val reason: String) : RuntimeAdmission
}

/** One admitted set of resident packs. Closing is idempotent and releases its ledger entry. */
internal class ModelReservation internal constructor(
    val owner: ModelOwner,
    val packs: List<ModelPack>,
    private val release: () -> Unit
) : AutoCloseable {
    private var closed = false

    override fun close() {
        if (closed) return
        closed = true
        release()
    }
}

/**
 * ADR-0005's fit check over every concurrently resident model, not one pack in isolation.
 *
 * The budget is the live ASR, VAD and speaker print while a capture is active, plus every pack an action has
 * admitted (notes/query, embedding, final pass, enrolment, dictation), plus the fixed resident overhead. A
 * shared pack is counted once. Callers with their own model lifecycle — live, final, enrolment, dictation —
 * take an admission before opening it and close that reservation when the runtime closes; the controller's
 * text and embedding runtimes do the same. `IntelligenceActions.beginSession` unloads knowledge and the
 * previous query before the live runtimes open.
 *
 * Refusal is explicit: a low-RAM device gets a named reason and retrieval stays BM25-only. There is no network
 * fallback and no silent downgrade.
 */
internal object RuntimeBudget {

    private val lock = Any()
    private var ledger: RuntimeLedger? = null
    private var sequence = 0

    /** True while any capture path can hold speech models: a live/import run, enrolment, or dictation. */
    fun anyCaptureActive(env: AppEnvironment): Boolean =
        env.snapshot.value.liveSessionId != null || env.enrolmentActive.get() || env.dictationActive.get()

    /** The packs a live capture holds together. Network ASR has no on-device ASR pack. */
    fun livePacks(env: AppEnvironment): List<ModelPack> = buildList {
        if (env.gateway.selected(Role.ASR).providerClass == ProviderClass.ON_DEVICE) {
            val live = env.selectedPack(SlotName.LIVE_ASR)
            live?.let(::add)
            if (live?.runtime == ModelRuntime.SHERPA_ROUTED_TRANSDUCER) {
                env.selectedPack(SlotName.FINAL_ASR)?.takeIf { it.id in KikuCatalogue.regionalFinalIds }?.let(::add)
            }
        }
        env.selectedPack(SlotName.VAD)?.let(::add)
        env.selectedPack(SlotName.SPEAKER_EMBEDDING)?.let(::add)
    }

    /** Check one optional playback graph at a time, never add the entire ASR pack in its place. */
    fun playback(env: AppEnvironment, expression: Boolean): RuntimeAdmission = synchronized(lock) {
        val bytes = if (expression) 330_128_472L else 100_000_000L
        val key = "playback:${++sequence}"
        val active = ledger(env)
        val reason = active.admit(key, mapOf(key to bytes))
        if (reason != null) RuntimeAdmission.Refused(reason)
        else RuntimeAdmission.Granted(ModelReservation(ModelOwner.PLAYBACK, emptyList()) { active.release(key) })
    }

    /** Reserve all verified specialist files as one unit against the same resident ledger. */
    fun specialist(env: AppEnvironment, bytes: Long, owner: ModelOwner = ModelOwner.CLEANUP): RuntimeAdmission =
        synchronized(lock) {
            require(bytes > 0)
            val key = "specialist:${++sequence}"
            val active = ledger(env)
            val reason = active.admit(key, mapOf(key to bytes))
            if (reason != null) RuntimeAdmission.Refused(reason)
            else RuntimeAdmission.Granted(ModelReservation(owner, emptyList()) { active.release(key) })
        }

    /** Reserve [packs] only when the sum of every resident pack still fits. */
    fun admit(
        env: AppEnvironment,
        owner: ModelOwner,
        packs: List<ModelPack>,
        includeLive: Boolean = anyCaptureActive(env)
    ): RuntimeAdmission = synchronized(lock) {
        val demand = linkedMapOf<String, Long>()
        packs.forEach { demand[it.id] = it.residentBytes }
        if (includeLive) livePacks(env).forEach { demand.putIfAbsent(it.id, it.residentBytes) }
        val key = "${owner.name}:${++sequence}"
        val active = ledger(env)
        val reason = active.admit(key, demand)
        if (reason != null) {
            RuntimeAdmission.Refused(reason)
        } else {
            RuntimeAdmission.Granted(
                ModelReservation(owner, packs) { synchronized(lock) { active.release(key) } }
            )
        }
    }

    /** The admission a live/final/enrolment/dictation start must take before opening its packs. */
    fun captureAdmission(
        env: AppEnvironment,
        owner: ModelOwner,
        extra: List<ModelPack> = emptyList()
    ): RuntimeAdmission = admit(env, owner, livePacks(env) + extra, includeLive = false)

    /** Readiness/preview form that never changes the ledger. */
    fun reason(env: AppEnvironment, packs: List<ModelPack>, live: Boolean): String? = synchronized(lock) {
        val demand = linkedMapOf<String, Long>()
        packs.forEach { demand[it.id] = it.residentBytes }
        if (live) livePacks(env).forEach { demand.putIfAbsent(it.id, it.residentBytes) }
        ledger(env).reason(demand)
    }

    fun coldSpeechReason(env: AppEnvironment): String? = synchronized(lock) {
        ledger(env).coldReason(livePacks(env).associate { it.id to it.residentBytes })
    }

    fun residentBytes(env: AppEnvironment): Long = synchronized(lock) { ledger(env).residentBytes() }

    private fun ledger(env: AppEnvironment): RuntimeLedger = ledger ?: RuntimeLedger(totalMemoryBytes(env.context))
        .also { ledger = it }

    private fun totalMemoryBytes(context: Context): Long {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        return info.totalMem.coerceAtLeast(1L)
    }
}
