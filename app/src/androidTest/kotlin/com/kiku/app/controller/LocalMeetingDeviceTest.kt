package com.kiku.app.controller

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.BuildConfig
import com.kiku.app.KikuControllerHost
import com.kiku.app.audio.CleanWave
import com.kiku.app.models.OfflineSpeech
import com.kiku.app.player.ListenTrack
import com.kiku.app.player.SessionPlayer
import com.kiku.core.PlaybackState
import com.kiku.core.Stream
import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.asr.BufferedSpeechWorker
import com.kiku.pipeline.asr.LiveSegment
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Lab-only. No permissions, microphone, network provider, app data from another install or real names. */
class LocalMeetingDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun publicSwitchAndStereoPlayback() {
        assumeTrue(BuildConfig.DEBUG && context.packageName == "com.kiku.app.offline.full.lab116")
        val en = publicPcm("en", "6bc58a4efdf20daac252b6b1502632601a71efe0308f6757dc1eda34891a7e4f")
        val zh = publicPcm("zh", "668bf8df51a10027b84d5d8816a1ce11ae93545538dc05cfe2aa6811d399c250")
        val report = File(context.filesDir, "checks.txt")
        report.writeText("")
        runBlocking(Dispatchers.IO) {
            val clip = File(context.cacheDir, "silent stereo.wav")
            RandomAccessFile(clip, "rw").use { file ->
                file.setLength(0)
                val wav = CleanWave(file)
                wav.append(ShortArray(32_000), 2)
                wav.seal(16_000)
            }
            withContext(Dispatchers.Main) {
                val player = SessionPlayer(context, this)
                try {
                    player.load(clip, 1_000L)
                    withTimeout(15_000L) { while (player.audioVersions == null) delay(30) }
                    for (track in ListenTrack.entries) {
                        player.listen(track)
                        player.seekTo(0)
                        player.play()
                        withTimeout(10_000L) {
                            while (player.cursor.state != PlaybackState.ENDED) {
                                check(player.playbackError == null) { "playback $track failed" }
                                delay(60)
                            }
                        }
                        report.appendText("$track playback ended\n")
                    }
                } finally { player.release() }
            }
            val controller = checkNotNull(KikuControllerHost.controllerOrNull())
            val ids = OfflineSpeech.packs(true).map { it.pack.id }.toSet()
            withTimeout(240_000L) {
                controller.state.first { s ->
                    check(s.models.none { it.state is ModelUiState.Failed })
                    s.models.isNotEmpty() && s.models.all { it.installed } && ids.containsAll(s.models.map { it.pack.id })
                }
            }
            val env = AppEnvironment(context.applicationContext)
            try {
                check(env.gateway.selected(Role.ASR).providerClass == ProviderClass.ON_DEVICE)
                val both = en + FloatArray(24_000) + zh + FloatArray(16_000)
                repeat(3) { index ->
                    if (index == 1) {
                        val start = SystemClock.elapsedRealtime()
                        check(env.warmSpeech()?.await() == true)
                        report.appendText("warmupMs=${SystemClock.elapsedRealtime() - start}\n")
                    }
                    val tape = Tape(both, paced = index < 2)
                    withTimeout(160_000L) {
                        env.withModelStage(ModelStage.LIVE) { trial(env, tape, report, index) }
                    }
                    check(!env.modelLane.busy && RuntimeBudget.residentBytes(env) == 0L)
                }
                val collision = FloatArray(53_000) { (en[18_000 + it] + zh[7_000 + it]) * 0.5f }
                val repeated = both + en + FloatArray(18_000) + collision + FloatArray(16_000)
                withTimeout(180_000L) { replay(env, repeated, report) }
            } finally { env.scope.cancel(); env.models.close() }
        }
    }

    private suspend fun trial(env: AppEnvironment, tape: Tape, out: File, index: Int) {
        val runtime = SpeechRuntimes(env, ProviderActions(env))
        check(runtime.readiness() == null)
        val sources = mapOf(Stream.ME to tape)
        var active: LiveRuntimes? = null
        var voices: VoiceAttribution? = null
        var first = -1L
        val lines = mutableListOf<LiveSegment>()
        try {
            coroutineScope {
                val worker = BufferedSpeechWorker(this)
                val live = runtime.live("fixture-$index", sources, worker) { _, _, text ->
                    if (text.isNotBlank() && first < 0) first = tape.wall()
                }
                active = live
                val match = live.readyVoices(env, worker)
                voices = match
                out.appendText("voiceSetupMs=${tape.wall()} PSS=${pss()}\n")
                out.appendText("$index loadedMs=${tape.wall()} routed=${live.routedPackId != null}\n")
                check(live.routedPackId != null)
                env.tail(sources, live, worker, tape::done) { line ->
                    lines += line
                    val vote = match.routed(line)?.decision
                    val tag = vote?.label?.javaClass?.simpleName
                    out.appendText("speaker=$tag PSS=${pss()} ")
                    out.appendText("${line.span.startMs}..${line.span.endMs} at ${tape.wall()} " +
                        "${line.decoderName} chars=${line.text.length} han=${line.text.count { it.code in 0x4e00..0x9fff }}\n")
                }
            }
            check(tape.position == tape.samples.size)
            check(lines.any { it.text.any { c -> c in 'a'..'z' || c in 'A'..'Z' } })
            check(lines.any { it.text.any { c -> c.code in 0x4e00..0x9fff } })
        } finally {
            voices?.close()
            active?.close()
            out.appendText("$index consumed=${tape.position}/${tape.samples.size} first=${first} total=${tape.wall()}\n")
        }
    }

    /** Exercise a fresh, empty journal and the actual deferred replay path, without a microphone. */
    private suspend fun replay(env: AppEnvironment, pcm: FloatArray, out: File) {
        val id = java.util.UUID.randomUUID().toString()
        val directory = env.store.audioDirectory(id).apply { mkdirs() }
        val bytes = ByteBuffer.allocate(2 * pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        pcm.forEach { bytes.putShort((it * 32768).toInt().toShort()) }
        File(directory, "me.pcm").writeBytes(bytes.array())
        check(directory.canonicalFile == directory.absoluteFile) { "Recording directory alias" }
        val marker = DeferredSpeech(directory)
        marker.queue(room = false)
        val meta = com.kiku.core.SessionMeta(id, 1L, 1L + pcm.size / 16, phase = com.kiku.core.SessionPhase.DONE)
        env.store.writeMeeting(meta, "Public clips", null, emptyList())
        env.update { it.copy(importingAudio = true, reprocessing = true, liveSessionId = id) }
        val start = SystemClock.elapsedRealtime()
        val original = File(directory, "meeting.m4a")
        val version = env.queuedAudio(id, original)
        TranscriptReplay(env, ProviderActions(env)).create(id, original, ProviderClass.ON_DEVICE, null, version)
        val turns = env.store.transcript(id)
        val voices = turns.map { it.speaker }.distinct()
        out.appendText("replayMs=${SystemClock.elapsedRealtime() - start} turns=${turns.size} " +
            "speakers=${voices.size} PSS=${pss()}\n")
        check(turns.size >= 2 && voices.none { it == com.kiku.core.SpeakerLabel.You })
        check(marker.clear() && !DeferredSpeech(directory).exists)
        val history = com.kiku.pipeline.session.TranscriptHistory(env.store)
        check(history.list(id).size >= 2)
        check(!env.modelLane.busy && RuntimeBudget.residentBytes(env) == 0L)
    }

    private fun pss() = android.os.Debug.getPss() / 1024

    private fun publicPcm(name: String, expected: String): FloatArray {
        val bytes = File(context.filesDir, "public-$name.wav").readBytes()
        check(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) } == expected)
        val offset = bytes.decodeToString(0, 128).indexOf("data")
        check(offset in 12..118)
        val pcm = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val samples = pcm.getInt(offset + 4) / 2
        return FloatArray(samples) { pcm.getShort(offset + 8 + it * 2) / 32768f }
    }

    private class Tape(val samples: FloatArray, val paced: Boolean) : AudioSource {
        private val start = SystemClock.elapsedRealtime()
        var position = 0
        fun wall() = SystemClock.elapsedRealtime() - start
        fun done() = sampleCount == samples.size.toLong()
        override val sampleCount get() = if (paced) minOf(samples.size.toLong(), wall() * 16) else samples.size.toLong()
        override fun read(startSample: Long, count: Int): FloatArray {
            check(startSample == position.toLong())
            position += count
            return samples.copyOfRange(position - count, position)
        }
    }
}
