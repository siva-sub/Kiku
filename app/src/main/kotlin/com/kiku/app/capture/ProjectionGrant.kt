package com.kiku.app.capture

import android.content.Intent
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One MediaProjection consent result. The platform token is single-use (docs/design/android-api-contracts.md):
 * reuse throws `SecurityException`, so consumption is enforced here rather than remembered at each call site.
 * A second commit after a stop must ask the activity for a fresh consent.
 */
class ProjectionGrant(resultCode: Int, data: Intent) {

    val resultCode: Int = resultCode
    val data: Intent = Intent(data)

    private val consumed = AtomicBoolean(false)

    val isConsumed: Boolean get() = consumed.get()

    /** True exactly once; the source that wins this call is the only one allowed to call getMediaProjection(). */
    fun consume(): Boolean = consumed.compareAndSet(false, true)
}
