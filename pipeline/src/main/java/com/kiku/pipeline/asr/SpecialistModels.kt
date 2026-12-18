package com.kiku.pipeline.asr

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One LID graph and at most three streaming models shared by the meeting. The replay and preparation
 * workers may need the same cold model; serialize creation, but never queue a warm read behind it.
 */
internal class SpecialistModels(
    private val openId: () -> SpokenLanguageId,
    private val openAsr: (SpeechRoute) -> StreamingAsrSlot
) {
    private val loaded = ConcurrentHashMap<SpeechRoute, StreamingAsrSlot>()
    private val attemptedPreloads = mutableSetOf<SpeechRoute>()
    private val loading = Mutex()
    @Volatile private var opening: SpeechRoute? = null
    private var id: SpokenLanguageId? = null
    private var users = 0

    @Synchronized
    fun acquire() {
        if (users == 0) id = openId()
        users++
    }

    @Synchronized
    fun classify(samples: FloatArray) = LanguageVote.from(checkNotNull(id).scores(samples))

    @Suppress("TooGenericExceptionCaught") // A speculative load must not disable other routes.
    suspend fun preload(route: SpeechRoute, warn: (String) -> Unit) {
        try {
            loading.withLock { if (attemptedPreloads.add(route)) load(route) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            warn("Could not preload ${route.name} (${failure.javaClass.simpleName}); will load on demand")
        }
    }

    fun ready(route: SpeechRoute): Boolean = loaded.containsKey(route)

    val previewExpected: Boolean get() = opening == SpeechRoute.REGIONAL || ready(SpeechRoute.REGIONAL)

    suspend fun decoder(route: SpeechRoute): StreamingAsrSlot {
        val root = loaded[route] ?: loading.withLock { load(route) }
        return synchronized(root) {
            root.fork().also { check(it !== root) { "Specialists require independent decoder forks" } }
        }
    }

    private suspend fun load(route: SpeechRoute): StreamingAsrSlot =
        loaded[route] ?: openAsr(route).also { model ->
            opening = route
            try {
                model.prepare({}, {})
                loaded[route] = model
            } finally {
                opening = null
                if (!ready(route)) model.close()
            }
        }

    @Synchronized
    fun release() {
        if (--users > 0) return
        loaded.values.forEach { it.close() }
        loaded.clear()
        attemptedPreloads.clear()
        id?.close()
        id = null
    }
}
