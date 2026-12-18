package com.kiku.pipeline.gateway

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Registers a disconnect action for cancellation while waiting for the provider. */
typealias OnChatConnect = (() -> Unit) -> Unit

/** Keep the blocking transfer and its byte audit together on IO, including when a deadline aborts the socket. */
internal suspend fun <T> cancellableCall(call: (OnChatConnect) -> T): T =
    withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { reply ->
            reply.resumeWith(runCatching {
                call { disconnect ->
                    reply.invokeOnCancellation { disconnect() }
                    if (!reply.isActive) throw CancellationException("request cancelled before sending")
                }
            })
        }
    }
