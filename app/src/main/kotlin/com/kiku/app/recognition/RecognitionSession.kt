// External PCM and AudioRecord throw platform-specific runtime exceptions; each is mapped to a SpeechRecognizer error.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.recognition

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.kiku.app.capture.AudioLevels
import com.kiku.app.capture.CaptureAudio
import com.kiku.app.capture.CaptureSourceException
import com.kiku.app.capture.MicrophoneSource
import com.kiku.app.capture.PcmSource
import com.kiku.core.SlotStatus
import com.kiku.pipeline.asr.AsrSlot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.FileInputStream

/**
 * One `RecognitionService` request. It reads either the caller's external PCM (`EXTRA_AUDIO_SOURCE`) or the
 * microphone opened through the caller's attribution context, cuts it into bounded 10 s windows, and runs each
 * through the shared [AsrSlot]. Segmented callers get `segmentResults`; ordinary callers get one `results`
 * bundle. Windows are bounded so a long meeting is never held in memory.
 *
 * Audio format is honoured, not guessed: only 16-bit PCM is accepted, and a non-16 kHz external rate is
 * resampled ([PcmResampler]) before it reaches the ASR port.
 */
class RecognitionSession(
    private val serviceContext: Context,
    private val attributionContext: Context,
    private val options: RecognitionOptions,
    private val audioSource: ParcelFileDescriptor?,
    private val engine: AsrSlot,
    private val callback: RecognitionService.Callback,
    private val onFinished: (RecognitionSession) -> Unit
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var source: PcmSource? = null
    private var externalInput: FileInputStream? = null

    @Volatile
    private var stopRequested = false

    fun start() {
        scope.launch { run() }
    }

    /** Graceful stop: finish the window in hand and return a result. */
    fun stop() {
        stopRequested = true
        runCatching { source?.stop() }
        runCatching { externalInput?.close() }
    }

    /** Cancellation: close everything and return no result. */
    fun cancel() {
        stopRequested = true
        scope.cancel()
        closeInputs()
    }

    private suspend fun run() {
        val windows = Channel<ShortArray>(WINDOW_QUEUE_CAPACITY)
        var worker: kotlinx.coroutines.Job? = null
        try {
            requireFormat()
            engine.prepare(onStatus = {}, onProgress = {})
            check(engine.status() is SlotStatus.Ready) { "the ASR slot is not ready: ${engine.status()}" }
            callbackSafely { callback.readyForSpeech(Bundle.EMPTY) }
            worker = scope.launch { transcribeWindows(windows) }
            readAudio(windows)
            windows.close()
            worker.join()
        } catch (cancellation: CancellationException) {
            windows.close()
            throw cancellation
        } catch (failure: Exception) {
            windows.close()
            worker?.cancel()
            callbackSafely { callback.error(errorCode(failure)) }
        } finally {
            closeInputs()
            worker?.cancel()
            callbackSafely { engine.close() }
            onFinished(this)
        }
    }

    private fun requireFormat() {
        if (audioSource == null) return
        if (options.audioEncoding != PCM_16BIT) {
            throw CaptureSourceException(
                com.kiku.app.capture.CaptureErrorCode.INTERNAL,
                "only PCM16 external audio is supported"
            )
        }
        if (options.audioChannelCount < 1 || options.audioSamplingRate <= 0) {
            throw CaptureSourceException(
                com.kiku.app.capture.CaptureErrorCode.INTERNAL,
                "external audio declared ${options.audioChannelCount} channels at ${options.audioSamplingRate} Hz"
            )
        }
    }

    private suspend fun readAudio(windows: Channel<ShortArray>) {
        val window = ShortArray(WINDOW_SAMPLES * 2)
        val filled = if (audioSource != null) readExternal(windows, window) else readMicrophone(windows, window)
        if (filled > 0) windows.send(window.copyOf(filled))
        callbackSafely { callback.endOfSpeech() }
    }

    private suspend fun readExternal(windows: Channel<ShortArray>, window: ShortArray): Int {
        val input = FileInputStream(audioSource?.fileDescriptor)
        externalInput = input
        val bytes = ByteArray(CaptureAudio.CHUNK_SAMPLES * options.audioChannelCount * 2)
        var filled = 0
        var firstAudio = true
        while (!stopRequested) {
            val read = try {
                input.read(bytes)
            } catch (failure: Exception) {
                if (!stopRequested) throw failure else -1
            }
            if (read <= 0) break
            filled = feed(windows, window, filled, decodeAndResample(bytes, read))
            firstAudio = announceSpeech(firstAudio)
        }
        return filled
    }

    private suspend fun readMicrophone(windows: Channel<ShortArray>, window: ShortArray): Int {
        val mic = MicrophoneSource(attributionContext, serviceContext)
        source = mic
        mic.open()
        mic.start()
        val buffer = ShortArray(CaptureAudio.CHUNK_SAMPLES)
        var filled = 0
        var firstAudio = true
        while (!stopRequested) {
            val read = mic.read(buffer)
            if (read < 0) break
            if (read > 0) {
                filled = feed(windows, window, filled, buffer.copyOf(read))
                firstAudio = announceSpeech(firstAudio)
                callbackSafely { callback.rmsChanged(level(buffer, read)) }
            } else {
                Thread.sleep(READ_RETRY_MS)
            }
        }
        mic.stop()
        return filled
    }

    private fun decodeAndResample(bytes: ByteArray, count: Int): ShortArray {
        val samples = ShortArray(count / 2)
        for (i in samples.indices) {
            val low = bytes[i * 2].toInt() and 0xFF
            val high = bytes[i * 2 + 1].toInt()
            samples[i] = ((high shl 8) or low).toShort()
        }
        return PcmResampler.toMono16k(samples, options.audioChannelCount, options.audioSamplingRate)
    }

    private suspend fun feed(
        windows: Channel<ShortArray>,
        window: ShortArray,
        filledIn: Int,
        samples: ShortArray
    ): Int {
        var filled = filledIn
        var index = 0
        while (index < samples.size) {
            val take = minOf(samples.size - index, window.size - filled)
            samples.copyInto(window, filled, index, index + take)
            filled += take
            index += take
            if (filled == window.size) {
                windows.send(window.copyOf())
                filled = 0
            }
        }
        return filled
    }

    private suspend fun transcribeWindows(windows: Channel<ShortArray>) {
        var context: String? = null
        val collected = StringBuilder()
        for (window in windows) {
            val text = engine.transcribe(
                AudioLevels.toFloat(window),
                context,
                RecognitionProtocol.asrOptions(options)
            )
            if (text.isBlank()) continue
            context = text.trim().split(WHITESPACE).takeLast(CONTEXT_WORDS).joinToString(" ")
            collected.append(text.trim()).append(' ')
            if (Build.VERSION.SDK_INT >= 33 && options.segmentedSession) {
                callbackSafely { callback.segmentResults(resultBundle(text.trim())) }
            } else if (options.partialResults) {
                callbackSafely { callback.partialResults(resultBundle(text.trim())) }
            }
        }
        if (Build.VERSION.SDK_INT >= 33 && options.segmentedSession) {
            callbackSafely { callback.endOfSegmentedSession() }
        } else {
            callbackSafely { callback.results(resultBundle(collected.toString().trim())) }
        }
    }

    private fun resultBundle(text: String): Bundle = Bundle().apply {
        val list = arrayListOf(text)
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, list)
        putStringArrayList(RecognizerIntent.EXTRA_RESULTS, list)
    }

    private fun announceSpeech(firstAudio: Boolean): Boolean {
        if (!firstAudio || stopRequested) return firstAudio
        callbackSafely { callback.beginningOfSpeech() }
        return false
    }

    private fun level(buffer: ShortArray, count: Int): Float {
        val db = AudioLevels.rmsDb(buffer, count)
        return if (db.isInfinite()) -2f else db.toFloat().coerceIn(-2f, 10f)
    }

    private fun errorCode(failure: Exception): Int = when (failure) {
        is CaptureSourceException -> when (failure.code) {
            com.kiku.app.capture.CaptureErrorCode.RECORD_AUDIO_PERMISSION ->
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
            com.kiku.app.capture.CaptureErrorCode.INTERNAL -> SpeechRecognizer.ERROR_AUDIO
            else -> SpeechRecognizer.ERROR_SERVER
        }
        else -> SpeechRecognizer.ERROR_SERVER
    }

    private fun closeInputs() {
        runCatching { source?.close() }
        source = null
        runCatching { externalInput?.close() }
        externalInput = null
        runCatching { audioSource?.close() }
    }

    private inline fun callbackSafely(block: () -> Unit) {
        runCatching { block() }
    }

    private companion object {
        const val WINDOW_SECONDS = 10
        const val WINDOW_SAMPLES = WINDOW_SECONDS * CaptureAudio.SAMPLE_RATE_HZ
        const val WINDOW_QUEUE_CAPACITY = 4
        const val CONTEXT_WORDS = 5
        const val READ_RETRY_MS = 2L
        val WHITESPACE = Regex("\\s+")
    }
}
