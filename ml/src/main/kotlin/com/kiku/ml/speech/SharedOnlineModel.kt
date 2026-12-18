package com.kiku.ml.speech

import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.kiku.core.SlotStatus

/**
 * One prepared `OnlineRecognizer` shared by every stream in a session, with a refcounted lifetime.
 *
 * A meeting has ME and THEM at the same time. Loading the large recogniser twice would double the resident
 * budget (ADR-0005); sharing it while keeping one native `OnlineStream` per fork gives independent decoder
 * state at one model's cost. Every recogniser call is serialised on this object's monitor, because the JNI
 * recogniser is not documented as thread-safe and a two-stream capture loop calls both streams from the same
 * worker anyway.
 *
 * The last [release] frees the native recogniser. A fork that closes early cannot free it while another fork
 * is still live.
 */
internal class SharedOnlineModel(
    private val displayName: String,
    initialStatus: SlotStatus,
    private val configuration: () -> OnlineRecognizerConfig,
) {
    private val lock = Any()
    private var recognizer: OnlineRecognizer? = null
    private var references = 1
    private var state: SlotStatus = initialStatus

    fun retain() = synchronized(lock) { references++ }

    fun status(): SlotStatus = synchronized(lock) { state }

    @Suppress("TooGenericExceptionCaught") // native loaders throw several types; each must become a named status
    fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) = synchronized(lock) {
        if (recognizer != null) {
            onProgress(1.0)
            return
        }
        onStatus("Loading $displayName")
        try {
            recognizer = OnlineRecognizer(null, configuration())
            state = SlotStatus.Ready
            onProgress(1.0)
        } catch (error: Exception) {
            state = SlotStatus.Error(
                "$displayName failed to load: ${error.message ?: error::class.simpleName}",
                "ASR_LOAD_FAILED"
            )
            throw error
        }
    }

    fun <T> withRecognizer(block: (OnlineRecognizer) -> T): T = synchronized(lock) {
        val active = recognizer ?: error("$displayName is not prepared")
        block(active)
    }

    fun release() = synchronized(lock) {
        if (references <= 0) return
        references--
        if (references == 0) {
            recognizer?.release()
            recognizer = null
            state = SlotStatus.Error("$displayName is closed", "ASR_CLOSED")
        }
    }
}
