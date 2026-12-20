package com.kiku.app.controller

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.BuildConfig
import com.kiku.app.KikuControllerHost
import com.kiku.app.models.OfflineSpeech
import com.kiku.core.CaptureTier
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.Stream
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.session.TranscriptHistory
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Two pinned synthetic voices only. No capture, playback, imports, enrollment or network requests. */
@RunWith(AndroidJUnit4::class)
class DualReplayPhoneTest {
    @Test fun recoversQuietConcurrentTurn() = runBlocking(Dispatchers.IO) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(InstrumentationRegistry.getArguments().getString("kiku.dual") == "1")
        check(BuildConfig.DEBUG && context.packageName == "com.kiku.app.offline.speech")
        val controller = checkNotNull(KikuControllerHost.controllerOrNull())
        val expected = OfflineSpeech.packs(BuildConfig.OFFLINE_EDITION == "full").size
        withTimeout(240_000L) {
            controller.state.first { state ->
                check(state.models.none { it.state is ModelUiState.Failed })
                state.models.size == expected && state.models.all { it.installed }
            }
        }
        val env = AppEnvironment(context.applicationContext)
        val id = UUID.randomUUID().toString()
        try {
            check(env.gateway.selected(Role.ASR).providerClass == ProviderClass.ON_DEVICE)
            env.update { it.copy(reprocessing = true, liveSessionId = id) }
            val meta = SessionMeta(id, 1000, 8400, captureTier = CaptureTier.PLAYBACK, phase = SessionPhase.DONE)
            env.store.writeMeeting(meta, "Fixture", null, emptyList())
            val dir = env.store.audioDirectory(id).apply { mkdirs() }
            fun add(name: String, sha: String) {
                val bytes = File(context.filesDir, name).readBytes()
                val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
                check(sha == digest.joinToString("") { "%02x".format(it) })
                File(dir, name).writeBytes(bytes)
            }
            add("me.pcm", "0be0dea72b82885a97d41ad03eee605672fd5db9a5dbd71ca47479e429faf6c8")
            add("them.pcm", "7a7091cd8f8ba89982afa24984c2d4c310ac4925b66b374b7f06c1e0da88f411")
            val replay = TranscriptReplay(env, ProviderActions(env))
            replay.create(id, File(dir, "recording.m4a"), ProviderClass.ON_DEVICE, null)
            val rows = env.store.transcript(id)
            val mic = rows.filter { it.stream == Stream.ME }
            val media = rows.filter { it.stream == Stream.THEM }
            check(mic.any { a -> media.any { b -> minOf(a.endMs, b.endMs) - maxOf(a.startMs, b.startMs) > 1000 } })
            check(mic.any { it.displayText.contains("tomorrow", ignoreCase = true) })
            check(media.any { it.displayText.contains("report", ignoreCase = true) })
            check(TranscriptHistory(env.store).list(id).size == 2)
        } finally {
            env.store.delete(id)
            env.scope.cancel()
            env.models.close()
        }
    }
}
