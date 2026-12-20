package com.kiku.app.models

import com.kiku.pipeline.model.ModelPackLease

/** Hold only outstanding borrowers. Serializing acquisition with shutdown prevents late orphan leases. */
internal class ActiveModelLeases : AutoCloseable {
    private val active = mutableSetOf<ModelPackLease>()
    private var closed = false
    val count get() = synchronized(this) { active.size }

    @Synchronized
    fun acquire(open: () -> ModelPackLease?): ModelPackLease? {
        if (closed) return null
        val borrowed = open() ?: return null
        lateinit var loan: ModelPackLease
        loan = ModelPackLease(borrowed.pack, borrowed.files) {
            synchronized(this) { if (active.remove(loan)) borrowed.close() }
        }
        active += loan
        return loan
    }

    @Synchronized
    override fun close() {
        closed = true
        active.toList().forEach { runCatching { it.close() } }
    }
}
