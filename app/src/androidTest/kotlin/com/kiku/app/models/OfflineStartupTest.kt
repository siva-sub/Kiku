package com.kiku.app.models

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.BuildConfig
import com.kiku.app.KikuControllerHost
import com.kiku.app.controller.MeetingLanguage
import com.kiku.app.controller.ModelUiState
import com.kiku.app.models.runtime.ModelRuntimeChecker
import com.kiku.app.models.runtime.ModelRuntimeHealth
import com.kiku.core.SlotName
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/** Explicitly run against a new isolated edition only. No microphone, key, external storage or real meetings. */
@RunWith(AndroidJUnit4::class)
class OfflineStartupTest {
    @Test fun coldStartPreparesAndRunsLocalModels() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(OfflineSpeech.bundled && args.getString("kiku.offlineProbe") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(context.packageName.startsWith("com.kiku.app.offline."))
        val controller = checkNotNull(KikuControllerHost.controllerOrNull())
        val fixture = File(context.filesDir, "public-en.wav")
        val digest = MessageDigest.getInstance("SHA-256").digest(fixture.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals("6bc58a4efdf20daac252b6b1502632601a71efe0308f6757dc1eda34891a7e4f", digest)
        val full = BuildConfig.OFFLINE_EDITION == "full"
        val expected = OfflineSpeech.packs(full).map { it.pack.id }
        val state = withTimeout(180_000L) {
            controller.state.first { state ->
                check(state.models.none { it.state is ModelUiState.Failed }) { state.models.map { it.state } }
                state.models.size == expected.size && state.models.all { it.installed }
            }
        }
        assertEquals(expected.toSet(), state.selectedModels.values.toSet())
        assertTrue(state.providers.none { it.hasKey })
        assertTrue(!state.krokoEnabled)
        controller.chooseMeetingLanguages(setOf(MeetingLanguage.MANDARIN, MeetingLanguage.TAMIL))
        assertTrue(state.amberNetEnabled && state.fastOverlap)
        controller.chooseMeetingLanguages(controller.state.value.meetingLanguages, amberNetEnabled = false)
        assertTrue(!controller.state.value.amberNetEnabled && controller.state.value.fastOverlap)
        controller.chooseMeetingLanguages(controller.state.value.meetingLanguages, amberNetEnabled = true)
        assertTrue(controller.state.value.amberNetEnabled)
        controller.setAiEnabled(false)
        assertTrue(controller.state.value.fastOverlap && !controller.state.value.aiEnabled)
        assertEquals(2, controller.state.value.meetingLanguages.size)
        controller.setAiEnabled(true)
        AndroidModelRepository(context).use { repo ->
            for (pack in repo.packs()) {
                val text = pack.slot in setOf(SlotName.NOTES, SlotName.EMBEDDING)
                val result = if (text) {
                    controller.checkModelRuntime(pack.id)
                    val checked = withTimeout(240_000L) { controller.state.first { current ->
                        check(current.modelChecks.error == null) { current.modelChecks.error.orEmpty() }
                        current.modelChecks.results[pack.id] != null && current.modelChecks.runningPackId == null
                    } }
                    checked.modelChecks.results.getValue(pack.id)
                } else checkNotNull(repo.lease(pack.id)).use { lease ->
                    ModelRuntimeChecker().check(lease, "offline-smoke", speechFixture = fixture)
                }
                assertEquals("${pack.id}: ${result.failure}", ModelRuntimeHealth.INFERENCE_CHECKED, result.health)
                println("${pack.id}: ${result.health}")
            }
        }
    }

    /** Exercise the same content-URI path used by the picker and recorder, without microphone permission. */
    @Test fun transcribeAndReopenWavAndRecorderM4a() = runBlocking {
        assumeTrue(OfflineSpeech.bundled && InstrumentationRegistry.getArguments().getString("kiku.offlineProbe") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(context.packageName.startsWith("com.kiku.app.offline."))
        val controller = checkNotNull(KikuControllerHost.controllerOrNull())
        val dir = File(context.cacheDir, "exports").also { it.mkdirs() }
        var recording = File(context.filesDir, "public-en.wav")
        val digest = MessageDigest.getInstance("SHA-256").digest(recording.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals("6bc58a4efdf20daac252b6b1502632601a71efe0308f6757dc1eda34891a7e4f", digest)
        val saved = mutableSetOf<String>()
        withTimeout(180_000L) { controller.state.first { it.models.isNotEmpty() && it.models.all { row -> row.installed } } }
        controller.setAiEnabled(false)
        for (extension in listOf("wav", "m4a")) {
            val incoming = recording.copyTo(File(dir, "probe.$extension"))
            val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", incoming)
            controller.importAudio(uri)
            val active = withTimeout(15_000L) { controller.state.first {
                check(it.error == null) { it.error.orEmpty() }
                it.liveSessionId != null
            } }
            assertTrue(active.importingAudio && active.liveSessionId !in saved)
            val observed = linkedSetOf<Pair<String?, String>>()
            val result = withTimeout(150_000L) { controller.state.first { state ->
                if (state.provisional.isNotBlank()) {
                    observed += state.provisionalId to state.provisional
                    assertTrue(state.provisionalId != null)
                    assertTrue(state.transcript.none { it.id == state.provisionalId })
                }
                check(state.error == null) { state.error.orEmpty() }
                !state.importingAudio && state.liveSessionId == null && state.document?.id == active.liveSessionId
            } }
            val document = checkNotNull(result.document)
            saved += document.id
            assertTrue(document.transcript.any { it.displayText.isNotBlank() && it.droppedReason == null })
            assertTrue(document.transcript.none { it.speaker == com.kiku.core.SpeakerLabel.You })
            assertTrue(result.suggestions.isEmpty() && result.pendingEgressRole == null)
            recording = checkNotNull(document.audioFile)
            assertTrue(recording.length() > 1024L)
            assertTrue(result.provisional.isBlank())
            println("$extension distinct draft states: ${observed.size}; committed: ${document.transcript.size}")
            if (extension == "wav") {
                assertTrue("Expected incremental speech before the committed transcript", observed.size >= 2)
                val original = document.transcriptVersions.single()
                val events = controller.checkTurnAudio(document.id, null, 0, 4000, expression = false)
                assertTrue(events.problem.orEmpty(), events.problem == null && events.expression == null)
                val clip = requireNotNull(com.kiku.app.audio.readClip16k(recording, 1000, 3500))
                AndroidModelRepository(context).use { models ->
                    requireNotNull(models.lease(com.kiku.pipeline.model.KikuCatalogue.VERIFIED_FINAL)).use { lease ->
                        val result = com.kiku.app.controller.classifyClip(lease.files, clip, 1000, 3500, true) {}
                        assertTrue(result.problem.orEmpty(), result.problem == null && result.events.isEmpty())
                    }
                }
                assertTrue(events.events.all { it.startMs >= 0 && it.endMs <= 4000 })
                assertTrue(controller.state.value.pendingEgressRole == null)
                assertEquals(document.transcript, controller.state.value.document?.transcript)
                val hash = MessageDigest.getInstance("SHA-256").digest(recording.readBytes())
                controller.rerunTranscript(document.id, MeetingLanguage.ENGLISH)
                val second = withTimeout(120_000L) { controller.state.first { s ->
                    check(s.error == null) { s.error.orEmpty() }
                    !s.importingAudio && s.document?.transcriptVersions?.size == 2
                } }
                val updated = checkNotNull(second.document)
                assertEquals(document.id, updated.id)
                assertTrue(updated.transcriptVersions.single { it.current }.model.contains("English"))
                assertTrue(updated.transcript.none { it.id in document.transcript.map { row -> row.id } })
                controller.restoreTranscript(document.id, original.id)
                val restored = withTimeout(15_000L) { controller.state.first { s ->
                    check(s.error == null) { s.error.orEmpty() }
                    s.document?.transcriptVersions?.singleOrNull { it.current }?.id == original.id
                } }
                assertEquals(document.transcript, restored.document?.transcript)
                assertEquals(2, restored.document?.transcriptVersions?.size)
                assertTrue(MessageDigest.isEqual(hash, MessageDigest.getInstance("SHA-256").digest(recording.readBytes())))
            }
            controller.closeSession()
        }
        controller.setAiEnabled(true)
    }

    @Test fun badMiddleFileDoesNotBlockLaterImportsOrReorderSavedMeetings() = runBlocking {
        assumeTrue(OfflineSpeech.bundled && InstrumentationRegistry.getArguments().getString("kiku.offlineProbe") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(context.packageName.startsWith("com.kiku.app.offline."))
        val controller = checkNotNull(KikuControllerHost.controllerOrNull())
        val dir = File(context.cacheDir, "exports").also { it.mkdirs() }
        val recording = File(context.filesDir, "public-en.wav")
        val files = listOf("one.wav", "bad.wav", "two.wav").map { name ->
            val file = File(dir, name)
            if (name == "bad.wav") file.writeBytes(byteArrayOf(0, 1, 2)) else recording.copyTo(file)
            androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        }
        withTimeout(180_000L) { controller.state.first { it.models.isNotEmpty() && it.models.all { row -> row.installed } } }
        controller.setAiEnabled(false)
        controller.importAudioFiles(files.take(2), MeetingLanguage.ENGLISH)
        val initial = controller.state.value
        assertTrue(initial.importingAudio && initial.importRemaining == 1)
        controller.importAudioFiles(files.takeLast(1), MeetingLanguage.ENGLISH)
        val positions = mutableMapOf<Int, String?>()
        val result = withTimeout(180_000L) { controller.state.first { state ->
            if (state.importingAudio) positions[state.importPosition] = state.liveSessionId
            !state.importingAudio
        } }
        assertEquals(initial.liveSessionId, positions[1])
        assertEquals(positions[3], result.document?.id)
        assertEquals("2 saved · 1 failed. Check file access and audio format.", result.status)
        assertTrue(result.importBatchId == null && result.importLanguage == null && result.importRemaining == 0)
        assertTrue(result.pendingEgressRole == null && result.suggestions.isEmpty())
        controller.closeSession()
        controller.setAiEnabled(true)
    }
}
