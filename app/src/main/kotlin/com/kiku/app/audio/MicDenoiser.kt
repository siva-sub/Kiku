package com.kiku.app.audio

import java.util.concurrent.CancellationException

/**
 * One worker and one microphone stream. Signed 16 kHz mono; a processor can retain bounded
 * lookahead, but process + finish must return exactly as many samples as went in, without delay.
 */
internal interface MicDenoiser : AutoCloseable {
    /** True if any fallback was needed, even after close. Never label it as successful isolation. */
    val degraded: Boolean get() = false

    fun process(samples: ShortArray): ShortArray
    fun finish(): ShortArray
    fun finish(checkActive: () -> Unit): ShortArray {
        checkActive()
        return finish()
    }
    override fun close() = Unit
}

/**
 * A model can buffer samples. If it fails, replay only its unreturned input into a fresh local
 * filter. Excessive latency must not create an ever-growing queue ahead of the speech worker.
 */
@Suppress("TooGenericExceptionCaught") // Native/runtime failures must not cost a meeting.
internal class GuardedDenoiser(
    private var model: MicDenoiser?,
    private val nanos: () -> Long = System::nanoTime
) : MicDenoiser {
    private val fallback by lazy { GentleDenoiser() }
    private var pending = ShortArray(0)
    private var lagNanos = 0L
    override var degraded = model == null
        private set

    override fun process(samples: ShortArray): ShortArray {
        val active = model ?: return fallback.process(samples)
        pending += samples
        return try {
            val start = nanos()
            val result = active.process(samples)
            // Temporary scheduling stalls are normal. Abandon a model that falls half a second behind.
            lagNanos = (lagNanos + (nanos() - start) - samples.size * 62_500L).coerceAtLeast(0L)
            check(lagNanos <= 500_000_000L)
            check(pending.size - result.size in 0..MAX_LAG)
            pending = pending.copyOfRange(result.size, pending.size)
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            abandonModel()
        } catch (_: LinkageError) {
            abandonModel()
        }
    }

    override fun finish(): ShortArray {
        val active = model ?: return fallback.finish()
        return try {
            active.finish().also { check(it.size == pending.size) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            abandonModel() + fallback.finish()
        } catch (_: LinkageError) {
            abandonModel() + fallback.finish()
        }
    }

    private fun abandonModel(): ShortArray {
        degraded = true
        close()
        return fallback.process(pending).also { pending = ShortArray(0) }
    }

    override fun close() {
        try {
            model?.close()
        } catch (_: Exception) {
            // A failed native release cannot make the speech pipeline discard the original.
        } catch (_: LinkageError) {
            // A missing JNI entry point may also prevent the model from releasing its native state.
        } finally {
            model = null
        }
    }

    private companion object { const val MAX_LAG = 8_000 }
}
