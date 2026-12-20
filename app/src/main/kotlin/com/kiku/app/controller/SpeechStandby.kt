package com.kiku.app.controller

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** One waiting producer. Only a matching recording can take ownership of the native handles. */
internal class SpeechStandby<T : AutoCloseable>(private val scope: CoroutineScope, private val ttlMs: Long) {
    private class Offer<T : AutoCloseable>(val key: String) {
        val loaded = CompletableDeferred<Boolean>()
        val handoff = Channel<T>(Channel.RENDEZVOUS, onUndeliveredElement = { it.close() })
    }

    private var current: Offer<T>? = null
    private var producer: Job? = null

    @Synchronized
    fun begin(key: String, open: suspend () -> T?): Deferred<Boolean> {
        current?.let { if (it.key == key) return it.loaded else it.handoff.cancel() }
        val offer = Offer<T>(key)
        current = offer
        val previous = producer
        val started = scope.launch(Dispatchers.IO) {
            previous?.join()
            val value = open() ?: return@launch
            offer.loaded.complete(true)
            // A cancelled send (including expiry) closes an undelivered value via the channel hook.
            withTimeoutOrNull(ttlMs) { offer.handoff.send(value) }
        }
        producer = started
        started.invokeOnCompletion {
            synchronized(this) { if (current === offer) current = null }
            offer.loaded.complete(false)
            offer.handoff.close()
        }
        return offer.loaded
    }

    /** A displaced open can still be inside JNI. Wait through its undelivered-value close. */
    suspend fun discardUnless(key: String?) {
        val pending = synchronized(this) {
            if (key != null && current?.key == key) return
            current?.handoff?.cancel()
            current = null
            producer
        }
        withContext(NonCancellable) { pending?.join() }
    }

    suspend fun claim(key: String): T? {
        val offer = synchronized(this) { current.also { current = null } } ?: return null
        return try {
            if (key != offer.key) null else offer.handoff.receiveCatching().getOrNull()
        } finally {
            offer.handoff.cancel()
        }
    }
}
