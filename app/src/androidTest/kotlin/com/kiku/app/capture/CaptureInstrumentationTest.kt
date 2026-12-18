package com.kiku.app.capture

import android.Manifest
import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.IBinder
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.core.CaptureTier
import com.kiku.pipeline.audio.PcmTape
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sqrt
import kotlin.math.sin

/**
 * Device-only evidence for the capture layer: AudioRecord lifecycle, the foreground service's record-stop-record
 * reset (it stays bound between sessions), and the AAC channel layout. Run with the emulator owned by the parent.
 */
@RunWith(AndroidJUnit4::class)
class CaptureInstrumentationTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val appContext = instrumentation.targetContext
    private var connection: ServiceConnection? = null

    @After
    fun tearDown() {
        connection?.let { runCatching { appContext.unbindService(it) } }
        connection = null
        // Android kills this UID when RECORD_AUDIO is revoked. The external runner restores the original
        // grant after instrumentation exits; revoking here kills the next test instead of testing capture.
    }

    @Test
    fun `microphone source opens reads and stops`() {
        grantMicrophone()
        val source = MicrophoneSource(appContext)
        try {
            source.open()
            source.start()
            val buffer = ShortArray(CaptureAudio.CHUNK_SAMPLES)
            var readSamples = 0
            val deadline = System.currentTimeMillis() + 5_000L
            while (readSamples == 0 && System.currentTimeMillis() < deadline) {
                val read = source.read(buffer)
                if (read < 0) break
                readSamples += read
            }
            assertTrue("the microphone read path returned no samples", readSamples > 0)
        } finally {
            source.stop()
            source.close()
        }
    }

    @Test
    fun `a prepared session can be stopped and replaced`() {
        grantMicrophone()
        val service = bindService()
        val states = CopyOnWriteArrayList<CaptureState>()
        val root = File(appContext.filesDir, "capture-it-${System.nanoTime()}")
        try {
            assertNull(service.prepare(CaptureRequest("it-one", CaptureTier.MIC_ONLY, outputRoot = root)) { states += it })
            val beforeStop = states.size
            service.stop()
            waitFor("first session did not stop") {
                // prepare also publishes IDLE: only a NEW terminal state proves teardown finished.
                states.drop(beforeStop).any { it.phase == CapturePhase.IDLE || it.phase == CapturePhase.FINISHED }
            }

            // The service stays bound after stopSelf, so this is the regression the parent hit: prepare must work.
            assertNull(service.prepare(CaptureRequest("it-two", CaptureTier.MIC_ONLY, outputRoot = root)) { states += it })
            assertTrue(
                "the second session never prepared: ${states.map { it.phase }}",
                waitFor("second session did not prepare") {
                    states.any { it.sessionId == "it-two" && it.phase == CapturePhase.PREPARED }
                }
            )
            service.cancel()
            waitFor("second session did not cancel") {
                states.lastOrNull()?.phase == CapturePhase.IDLE
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `stopping and cancelling together leave one terminal session and allow the next prepare`() {
        grantMicrophone()
        val service = bindService()
        val states = CopyOnWriteArrayList<CaptureState>()
        val root = File(appContext.filesDir, "capture-race-${System.nanoTime()}")
        try {
            assertNull(service.prepare(CaptureRequest("race-one", CaptureTier.MIC_ONLY, outputRoot = root)) { states += it })
            val seenBeforeRace = states.size
            val start = CountDownLatch(1)
            val stopper = Thread({ start.await(2, TimeUnit.SECONDS); service.stop() }, "capture-stop-race")
            val canceller = Thread({ start.await(2, TimeUnit.SECONDS); service.cancel() }, "capture-cancel-race")
            stopper.start()
            canceller.start()
            start.countDown()
            stopper.join(5_000L)
            canceller.join(5_000L)
            assertFalse("the stop command did not return", stopper.isAlive)
            assertFalse("the cancel command did not return", canceller.isAlive)
            waitFor("the stop/cancel race published no terminal state") {
                states.drop(seenBeforeRace).any { it.phase == CapturePhase.IDLE || it.phase == CapturePhase.FINISHED }
            }

            // The terminal state is published only after the session slot is reset, so this prepare must work.
            assertNull(
                "the next prepare ran while the previous session was still closing",
                service.prepare(CaptureRequest("race-two", CaptureTier.MIC_ONLY, outputRoot = root)) { states += it }
            )
            val seenBeforeCancel = states.size
            service.cancel()
            waitFor("the session after the race did not cancel") {
                states.drop(seenBeforeCancel).any { it.phase == CapturePhase.IDLE }
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `the capture service declares capture and post-processing foreground types`() {
        val info = appContext.packageManager.getServiceInfo(
            ComponentName(appContext, CaptureService::class.java),
            PackageManager.GET_META_DATA
        )
        val types = info.foregroundServiceType
        assertTrue("microphone type is not declared", types and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE != 0)
        assertTrue("mediaProjection type is not declared", types and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION != 0)
        assertTrue("dataSync type is not declared", types and ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC != 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            assertTrue(
                "mediaProcessing type is not declared",
                types and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING != 0
            )
        }
    }

    @Test
    fun `the processing notification drops recording controls and opens Kiku`() {
        val notification = CaptureNotification.buildProcessing(appContext, "Refining meeting")
        assertEquals(
            CaptureNotification.PROCESSING_TEXT,
            notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        )
        val actions = notification.actions.orEmpty().map { it.title?.toString() }
        assertTrue("processing notification kept capture controls", actions.none { it == "Pause" || it == "Mute" || it == "Stop" })
        assertEquals(listOf("Open Kiku"), actions)
        assertTrue("processing notification is not ongoing", notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertNotNull("processing notification cannot open Kiku", notification.contentIntent)
    }

    @Test
    fun `keep processing is safe from a worker thread`() {
        val coordinator = CaptureCoordinator(appContext)
        val done = CountDownLatch(1)
        val worker = Thread(
            {
                coordinator.keepProcessing("processing-test", enabled = true)
                done.countDown()
            },
            "capture-keep-processing"
        )
        worker.start()
        assertTrue("keepProcessing blocked the worker", done.await(2, TimeUnit.SECONDS))
        instrumentation.runOnMainSync {
            coordinator.keepProcessing("processing-test", enabled = false)
            coordinator.release()
        }
    }

    @Test
    fun `coordinator await is tied to the prepared session`() = runBlocking {
        grantMicrophone()
        val coordinator = CaptureCoordinator(appContext)
        val root = File(appContext.filesDir, "capture-coord-${System.nanoTime()}")
        try {
            val request = CaptureRequest("coordinator-one", CaptureTier.MIC_ONLY, outputRoot = root)
            val outcome = coordinator.prepare(request)
            assertTrue(
                "prepare was rejected: $outcome",
                outcome is PrepareOutcome.Prepared || outcome is PrepareOutcome.Binding
            )
            waitFor("coordinator never prepared") {
                coordinator.state.value.sessionId == request.sessionId &&
                    coordinator.state.value.phase == CapturePhase.PREPARED
            }
            val finished = async { coordinator.awaitFinished() }
            delay(250)
            assertFalse("awaitFinished returned before the session ended", finished.isCompleted)
            coordinator.cancel()
            assertNull(finished.await())
        } finally {
            instrumentation.runOnMainSync { coordinator.release() }
            root.deleteRecursively()
        }
    }

    @Test
    fun `m4a keeps the microphone on the left and the remote on the right`() {
        val directory = File(appContext.cacheDir, "mux-${System.nanoTime()}")
        directory.mkdirs()
        try {
            val me = File(directory, "me.pcm")
            val them = File(directory, "them.pcm")
            PcmTape(me).append(tone(frames = 16_000, amplitude = 6_000))
            PcmTape(them).append(tone(frames = 16_000, amplitude = 12_000))
            val output = File(directory, "meeting.m4a")

            val outcome = M4aMuxer().finalizeAudio(PcmTape(me), PcmTape(them), output)
            assertNull(outcome.failureReason)
            assertTrue(output.exists() && output.length() > 0L)

            val decoded = decode(output)
            assertEquals(16_000, decoded.sampleRate)
            assertEquals(2, decoded.channels)
            val levels = levels(decoded)
            assertTrue("left channel was silent: ${levels.first}", levels.first > 100.0)
            assertTrue(
                "channels were not distinct (left=${levels.first}, right=${levels.second})",
                levels.second > levels.first * 1.5
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun bindService(): CaptureService {
        val latch = CountDownLatch(1)
        var found: CaptureService? = null
        val serviceConnection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder?) {
                found = (binder as? CaptureService.LocalBinder)?.service()
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) {
                found = null
            }
        }
        connection = serviceConnection
        assertTrue(appContext.bindService(IntentFactory.capture(appContext), serviceConnection, Context.BIND_AUTO_CREATE))
        assertTrue("capture service did not bind", latch.await(5, TimeUnit.SECONDS))
        return found ?: error("capture service binder was null")
    }

    private fun grantMicrophone() {
        val automation = instrumentation.uiAutomation
        // ColorOS denies UiAutomation.grantRuntimePermission to the test process; fall back to a shell grant.
        val granted = runCatching {
            automation.grantRuntimePermission(appContext.packageName, Manifest.permission.RECORD_AUDIO)
        }.isSuccess
        if (!granted) {
            automation.executeShellCommand(
                "pm grant ${appContext.packageName} ${Manifest.permission.RECORD_AUDIO}"
            ).close()
        }
        org.junit.Assume.assumeTrue(
            "microphone permission cannot be granted on this OEM",
            appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        )
    }

    private fun waitFor(message: String, timeoutMs: Long = 5_000L, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(20)
        }
        error(message)
    }

    private fun tone(frames: Int, amplitude: Int): ShortArray =
        ShortArray(frames) { i -> (amplitude * sin(2 * PI * 440.0 * i / 16_000.0)).toInt().toShort() }

    private data class Decoded(val channels: Int, val sampleRate: Int, val samples: ShortArray)

    private fun decode(file: File): Decoded {
        val extractor = MediaExtractor()
        extractor.setDataSource(file.absolutePath)
        val trackIndex = (0 until extractor.trackCount).first { index ->
            extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        }
        val format = extractor.getTrackFormat(trackIndex)
        extractor.selectTrack(trackIndex)
        val mime = format.getString(MediaFormat.KEY_MIME) ?: error("no audio mime")
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()
        val bytes = ByteArrayOutputStream()
        val info = MediaCodec.BufferInfo()
        var end = false
        val deadline = System.currentTimeMillis() + 10_000L
        while (!end && System.currentTimeMillis() < deadline) {
            val inputIndex = codec.dequeueInputBuffer(10_000L)
            if (inputIndex >= 0) {
                val input = codec.getInputBuffer(inputIndex) ?: error("null decoder input")
                val size = extractor.readSampleData(input, 0)
                if (size < 0) {
                    codec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                } else {
                    codec.queueInputBuffer(inputIndex, 0, size, extractor.sampleTime, 0)
                    extractor.advance()
                }
            }
            when (val outputIndex = codec.dequeueOutputBuffer(info, 10_000L)) {
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    channels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    sampleRate = codec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                }
                else -> if (outputIndex >= 0) {
                    if (info.size > 0) {
                        val output = codec.getOutputBuffer(outputIndex) ?: error("null decoder output")
                        val chunk = ByteArray(info.size)
                        output.position(info.offset)
                        output.get(chunk)
                        bytes.write(chunk)
                    }
                    codec.releaseOutputBuffer(outputIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) end = true
                }
            }
        }
        codec.stop()
        codec.release()
        extractor.release()
        val pcm = bytes.toByteArray()
        val samples = ShortArray(pcm.size / 2) { i ->
            val low = pcm[i * 2].toInt() and 0xFF
            val high = pcm[i * 2 + 1].toInt()
            ((high shl 8) or low).toShort()
        }
        return Decoded(channels, sampleRate, samples)
    }

    private fun levels(decoded: Decoded): Pair<Double, Double> {
        val frames = decoded.samples.size / decoded.channels
        val skip = minOf(4_096, frames / 2)
        var left = 0.0
        var right = 0.0
        var counted = 0
        for (frame in skip until frames) {
            left += decoded.samples[frame * 2].toDouble() * decoded.samples[frame * 2]
            right += decoded.samples[frame * 2 + 1].toDouble() * decoded.samples[frame * 2 + 1]
            counted++
        }
        if (counted == 0) return 0.0 to 0.0
        return sqrt(left / counted) to sqrt(right / counted)
    }

    /** Keeps the Intent construction out of the test bodies; the service is the app's own class. */
    private object IntentFactory {
        fun capture(context: Context) =
            android.content.Intent(context, CaptureService::class.java).setAction(CaptureService.ACTION_COMMIT)
    }
}
