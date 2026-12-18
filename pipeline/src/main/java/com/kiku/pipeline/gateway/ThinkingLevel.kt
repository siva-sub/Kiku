package com.kiku.pipeline.gateway

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Per-call thinking policy. Only the direct DeepSeek endpoint supports this option. */
enum class ThinkingLevel { OFF, LOW, HIGH, MAX }

/** A prompt can override the task default without affecting concurrent calls. Null inherits the task default. */
data class ThinkingOverride(val level: ThinkingLevel?) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ThinkingOverride>
}
