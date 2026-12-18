// The platform recogniser throws runtime exceptions on unsupported extras; they surface as recognizer errors.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.recognition

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.kiku.core.SlotStatus
import com.kiku.pipeline.asr.AsrCapabilities
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.asr.AsrSlot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.FileOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The *system* speech recogniser as a Kiku ASR backend (ADR-0022's system-provider row). It feeds the captured
 * PCM through `EXTRA_AUDIO_SOURCE` instead of opening a second microphone, sets the meeting defaults
 * (`EXTRA_MASK_OFFENSIVE_WORDS=false`, free-form, quality formatting) and never fabricates word timings it did
 * not receive.
 *
 * [mayUseNetwork] is true unless [onDeviceOnly] was requested: the platform recogniser may route audio to a
 * network engine. This backend is therefore never a default and must be selected only after explicit consent.
 */
class SystemRecognizerSlot(
    private val context: Context,
    private val onDeviceOnly: Boolean = false
) : AsrSlot {

    val mayUseNetwork: Boolean = !onDeviceOnly

    override val displayName: String = if (onDeviceOnly) {
        "System on-device recognizer"
    } else {
        "System speech recognizer (may use network)"
    }

    override val capabilities: AsrCapabilities = AsrCapabilities(
        streaming = false,
        wordTiming = false,
        wordConfidence = false,
        biasingStrings = true,
        languageDetection = true
    )

    private var prepared = false
    private var recognizer: SpeechRecognizer? = null

    override fun status(): SlotStatus {
        val available = if (onDeviceOnly) {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        } else {
            SpeechRecognizer.isRecognitionAvailable(context)
        }
        return if (available) {
            SlotStatus.Ready
        } else {
            SlotStatus.Error(
                if (onDeviceOnly) {
                    "No on-device system recognizer is installed"
                } else {
                    "No system recognizer is installed"
                },
                if (onDeviceOnly) "no-on-device-recognizer" else "no-recognizer"
            )
        }
    }

    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        val current = status()
        if (current !is SlotStatus.Ready) {
            throw IllegalStateException((current as SlotStatus.Error).reason)
        }
        prepared = true
        onStatus(displayName)
        onProgress(1.0)
    }

    override suspend fun transcribe(
        samples: FloatArray,
        previousContext: String?,
        options: AsrOptions
    ): String {
        if (samples.isEmpty()) return ""
        if (!prepared) prepare({}, {})
        return withTimeout(timeoutMs(samples.size)) {
            withContext(Dispatchers.Main) { awaitRecognition(samples, options) }
        }
    }

    override fun close() {
        val active = recognizer
        recognizer = null
        prepared = false
        if (active != null) Handler(Looper.getMainLooper()).post { runCatching { active.destroy() } }
    }

    private suspend fun awaitRecognition(samples: FloatArray, options: AsrOptions): String =
        suspendCancellableCoroutine { continuation ->
            val pipe = ParcelFileDescriptor.createPipe()
            val read = pipe[0]
            val write = pipe[1]
            val active = createRecognizer()
            recognizer = active
            var writer: Job? = null
            fun cleanUp() {
                runCatching { writer?.cancel() }
                runCatching { read.close() }
                runCatching { write.close() }
                runCatching { active.destroy() }
                if (recognizer === active) recognizer = null
            }
            active.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
                override fun onPartialResults(partialResults: Bundle?) = Unit

                override fun onResults(results: Bundle?) {
                    if (!continuation.isActive) return
                    continuation.resume(RecognitionProtocol.firstResult(bundleMap(results)))
                    cleanUp()
                }

                override fun onError(error: Int) {
                    if (!continuation.isActive) return
                    if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                        continuation.resume("")
                    } else {
                        continuation.resumeWithException(SystemRecognizerException(error))
                    }
                    cleanUp()
                }
            })
            try {
                active.startListening(buildIntent(read, options))
            } catch (failure: RuntimeException) {
                continuation.resumeWithException(failure)
                cleanUp()
                return@suspendCancellableCoroutine
            }
            // The recogniser service owns a dup of the read end after startListening returns.
            runCatching { read.close() }
            writer = CoroutineScope(Dispatchers.IO).launch {
                writePcm(write, samples)
                withContext(Dispatchers.Main) { runCatching { active.stopListening() } }
            }
            continuation.invokeOnCancellation { cleanUp() }
        }

    private fun createRecognizer(): SpeechRecognizer =
        if (onDeviceOnly) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        else SpeechRecognizer.createSpeechRecognizer(context)

    private fun buildIntent(read: ParcelFileDescriptor, options: AsrOptions): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16_000)
            putExtra(RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS, options.maskOffensiveWords)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
            if (onDeviceOnly) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            options.language?.let { putExtra(RecognizerIntent.EXTRA_LANGUAGE, it) }
            if (options.biasingStrings.isNotEmpty()) {
                putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(options.biasingStrings))
            }
            if (options.wordTiming) putExtra(RecognizerIntent.EXTRA_REQUEST_WORD_TIMING, true)
            if (options.wordConfidence) putExtra(RecognizerIntent.EXTRA_REQUEST_WORD_CONFIDENCE, true)
        }

    private fun writePcm(write: ParcelFileDescriptor, samples: FloatArray) {
        FileOutputStream(write.fileDescriptor).use { stream ->
            val bytes = ByteArray(samples.size * 2)
            for (i in samples.indices) {
                val value = (samples[i] * 32767.0f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                bytes[i * 2] = (value and 0xFF).toByte()
                bytes[i * 2 + 1] = ((value shr 8) and 0xFF).toByte()
            }
            stream.write(bytes)
            stream.flush()
        }
    }

    private fun bundleMap(bundle: Bundle?): Map<String, Any?> {
        if (bundle == null) return emptyMap()
        return bundle.keySet().associateWith { bundle.get(it) }
    }

    private fun timeoutMs(sampleCount: Int): Long =
        30_000L + (sampleCount.toLong() * 1000L / 16_000L)
}

/** A system recogniser refused the request; the error code is the platform's own. */
class SystemRecognizerException(val errorCode: Int) :
    IllegalStateException("system recognizer error $errorCode")
