package com.kiku.app.capture

import com.kiku.core.Stream

/**
 * A blocking PCM16 mono 16 kHz capture stream. Implementations own the platform resource (AudioRecord, a
 * shell pipe, a media projection) and are opened during prepare, before the session is committed.
 *
 * [read] blocks until samples are available. It returns 0 when nothing is available yet, and a negative value
 * only after [stop] or a real read failure — a source that has ended is distinguished from one that is silent.
 */
interface PcmSource {
    val stream: Stream

    /** The platform has silenced this stream for privacy/concurrency reasons. Consulted, never assumed. */
    val silenced: Boolean

    /**
     * Called by the platform when it ends the stream on its own (projection stopped, shell binder died). The
     * capture session keeps the other stream alive and reports the reason (recording-ux §5), never silently
     * downgrades the tier.
     */
    var onPlatformStop: ((String) -> Unit)?

    fun open()
    fun start()
    fun stop()
    fun read(buffer: ShortArray): Int
    fun close()
}

/** A source could not open/start, with the exact reason the tier must show instead of falling back. */
class CaptureSourceException(
    val code: CaptureErrorCode,
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)
