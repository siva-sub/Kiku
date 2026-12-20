package com.kiku.app.capture

import com.kiku.core.CaptureTier
import com.kiku.core.Stream
import com.kiku.pipeline.audio.PcmTape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * The orchestration is where a meeting is either kept or lost. Platform sources are replaced by fakes that
 * advance the same session clock, so pause arithmetic, remote-stop behaviour and PCM retention are asserted
 * without a device, while the real AudioRecord path is covered by the instrumentation test.
 */
class CaptureSessionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class ManualClock(var nowNanos: Long = 1_000_000_000L) : () -> Long {
        override fun invoke(): Long = nowNanos
        fun advanceMs(ms: Long) { nowNanos += ms * 1_000_000L }
    }

    private class FakeSource(
        override val stream: Stream,
        private val clock: ManualClock,
        private val chunks: List<ShortArray>,
        private val failOpen: CaptureErrorCode? = null,
        private val chunkDelayMs: Long = 1L
    ) : PcmSource {
        override val silenced: Boolean get() = false
        override var onPlatformStop: ((String) -> Unit)? = null
        private val pending = ArrayDeque(chunks)
        @Volatile private var stopped = true
        @Volatile var failReads = false
        var onOpen: () -> Unit = {}
        var closed = false
        var opened = false
        var startCount = 0

        override fun open() {
            if (failOpen != null) throw CaptureSourceException(failOpen, "no source")
            opened = true
            onOpen()
        }

        override fun start() {
            if (!opened) throw IllegalStateException("not opened")
            stopped = false
            startCount++
        }

        override fun stop() { stopped = true }

        override fun read(buffer: ShortArray): Int {
            if (stopped) return -1
            if (failReads) throw IllegalStateException("microphone taken by another app")
            val next = synchronized(pending) { pending.removeFirstOrNull() }
            if (next == null) {
                Thread.sleep(1)
                return 0
            }
            if (chunkDelayMs > 0) Thread.sleep(chunkDelayMs)
            clock.advanceMs(CaptureAudio.CHUNK_MS.toLong())
            next.copyInto(buffer)
            return next.size
        }

        override fun close() {
            stopped = true
            closed = true
        }

        fun platformStops(reason: String) { onPlatformStop?.invoke(reason) }
    }

    private class RecordingFinalizer(
        private val fail: Boolean = false,
        private val entered: CountDownLatch? = null,
        private val release: CountDownLatch? = null
    ) : AudioFinalizer {
        var meSamples = -1L
        var themSamples = -1L
        var calls = 0

        override fun finalizeAudio(me: PcmTape, them: PcmTape?, output: File): MuxOutcome {
            calls++
            entered?.countDown()
            release?.await(5, TimeUnit.SECONDS)
            meSamples = me.sampleCount()
            themSamples = them?.sampleCount() ?: 0L
            return if (fail) {
                output.delete()
                MuxOutcome(null, "encoder exploded")
            } else {
                output.writeText("m4a")
                MuxOutcome(output, null)
            }
        }
    }

    private class RecordingSink : CaptureSink {
        val samples = mutableListOf<Pair<Stream, Long>>()
        val events = mutableListOf<CaptureEvent>()

        override fun onSamples(stream: Stream, samples: FloatArray, startSample: Long) {
            synchronized(this.samples) { this.samples += stream to startSample }
        }

        override fun onEvent(event: CaptureEvent) {
            synchronized(events) { events += event }
        }

        fun started(): CaptureEvent.Started? =
            synchronized(events) { events.filterIsInstance<CaptureEvent.Started>().lastOrNull() }
    }

    private class RecordingDiagnostics : CaptureDiagnostics {
        val rms = mutableListOf<Triple<Stream, Double, Long>>()
        val silences = mutableListOf<Triple<Stream, Boolean, Boolean>>()
        val errors = mutableListOf<CaptureError>()

        override fun info(message: String) = Unit
        override fun rms(stream: Stream, db: Double, elapsedSec: Long) {
            synchronized(rms) { rms += Triple(stream, db, elapsedSec) }
        }

        override fun silence(stream: Stream, silent: Boolean, platformSilenced: Boolean) {
            synchronized(silences) { silences += Triple(stream, silent, platformSilenced) }
        }

        override fun remoteStopped(stream: Stream, reason: String) = Unit
        override fun error(error: CaptureError) {
            synchronized(errors) { errors += error }
        }
    }

    private class Fixture(
        val clock: ManualClock,
        val dir: File,
        val sink: RecordingSink,
        val diagnostics: RecordingDiagnostics,
        val finalizer: RecordingFinalizer,
        val mic: FakeSource
    )

    private fun fixture(
        tier: CaptureTier = CaptureTier.MIC_ONLY,
        micChunks: Int = 4,
        remote: FakeSource? = null,
        finalizerFails: Boolean = false,
        failOpen: CaptureErrorCode? = null,
        finalizerOverride: RecordingFinalizer? = null
    ): Fixture {
        val clock = ManualClock()
        val dir = File(tmp.root, "session")
        val sink = RecordingSink()
        val diagnostics = RecordingDiagnostics()
        val finalizer = finalizerOverride ?: RecordingFinalizer(finalizerFails)
        val mic = FakeSource(Stream.ME, clock, List(micChunks) { toneChunk() }, failOpen)
        val session = CaptureSession(
            sessionId = "s1",
            tier = tier,
            directory = dir,
            baseName = "meeting",
            meSource = mic,
            remoteFactory = remote?.let { { it } },
            finalizer = finalizer,
            clock = SessionTimebase(clock),
            diagnostics = diagnostics,
            sink = sink,
            onState = { lastState = it },
            wallClockMs = { 1_700_000_000_000L }
        )
        sessions += session
        return Fixture(clock, dir, sink, diagnostics, finalizer, mic)
    }

    private val sessions = mutableListOf<CaptureSession>()
    @Volatile
    private var lastState: CaptureState = CaptureState()

    private fun toneChunk(): ShortArray = ShortArray(CaptureAudio.CHUNK_SAMPLES) { i ->
        if (i % 2 == 0) 8_000 else -8_000
    }

    private fun sinkChunks(f: Fixture, stream: Stream): Int =
        synchronized(f.sink.samples) { f.sink.samples.count { it.first == stream } }

    private fun sinkStarts(f: Fixture, stream: Stream): List<Long> =
        synchronized(f.sink.samples) { f.sink.samples.filter { it.first == stream }.map { it.second } }

    private fun awaitSink(f: Fixture, stream: Stream, count: Int = 1) {
        val deadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < deadline) {
            if (sinkChunks(f, stream) >= count) return
            Thread.sleep(5)
        }
        throw AssertionError("the $stream sink never received $count chunk(s)")
    }

    private fun awaitPhase(phase: CapturePhase) {
        val deadline = System.currentTimeMillis() + 2_000L
        while (lastState.phase != phase && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertEquals(phase, lastState.phase)
    }

    @Test
    fun `state sums per-stream cumulative sink drops without regression or double counting`() {
        val f = fixture()
        val session = sessions.last()
        session.onDropped(Stream.ME, 3L)
        session.onDropped(Stream.THEM, 1L)
        assertEquals(4L, lastState.droppedBlocks)
        session.onDropped(Stream.ME, 3L)
        session.onDropped(Stream.THEM, 2L)
        session.onDropped(Stream.ME, 2L)
        assertEquals(5L, session.state().droppedBlocks)
        assertEquals(5L, lastState.droppedBlocks)
        assertEquals(
            listOf(CaptureEvent.Dropped(Stream.ME, 3), CaptureEvent.Dropped(Stream.THEM, 1),
                CaptureEvent.Dropped(Stream.THEM, 2)),
            f.sink.events
        )
    }

    @Test
    fun `prepared to recording to finished starts and finalizes exactly once`() {
        val f = fixture(micChunks = 6)
        assertNull(sessions.last().open())
        assertEquals(CapturePhase.PREPARED, lastState.phase)
        assertNull(sessions.last().commit())
        assertEquals(CapturePhase.RECORDING, lastState.phase)
        assertEquals(CaptureTier.MIC_ONLY, f.sink.started()?.tier)
        Thread.sleep(50)

        val result = sessions.last().stop()
        assertEquals(CapturePhase.FINISHED, lastState.phase)
        assertTrue(result?.audioFile?.exists() == true)
        assertTrue(result?.micPcm?.exists() == true)
        assertNull(result?.remotePcm)
        assertEquals(1, f.finalizer.calls)
        assertTrue(f.finalizer.meSamples > 0L)
    }

    @Test
    fun `abandoning a prepared session writes nothing and deletes its directory`() {
        val f = fixture()
        sessions.last().open()
        sessions.last().cancel()
        assertEquals(CapturePhase.IDLE, lastState.phase)
        assertTrue(!f.dir.exists())
        assertEquals(0, f.finalizer.calls)
    }

    @Test
    fun `a playback session without a projection fails explicitly instead of recording the mic alone`() {
        val f = fixture(tier = CaptureTier.PLAYBACK)
        sessions.last().open()
        val error = sessions.last().commit()
        assertEquals(CaptureErrorCode.TIER_UNAVAILABLE, error?.code)
        assertEquals(CapturePhase.FAILED, lastState.phase)
        assertTrue(!f.dir.exists())
    }

    @Test
    fun `a mic failure while playback opens cannot start a session without the mic`() {
        val opening = CountDownLatch(1)
        val release = CountDownLatch(1)
        val remote = FakeSource(Stream.THEM, ManualClock(), listOf(toneChunk()))
        remote.onOpen = {
            opening.countDown()
            check(release.await(5, TimeUnit.SECONDS)) { "playback open was not released" }
        }
        val f = fixture(tier = CaptureTier.PLAYBACK, remote = remote)
        val session = sessions.last()
        assertNull(session.open())
        awaitSink(f, Stream.ME)
        val commit = FutureTask { session.commit() }
        Thread(commit, "capture-commit-test").start()
        try {
            assertTrue("playback did not open", opening.await(2, TimeUnit.SECONDS))
            session.onMicFailure(IllegalStateException("microphone disconnected"))
        } finally {
            release.countDown()
        }
        val error = commit.get(5, TimeUnit.SECONDS)
        assertEquals(CaptureErrorCode.MIC_READ_FAILED, error?.code)
        assertEquals(Stream.ME, error?.stream)
        assertFailedStartup(session, f, remote)
    }

    @Test
    fun `projection revoked while playback opens fails startup rather than losing the stop`() {
        val remote = FakeSource(Stream.THEM, ManualClock(), listOf(toneChunk()))
        remote.onOpen = { remote.platformStops("projection-stopped") }
        val f = fixture(tier = CaptureTier.PLAYBACK, remote = remote)
        val session = sessions.last()
        assertNull(session.open())
        awaitSink(f, Stream.ME)
        val error = session.commit()
        assertEquals(CaptureErrorCode.PROJECTION_STOPPED, error?.code)
        assertEquals(Stream.THEM, error?.stream)
        assertFailedStartup(session, f, remote)
    }

    private fun assertFailedStartup(session: CaptureSession, f: Fixture, remote: FakeSource) {
        assertEquals(CapturePhase.FAILED, session.state().phase)
        assertEquals(CapturePhase.FAILED, lastState.phase)
        assertNull(f.sink.started())
        assertTrue("a recorder was left open", f.mic.closed && remote.closed)
        assertTrue("failure retained pre-roll", !f.dir.exists())
        assertNull(session.stop())
        assertEquals(0, f.finalizer.calls)
    }

    @Test
    fun `a projection stop keeps the microphone session and reports the reason`() {
        val remote = FakeSource(Stream.THEM, ManualClock(), List(4) { toneChunk() })
        val f = fixture(tier = CaptureTier.PLAYBACK, remote = remote)
        sessions.last().open()
        assertNull(sessions.last().commit())
        awaitSink(f, Stream.ME, 2)
        awaitSink(f, Stream.THEM, 2)
        val before = sessions.last().state()
        remote.platformStops("projection-stopped")
        val interrupted = lastState
        val result = sessions.last().stop()

        assertTrue(before.remoteLevel > 0f && before.micLevel > 0f)
        assertEquals(CapturePhase.RECORDING, interrupted.phase)
        assertEquals("projection-stopped", interrupted.remoteStoppedReason)
        assertEquals("stopped playback must not show an active signal", 0f, interrupted.remoteLevel, 0f)
        assertEquals(before.micLevel, interrupted.micLevel, 0f)
        assertTrue(f.sink.events.any { it is CaptureEvent.RemoteStopped })

        assertTrue(result?.audioFile?.exists() == true)
        assertEquals(CapturePhase.FINISHED, lastState.phase)
    }

    @Test
    fun `a mux failure retains both pcm tapes and names the reason`() {
        val remoteClock = ManualClock()
        val remote = FakeSource(Stream.THEM, remoteClock, List(4) { toneChunk() })
        val f = fixture(tier = CaptureTier.PLAYBACK, remote = remote, finalizerFails = true)
        sessions.last().open()
        sessions.last().commit()
        Thread.sleep(50)
        val result = sessions.last().stop()

        assertNull(result?.audioFile)
        assertEquals("encoder exploded", result?.failureReason)
        assertTrue(result?.micPcm?.exists() == true)
        assertTrue(result?.remotePcm?.exists() == true)
        assertEquals(CapturePhase.FINISHED, lastState.phase)
        assertTrue(f.finalizer.meSamples > 0L)
        assertTrue(f.finalizer.themSamples > 0L)
    }

    @Test
    fun `paused time is excluded from the result duration`() {
        val f = fixture(micChunks = 20)
        val session = sessions.last()
        session.open()
        session.commit()
        Thread.sleep(30)
        session.pause()
        f.clock.advanceMs(120_000)
        session.resume()
        Thread.sleep(20)
        val result = session.stop()

        assertTrue("duration was ${result?.durationMs}", (result?.durationMs ?: 0L) < 10_000L)
        assertEquals(true, result?.durationMs!! >= 0L)
    }

    @Test
    fun `mute stops the microphone and the muted span is silence in the tape`() {
        val f = fixture(micChunks = 400)
        val session = sessions.last()
        session.open()
        session.commit()
        session.setMuted(true)
        f.clock.advanceMs(2_000)
        session.setMuted(false)
        Thread.sleep(30)
        session.stop()

        assertTrue(f.finalizer.meSamples < 400L * CaptureAudio.CHUNK_SAMPLES)
    }

    @Test
    fun `a muted pause and resume never reopens the microphone until unmute`() {
        val f = fixture(micChunks = 400)
        val session = sessions.last()
        session.open()
        session.commit()
        awaitSink(f, Stream.ME)
        session.setMuted(true)
        assertEquals(1, f.mic.startCount)
        val mutedBytes = File(f.dir, CaptureSession.ME_PCM).length()

        session.pause()
        session.resume()
        assertEquals(CapturePhase.RECORDING, lastState.phase)
        assertTrue("the mute state was lost across pause and resume", lastState.muted)
        assertEquals("a muted resume reopened the microphone", 1, f.mic.startCount)
        assertEquals("a muted resume wrote microphone audio", mutedBytes, File(f.dir, CaptureSession.ME_PCM).length())

        val chunksBeforeUnmute = sinkChunks(f, Stream.ME)
        session.setMuted(false)
        assertEquals("unmuting did not reopen the microphone", 2, f.mic.startCount)
        f.clock.advanceMs(2_000)
        awaitSink(f, Stream.ME, chunksBeforeUnmute + 1)
        assertTrue(session.stop()?.micPcm?.exists() == true)
    }

    @Test
    fun `a recoverable microphone failure pauses the timebase and resume keeps it monotonic`() {
        val f = fixture(micChunks = 400)
        val session = sessions.last()
        session.open()
        session.commit()
        awaitSink(f, Stream.ME)

        f.mic.failReads = true
        awaitPhase(CapturePhase.PAUSED)
        val pausedAt = session.elapsedMs()
        f.clock.advanceMs(120_000)
        assertEquals("wall time during a microphone failure was counted", pausedAt, session.elapsedMs())

        f.mic.failReads = false
        session.resume()
        assertEquals(CapturePhase.RECORDING, lastState.phase)
        assertTrue("elapsed time went backwards across resume", session.elapsedMs() >= pausedAt)
        f.clock.advanceMs(1_000)
        assertEquals("the timebase did not restart after a recoverable failure", pausedAt + 1_000, session.elapsedMs())

        val startsBefore = sinkStarts(f, Stream.ME)
        f.clock.advanceMs(1_000)
        awaitSink(f, Stream.ME, startsBefore.size + 1)
        val allStarts = sinkStarts(f, Stream.ME)
        assertEquals("microphone samples were reordered after resume", allStarts.sorted(), allStarts)
        val result = session.stop()
        assertTrue("a failure pause was counted in the duration", (result?.durationMs ?: Long.MAX_VALUE) < 20_000L)
        assertTrue(
            "resume inserted the excluded pause into the tape",
            f.finalizer.meSamples < 120_000L * CaptureAudio.SAMPLE_RATE_HZ / 1_000L
        )
    }

    @Test
    fun `a pre-commit microphone failure is published after the pre-roll is gone`() {
        val clock = ManualClock()
        val dir = File(tmp.root, "pre-roll")
        val mic = FakeSource(Stream.ME, clock, List(400) { toneChunk() })
        val failures = mutableListOf<Boolean>()
        val session = CaptureSession(
            sessionId = "pre-roll",
            tier = CaptureTier.MIC_ONLY,
            directory = dir,
            baseName = "meeting",
            meSource = mic,
            remoteFactory = null,
            finalizer = RecordingFinalizer(),
            clock = SessionTimebase(clock),
            diagnostics = RecordingDiagnostics(),
            sink = null,
            onState = { state ->
                if (state.phase == CapturePhase.FAILED) synchronized(failures) { failures += dir.exists() }
            },
            wallClockMs = { 0L }
        )
        mic.failReads = true
        assertNull(session.open())
        val deadline = System.currentTimeMillis() + 2_000L
        while (synchronized(failures) { failures.isEmpty() } && System.currentTimeMillis() < deadline) Thread.sleep(5)

        val observed = synchronized(failures) { failures.toList() }
        assertTrue("FAILED was never published", observed.isNotEmpty())
        assertTrue("FAILED was published before the pre-roll was deleted", observed.none { it })
        assertTrue("a failed prepared session left its directory", !dir.exists())
    }

    @Test
    fun `stopping before any audio was captured reports no audio instead of inventing a file`() {
        val f = fixture(micChunks = 0)
        val session = sessions.last()
        session.open()
        assertNull(session.commit())
        val result = session.stop()

        assertNull(result?.audioFile)
        assertEquals("no audio captured", result?.failureReason)
        assertNull(result?.micPcm)
        assertEquals(0, f.finalizer.calls)
    }

    @Test
    fun `cancel while stop is finalizing leaves the recording intact`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finalizer = RecordingFinalizer(entered = entered, release = release)
        val f = fixture(micChunks = 400, finalizerOverride = finalizer)
        val session = sessions.last()
        session.open()
        session.commit()
        awaitSink(f, Stream.ME)

        var stopped: CaptureResult? = null
        val stopper = Thread({ stopped = session.stop() }, "capture-stop-test")
        stopper.start()
        assertTrue("the finalizer was never entered", entered.await(2, TimeUnit.SECONDS))
        session.cancel()
        release.countDown()
        stopper.join(5_000L)

        assertTrue("the stop worker did not finish", !stopper.isAlive)
        assertEquals(1, finalizer.calls)
        assertEquals(CapturePhase.FINISHED, lastState.phase)
        assertTrue("a concurrent cancel deleted the finalized recording", stopped?.audioFile?.exists() == true)
    }

    @Test
    fun `a microphone read failure pauses with a named cause and can resume`() {
        val f = fixture(micChunks = 400)
        val session = sessions.last()
        session.open()
        session.commit()
        f.mic.failReads = true
        Thread.sleep(30)
        assertEquals(CapturePhase.PAUSED, lastState.phase)
        assertEquals(CaptureErrorCode.MIC_READ_FAILED, lastState.error?.code)
        assertTrue(f.sink.events.any { it is CaptureEvent.MicLost })

        f.mic.failReads = false
        session.resume()
        assertEquals(CapturePhase.RECORDING, lastState.phase)
        assertNull(lastState.error)
        f.mic.failReads = true
        Thread.sleep(30)
        assertEquals(CapturePhase.PAUSED, lastState.phase)
    }

    @Test
    fun `a microphone failure before commit fails the prepared session`() {
        val f = fixture(micChunks = 400)
        f.mic.failReads = true
        assertNull(sessions.last().open())
        val deadline = System.currentTimeMillis() + 2_000L
        while (lastState.phase != CapturePhase.FAILED && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(CapturePhase.FAILED, lastState.phase)
        assertEquals(CaptureErrorCode.MIC_READ_FAILED, lastState.error?.code)
        assertTrue("a failed prepared session left its directory", !f.dir.exists())
        val commitError = sessions.last().commit()
        assertEquals(CaptureErrorCode.INTERNAL, commitError?.code)
    }

    @Test
    fun `a failed microphone open is a named failure and leaves no session directory`() {
        val f = fixture(failOpen = CaptureErrorCode.RECORD_AUDIO_PERMISSION)
        val error = sessions.last().open()
        assertEquals(CaptureErrorCode.RECORD_AUDIO_PERMISSION, error?.code)
        assertEquals(CapturePhase.FAILED, lastState.phase)
        assertTrue(!f.dir.exists())
    }

    @Test
    fun `ten seconds of digital silence is reported once, with the platform flag`() {
        val clock = ManualClock()
        val silence = List(500) { ShortArray(CaptureAudio.CHUNK_SAMPLES) }
        val mic = FakeSource(Stream.ME, clock, silence)
        val diagnostics = RecordingDiagnostics()
        val session = CaptureSession(
            sessionId = "silent",
            tier = CaptureTier.MIC_ONLY,
            directory = File(tmp.root, "silent"),
            baseName = "meeting",
            meSource = mic,
            remoteFactory = null,
            finalizer = RecordingFinalizer(),
            clock = SessionTimebase(clock),
            diagnostics = diagnostics,
            sink = null,
            onState = { lastState = it },
            wallClockMs = { 0L }
        )
        session.open()
        session.commit()
        val deadline = System.currentTimeMillis() + 2_000L
        var reported = synchronized(diagnostics.silences) { diagnostics.silences.filter { it.first == Stream.ME } }
        while (reported.isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            reported = synchronized(diagnostics.silences) { diagnostics.silences.filter { it.first == Stream.ME } }
        }
        session.stop()
        assertEquals(1, reported.size)
        assertEquals(true, reported[0].second)
    }

    @Test
    fun `a platform stop is a stop-and-restart interruption and resume does not reattach the remote`() {
        val remote = FakeSource(Stream.THEM, ManualClock(), List(40) { toneChunk() })
        val f = fixture(tier = CaptureTier.PLAYBACK, remote = remote)
        val session = sessions.last()
        session.open()
        assertNull(session.commit())
        awaitSink(f, Stream.THEM)
        remote.platformStops("projection-stopped")
        assertEquals(CaptureRecoveryAction.STOP_AND_RESTART, lastState.interruption?.action)
        assertEquals(true, lastState.interruption?.requiresFreshProjection)
        val startsBefore = remote.startCount

        session.pause()
        session.resume()
        assertEquals(CapturePhase.RECORDING, lastState.phase)
        assertEquals("resume silently reopened a stopped remote source", startsBefore, remote.startCount)
        assertEquals("projection-stopped", lastState.remoteStoppedReason)
        assertEquals(CaptureRecoveryAction.STOP_AND_RESTART, lastState.interruption?.action)
    }

    @Test
    fun `sink chunks carry the common sample index`() {
        val f = fixture(micChunks = 6)
        val session = sessions.last()
        session.open()
        session.commit()
        Thread.sleep(30)
        session.stop()
        val starts = synchronized(f.sink.samples) { f.sink.samples.filter { it.first == Stream.ME }.map { it.second } }
        assertTrue(starts.isNotEmpty())
        assertEquals(starts.sorted(), starts)
        assertEquals(0L, starts.first())
    }
}
