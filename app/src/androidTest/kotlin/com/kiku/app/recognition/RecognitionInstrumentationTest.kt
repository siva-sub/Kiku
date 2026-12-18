package com.kiku.app.recognition

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.core.SlotStatus
import com.kiku.pipeline.asr.AsrCapabilities
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.asr.AsrSlot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.sin

/**
 * Device evidence that Kiku is discoverable as the system recogniser, that external PCM crosses the
 * RecognitionService boundary into the shared ASR port with the caller's masks, and that a finished/cancelled
 * session releases the service slot for the next one.
 */
@RunWith(AndroidJUnit4::class)
class RecognitionInstrumentationTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val appContext = instrumentation.targetContext
    private val slots = CopyOnWriteArrayList<RecordingSlot>()

    @After
    fun tearDown() {
        RecognitionEngines.install(null)
    }

    @Test
    fun `kiku is discoverable as a speech recognition service with metadata`() {
        val query = Intent(RecognitionService.SERVICE_INTERFACE)
        val services = appContext.packageManager.queryIntentServices(query, PackageManager.GET_META_DATA)
        val mine = services.firstOrNull {
            it.serviceInfo.packageName == appContext.packageName &&
                it.serviceInfo.name == KikuRecognitionService::class.java.name
        }
        assertNotNull("Kiku's RecognitionService is not discoverable", mine)
        assertEquals(
            "android.permission.BIND_SPEECH_RECOGNITION_SERVICE",
            mine?.serviceInfo?.permission
        )
        val metadata = mine?.serviceInfo?.metaData
        assertNotNull("missing android.speech metadata", metadata)
        assertTrue("metadata does not point at an XML resource", (metadata?.getInt("android.speech") ?: 0) != 0)
    }

    @Test
    fun `external pcm crosses the service into the asr port with meeting masks`() {
        RecognitionEngines.install { options -> RecordingSlot(options).also { slots += it } }
        val result = recognize(tonePcm(seconds = 1), segmented = false, closeAudio = true)

        assertEquals("", result.error)
        assertEquals("fixture transcription", result.text)
        assertEquals(1, slots.size)
        assertTrue("the slot saw only silence", slots[0].sawNonZero)
        assertFalse("the meeting mask was overwritten", slots[0].options.maskOffensiveWords)
        assertEquals("en-US", slots[0].options.language)
        assertTrue(slots[0].closed)
    }

    @Test
    fun `a segmented caller receives segment results and an end marker`() {
        RecognitionEngines.install { options -> RecordingSlot(options).also { slots += it } }
        val result = recognize(tonePcm(seconds = 1), segmented = true, closeAudio = true)

        assertEquals("", result.error)
        assertEquals("fixture transcription", result.segmentText)
        assertTrue("no end-of-segmented-session marker", result.segmentedEnded)
    }

    @Test
    fun `a cancelled session releases the recogniser for the next one`() {
        RecognitionEngines.install { options -> RecordingSlot(options).also { slots += it } }
        val client = Client()
        val pipe = ParcelFileDescriptor.createPipe()
        instrumentation.runOnMainSync {
            client.recognizer = SpeechRecognizer.createSpeechRecognizer(
                appContext,
                ComponentName(appContext, KikuRecognitionService::class.java)
            )
            client.start(externalRead = pipe[0], segmented = false)
        }
        runCatching { pipe[0].close() }
        Thread.sleep(150)
        instrumentation.runOnMainSync { client.recognizer.cancel() }
        runCatching { pipe[1].close() }
        // Cancellation may or may not produce a callback; the contract under test is that the service slot
        // is released for the next session, checked below.
        client.finished.await(300, TimeUnit.MILLISECONDS)

        val second = recognize(tonePcm(seconds = 1), segmented = false, closeAudio = true)
        assertEquals("", second.error)
        assertEquals("fixture transcription", second.text)
    }

    private class Client {
        lateinit var recognizer: SpeechRecognizer
        val results = CountDownLatch(1)
        val errors = AtomicInteger(0)
        val text = AtomicReference("")
        val segmentText = AtomicReference("")
        val segmentedEnded = java.util.concurrent.atomic.AtomicBoolean(false)
        val finished = CountDownLatch(1)

        fun start(externalRead: ParcelFileDescriptor, segmented: Boolean) {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
                putExtra(RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS, false)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, externalRead)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, PCM_16BIT)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16_000)
                putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, segmented)
            }
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
                override fun onPartialResults(partialResults: Bundle?) = Unit

                override fun onResults(results: Bundle?) {
                    text.set(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty())
                    this@Client.results.countDown()
                    finished.countDown()
                }

                override fun onSegmentResults(segmentResults: Bundle) {
                    segmentText.set(
                        segmentResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    )
                }

                override fun onEndOfSegmentedSession() {
                    segmentedEnded.set(true)
                    results.countDown()
                    finished.countDown()
                }

                override fun onError(error: Int) {
                    errors.set(error)
                    results.countDown()
                    finished.countDown()
                }
            })
            recognizer.startListening(intent)
        }
    }

    private data class Outcome(
        val text: String,
        val segmentText: String,
        val segmentedEnded: Boolean,
        val error: String
    )

    private fun recognize(audio: ByteArray, segmented: Boolean, closeAudio: Boolean): Outcome {
        val pipe = ParcelFileDescriptor.createPipe()
        val client = Client()
        var outcome = Outcome("", "", false, "")
        instrumentation.runOnMainSync {
            client.recognizer = SpeechRecognizer.createSpeechRecognizer(
                appContext,
                ComponentName(appContext, KikuRecognitionService::class.java)
            )
            client.start(externalRead = pipe[0], segmented = segmented)
        }
        // Keep the read end alive until startListening has parcelled it; closing it early makes the service
        // see a bad file descriptor (and the writer fails with EPIPE).
        val writer = Thread {
            FileOutputStream(pipe[1].fileDescriptor).use { it.write(audio) }
        }
        writer.start()
        if (closeAudio) writer.join(5_000L)
        if (!client.results.await(15, TimeUnit.SECONDS)) {
            // A caller may also finish by stopping; try that once before reporting a timeout.
            instrumentation.runOnMainSync { runCatching { client.recognizer.stopListening() } }
            if (!client.results.await(5, TimeUnit.SECONDS)) {
                outcome = Outcome("", "", false, "timeout")
            }
        }
        if (outcome.error != "timeout") {
            outcome = Outcome(
                client.text.get(),
                client.segmentText.get(),
                client.segmentedEnded.get(),
                client.errors.get().takeIf { it != 0 }?.toString().orEmpty()
            )
        }
        instrumentation.runOnMainSync { runCatching { client.recognizer.destroy() } }
        runCatching { pipe[0].close() }
        runCatching { pipe[1].close() }
        return outcome
    }

    private fun tonePcm(seconds: Int): ByteArray {
        val frames = 16_000 * seconds
        val bytes = ByteArray(frames * 2)
        for (i in 0 until frames) {
            val value = (6_000 * sin(2 * PI * 440.0 * i / 16_000.0)).toInt()
            bytes[i * 2] = (value and 0xFF).toByte()
            bytes[i * 2 + 1] = ((value shr 8) and 0xFF).toByte()
        }
        return bytes
    }

    private class RecordingSlot(private val recognitionOptions: RecognitionOptions) : AsrSlot {
        override val displayName: String = "instrumentation ASR"
        override val capabilities: AsrCapabilities = AsrCapabilities()
        override fun status(): SlotStatus = SlotStatus.Ready
        val options: AsrOptions = RecognitionProtocol.asrOptions(recognitionOptions)
        @Volatile var sawNonZero = false
        @Volatile var closed = false

        override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) = Unit

        override suspend fun transcribe(
            samples: FloatArray,
            previousContext: String?,
            options: AsrOptions
        ): String {
            sawNonZero = samples.any { it != 0f }
            return "fixture transcription"
        }

        override fun close() {
            closed = true
        }
    }
}
