package com.kiku.ml.text

import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Bridge an ML Kit `ListenableFuture` to a suspending call without adding another coroutine integration
 * artifact. ML Kit GenAI returns Guava futures, not Play Services tasks. Cancellation of the coroutine is
 * best-effort: the platform future owns its own lifetime, so the result is ignored after cancellation.
 */
internal suspend fun <T> ListenableFuture<T>.awaitResult(): T =
    suspendCancellableCoroutine { continuation ->
        val direct = Executor { command -> command.run() }
        addListener(
            {
                try {
                    if (continuation.isActive) continuation.resume(get())
                } catch (error: ExecutionException) {
                    if (continuation.isActive) continuation.resumeWithException(error.cause ?: error)
                } catch (error: CancellationException) {
                    if (continuation.isActive) continuation.cancel(error)
                } catch (error: InterruptedException) {
                    Thread.currentThread().interrupt()
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            },
            direct,
        )
    }
