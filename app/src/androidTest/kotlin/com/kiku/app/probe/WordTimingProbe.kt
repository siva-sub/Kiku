package com.kiku.app.probe

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Can the platform recogniser give **word timings** — and will it accept audio pushed through
 * `EXTRA_AUDIO_SOURCE` instead of the microphone?
 *
 * Both questions decide real features: word timing is what `openoats/v1` would need for a per-word transcript,
 * and the audio-source pipe is how captured meeting audio could be transcribed by the system recogniser
 * without contending for the mic (ADR-0022, `docs/design/android-api-contracts.md`).
 *
 * SKIPs until a fixture exists at `<externalFilesDir>/probe.wav` — the script pushes one when a real recording
 * is available, because a tone or synthetic speech would test the harness, not the recogniser.
 */
object WordTimingProbe {

    private const val TIMEOUT_SECONDS = 25L
    private const val SAMPLE_RATE = 16_000

    fun run(appContext: Context, testContext: Context, reporter: ProbeReporter) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            reporter.record("word-timing", Verdict.SKIP, "EXTRA_REQUEST_WORD_TIMING needs API 33+")
            return
        }
        val fixture = File(appContext.getExternalFilesDir(null), "probe.wav")
        if (!fixture.exists()) {
            reporter.record(
                "word-timing",
                Verdict.SKIP,
                "no fixture: push a 16 kHz mono PCM WAV to ${fixture.absolutePath}"
            )
            return
        }

        val pcm = readPcm16(fixture)
        if (pcm.isEmpty()) {
            reporter.record("word-timing", Verdict.SKIP, "fixture has no PCM payload")
            return
        }

        val pipe = ParcelFileDescriptor.createPipe()
        val readEnd = pipe[0]
        val writeEnd = pipe[1]

        val finished = CountDownLatch(1)
        val timingKeys = AtomicReference<List<String>>(emptyList())
        val errorCode = AtomicReference<Int?>(null)
        val transcript = AtomicReference<String?>(null)

        val recognizer = SpeechRecognizer.createSpeechRecognizer(testContext)
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit

            override fun onError(error: Int) {
                errorCode.set(error)
                finished.countDown()
            }

            override fun onResults(results: Bundle?) {
                transcript.set(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.joinToString(" "))
                timingKeys.set(
                    results?.keySet()
                        ?.filter { it.contains("timing", ignoreCase = true) || it.contains("timestamp", ignoreCase = true) }
                        .orEmpty()
                )
                finished.countDown()
            }
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_REQUEST_WORD_TIMING, true)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readEnd)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE)

        // Closing the write end is the documented end of an audio-source session, so `use` is the contract.
        Thread {
            runCatching {
                ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { it.write(pcm) }
            }
        }.start()

        recognizer.startListening(intent)
        val done = finished.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        runCatching { recognizer.destroy() }
        runCatching { readEnd.close() }

        val keys = timingKeys.get()
        val error = errorCode.get()
        val text = transcript.get()
        when {
            !done -> reporter.record(
                "word-timing",
                Verdict.SKIP,
                "no result within ${TIMEOUT_SECONDS}s; recogniser may ignore EXTRA_AUDIO_SOURCE"
            )

            error != null -> reporter.record(
                "word-timing",
                Verdict.SKIP,
                "recognizer error=$error (audio source or word timing unsupported)"
            )

            keys.isNotEmpty() -> reporter.record(
                "word-timing",
                Verdict.PASS,
                "timingKeys=$keys text=${text?.take(80)}"
            )

            else -> reporter.record(
                "word-timing",
                Verdict.SKIP,
                "results returned without word timing; text=${text?.take(80)}"
            )
        }
    }

    /** Canonical 44-byte-header PCM WAV only; the script writes the fixture that way. */
    private fun readPcm16(file: File): ByteArray {
        val bytes = file.readBytes()
        return if (bytes.size > 44) bytes.copyOfRange(44, bytes.size) else ByteArray(0)
    }
}
