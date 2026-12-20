package com.kiku.app.controller

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex

/** Each value names an entire use lifetime, not just an async model open. */
internal enum class ModelStage {
    LIVE, FINAL, REPLAY, AUDIO, CLEANUP, NOTES, CHAT, QUERY, SEARCH, INDEX, CLIP, CHECK, DICTATION, ENROLMENT
}

/**
 * One FIFO lane for independent work. The mutex spans suspension, load, inference and close, never
 * user review of an output. Enter outside any cache or engine locks. Dependent stages (notably auto
 * notes after final speech) must start only after returning the slot. Real-time work that belongs
 * to a live session runs inside its one stage and is drained by its owner before that stage exits.
 */
internal class ModelLane(private val prepare: suspend (ModelStage) -> Unit) {
    private val gate = Mutex()
    private var outstanding = 0

    val busy: Boolean get() = synchronized(this) { outstanding != 0 }

    /** Register speculative work atomically with respect to the next preparation barrier. */
    @Synchronized
    fun <T> whenIdle(register: () -> T): T? = if (outstanding == 0) register() else null

    suspend fun <T> run(stage: ModelStage, block: suspend () -> T): T = acquire(stage).use { block() }

    /** Dictation also uses this across the split prepare/transcribe/close service contract. */
    suspend fun acquire(stage: ModelStage): AutoCloseable {
        synchronized(this) { outstanding++ }
        val owner = Any()
        val returned = AtomicBoolean(false)
        val lease = AutoCloseable {
            if (returned.compareAndSet(false, true)) {
                if (gate.holdsLock(owner)) gate.unlock(owner)
                synchronized(this) { outstanding-- }
            }
        }
        var handedOff = false
        try {
            gate.lock(owner)
            currentCoroutineContext().ensureActive()
            prepare(stage)
            currentCoroutineContext().ensureActive()
            handedOff = true
            return lease
        } finally {
            if (!handedOff) lease.close()
        }
    }
}
