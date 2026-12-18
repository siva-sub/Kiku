package com.kiku.app.controller

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** One waiting producer. Only a matching recording can take ownership of the native handles. */
internal class SpeechStandby<T : AutoCloseable>(private val scope: CoroutineScope, private val ttlMs: Long) {
    private class Offer<T : AutoCloseable>(val key: String) {
        val loaded = CompletableDeferred<Boolean>()
        val handoff = Channel<T>(Channel.RENDEZVOUS, onUndeliveredElement = { it.close() })
    }

    private var current: Offer<T>? = null

    @Synchronized
    fun begin(key: String, open: suspend () -> T?): Deferred<Boolean> {
        current?.let { if (it.key == key) return it.loaded else it.handoff.cancel() }
        val offer = Offer<T>(key)
        current = offer
        scope.launch(Dispatchers.IO) {
            val value = open() ?: return@launch
            offer.loaded.complete(true)
            // A cancelled send (including expiry) closes an undelivered value via the channel hook.
            withTimeoutOrNull(ttlMs) { offer.handoff.send(value) }
        }.invokeOnCompletion {
            synchronized(this) { if (current === offer) current = null }
            offer.loaded.complete(false)
            offer.handoff.close()
        }
        return offer.loaded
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
