package com.kiku.app.models

import android.os.Build
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.BuildConfig
import com.kiku.app.KikuControllerHost
import com.kiku.app.controller.AppEnvironment
import com.kiku.app.controller.LiveRuntimes
import com.kiku.app.controller.ModelUiState
import com.kiku.app.controller.ProviderActions
import com.kiku.app.controller.SpeechRuntimes
import com.kiku.app.controller.VoiceAttribution
import com.kiku.app.controller.commitSpeech
import com.kiku.app.controller.previewSpeech
import com.kiku.app.controller.speechPauseMs
import com.kiku.app.controller.tail
import com.kiku.app.controller.warmSpeech
import com.kiku.core.CleanupStatus
import com.kiku.core.SlotName
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.ml.speech.SileroVad
import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.asr.BufferedSpeechWorker
import com.kiku.pipeline.asr.LiveSegment
import com.kiku.pipeline.asr.SpecialistAsr
import com.kiku.pipeline.asr.SpeechRoute
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.transcript.MeetingFormatting157
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Speech preview on a public tape, not the file importer. No microphone, enrollment, saved meetings or
 * provider requests. Only the pinned synthetic comparison can report words. Commit means app snapshot,
 * after speaker attribution, not a journal write or a rendered frame. All times are milliseconds unless noted.
 */
@RunWith(AndroidJUnit4::class)
class SpeechPreviewLatencyTest {
    @Test fun pacedPublicSwitches() = runBlocking(Dispatchers.IO) {
        val repeats = InstrumentationRegistry.getArguments().getString("kiku.latency")?.toIntOrNull() ?: 0
        assumeTrue(repeats != 0 && BuildConfig.DEBUG && BuildConfig.OFFLINE_EDITION == "speech")
        check(repeats in 2..4)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.kiku.app.offline.speech")
        val start = now()
        val controller = checkNotNull(KikuControllerHost.controllerOrNull())
        val expected = OfflineSpeech.packs(false).map { it.pack.id }.toSet()
        withTimeout(240_000L) {
            controller.state.first { s ->
                check(s.models.none { it.state is ModelUiState.Failed })
                s.models.map { it.pack.id }.toSet() == expected && s.models.all { it.installed }
            }
        }
        val ready = now()
        val bytes = File(context.filesDir, "latency.pcm").readBytes()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val paired = digest == "7beb89cf60ab72d0389ed064254aa37bc8e01d3eda8a7ed2a7662ebd25d3866d"
        check(paired || digest == "69b8bdcac19f8055d139bc6dd936fb3ff34244ab45391cc0885c083dce1158a7")
        val pcm = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val samples = FloatArray(pcm.remaining()) { pcm.get() / 32768f }
        val report = JSONObject().put("model", Build.MODEL).put("soc", Build.SOC_MODEL).put("api", Build.VERSION.SDK_INT)
            .put("processToPacksMs", ready - Process.getStartElapsedRealtime()).put("packWaitMs", ready - start)
        // The application finished unpacking first. This detached environment has no UI or storage observers.
        val setup = now()
        val env = AppEnvironment(context.applicationContext)
        try {
            check(env.gateway.selected(Role.ASR).providerClass == ProviderClass.ON_DEVICE)
            val runtime = SpeechRuntimes(env, ProviderActions(env))
            check(runtime.readiness() == null)
            val settings = env.snapshot.value
            check(settings.meetingLanguages.isEmpty() && !settings.importingAudio && !settings.krokoEnabled)
            check(settings.fastOverlap && settings.amberNetEnabled)
            report.put("silenceMs", speechPauseMs(settings.silenceTimeoutSeconds, routed = true))
                .put("environmentMs", now() - setup)
            val results = JSONArray()
            repeat(if (paired) 3 else repeats) { run ->
                val tape = PacedTape(samples, paired, unpaced = paired && run == 2)
                results.put(withTimeout(240_000L) { trial(run, env, runtime, tape) })
            }
            report.put("runs", results)
            if (!paired) report.put("componentProbeMs", components(env))
            File(context.filesDir, "latency.json").writeText(report.toString())
        } finally {
            env.scope.cancel()
            env.models.close()
        }
    }

    private suspend fun trial(run: Int, env: AppEnvironment, runtime: SpeechRuntimes, tape: PacedTape): JSONObject {
        env.update { it.copy(transcript = emptyList(), provisional = "", provisionalId = null,
            importingAudio = tape.unpaced) }
        // First pass starts immediately. Next passes simulate waiting on the idle record screen.
        val began = now()
        if (run > 0 && !tape.unpaced) check(env.warmSpeech()?.await() == true)
        val prewarm = now() - began
        tape.start()
        val sources = mapOf(Stream.THEM to tape)
        val result = JSONObject().put("run", run + 1).put("prewarmBeforeTapeMs", prewarm)
        var live: LiveRuntimes? = null
        var voices: VoiceAttribution? = null
        try {
            coroutineScope {
                val worker = BufferedSpeechWorker(this)
                val active = runtime.live("public-$run", sources, worker) { stream, id, text ->
                    env.update { it.previewSpeech(stream, id, text) }
                    tape.draft(id, text)
                }
                live = active
                val loaded = tape.wall()
                check(active.routedPackId != null)
                val attribution = VoiceAttribution.open(env, trackAnonymous = true)
                voices = attribution
                result.put("runtimeOpenMs", loaded).put("speakerOpenMs", tape.wall() - loaded)
                env.tail(sources, active, worker, tape::complete) { segment ->
                    val ready = tape.wall()
                    val speaker = attribution.routed(segment)?.decision?.label ?: SpeakerLabel.Them
                    val span = segment.span
                    val row = Utterance(span.id, "public-$run", span.stream, speaker, segment.text,
                        MeetingFormatting157.format(segment.text), CleanupStatus.COMPLETED, span.startMs, span.endMs)
                    env.update { it.commitSpeech(it.transcript + row, span.id) }
                    tape.committed(segment, ready, speaker)
                }
            }
            return tape.finish(result)
        } finally {
            // Native leases outlive the structured worker even on timeout or failed assertions.
            try { live?.close() } finally { voices?.close() }
            env.voiceOffers.clear()
        }
    }

    /** Separate post-run microprobe. Fresh model handles with warm file cache, not inferred switch timings. */
    private suspend fun components(env: AppEnvironment): JSONObject {
        val report = JSONObject()
        checkNotNull(env.models.leaseForSlot(SlotName.VAD)).use { lease ->
            val start = now()
            val vad = SileroVad.fromPack(lease.files)
            try { vad.prepare({}, {}) } finally { report.put("vad", now() - start); vad.close() }
        }
        checkNotNull(env.models.leaseForSlot(SlotName.LIVE_ASR)).use { lease ->
            val start = now()
            val router = SpeechRuntimes.native(lease) as SpecialistAsr
            try {
                router.prepare({}, {})
                report.put("routerAndLid", now() - start)
                for (route in SpeechRoute.entries) {
                    val begin = now()
                    router.preload(setOf(route)) { error("Cannot preload $route") }
                    report.put(route.name, now() - begin)
                }
            } finally { router.close() }
        }
        checkNotNull(env.models.leaseForSlot(SlotName.FINAL_ASR)).use { lease ->
            val start = now()
            val regional = SpeechRuntimes.native(lease)
            try { regional.prepare({}, {}) } finally { report.put("v6", now() - start); regional.close() }
        }
        return report
    }
}

private fun now() = SystemClock.elapsedRealtime()

/** A tape advances independently of inference, including initial loads and stalled reads. */
private class PacedTape(
    private val pcm: FloatArray, private val paired: Boolean, val unpaced: Boolean
) : AudioSource {
    private val marks = if (paired) listOf(0, 6_445, 12_639, 16_874).map { Mark("en", it) } else listOf(
        Mark("en", 0), Mark("zh", 11_144), Mark("en", 22_288), Mark("ms", 33_432), Mark("ta", 48_696),
        Mark("en", 58_272), Mark("zh", 61_272), Mark("en", 64_272)
    )
    private val commits = JSONArray()
    private val seen = mutableSetOf<String>()
    private var previousId = ""
    private var previous = ""
    private var previousStart = -1L
    private var consumed = 0L
    private var peakLagMs = 0L
    private var readTime = 0L
    private var origin = 0L
    private val drafts = JSONArray()

    fun start() { origin = now() }

    fun wall() = now() - origin
    override val sampleCount: Long get() = if (unpaced) pcm.size.toLong() else minOf(pcm.size.toLong(), wall() * 16)
    fun complete() = sampleCount == pcm.size.toLong()

    override fun read(startSample: Long, count: Int): FloatArray {
        check(startSample == consumed && startSample + count <= sampleCount)
        consumed += count
        readTime = wall()
        peakLagMs = maxOf(peakLagMs, readTime - consumed / 16)
        return pcm.copyOfRange(startSample.toInt(), consumed.toInt())
    }

    fun draft(id: String, text: String) {
        // Use the reader clock for assignment: delayed earlier callbacks must not count as a switch.
        val mark = marks.last { consumed > it.onset * 16L }
        val elapsed = wall()
        mark.peakFeedMs = maxOf(mark.peakFeedMs, elapsed - readTime)
        val old = if (id == previousId) previous else ""
        previousId = id
        previous = text
        if (text.isBlank() || text == old) return
        if (paired) drafts.put(JSONObject().put("ms", elapsed).put("input", consumed / 16).put("text", text))
        if (mark.firstMs == null) {
            mark.firstMs = elapsed - mark.onset
            mark.audioMs = consumed / 16 - mark.onset
            mark.firstDraft = text
        }
        mark.latest = text
        // A revision of earlier words is not necessarily the new language. Require newly appearing
        // script characters, not a previous hypothesis copied forward. Latin is shared by EN and MS.
        val prefix = text.commonPrefixWith(old).length
        val suffix = text.drop(prefix).commonSuffixWith(old.drop(prefix)).length
        if (mark.scriptMs == null && text.substring(prefix, text.length - suffix).any(mark::matches)) {
            mark.scriptMs = elapsed - mark.onset
            mark.scriptBacklogMs = elapsed - consumed / 16
        }
        mark.revisions++
    }

    fun committed(segment: LiveSegment, ready: Long, speaker: SpeakerLabel) {
        val done = wall()
        val span = segment.span
        check(seen.add(span.id) && span.startSample >= previousStart && span.endSample <= consumed)
        previousStart = span.startSample
        commits.put(JSONObject().put("startMs", span.startMs).put("endMs", span.endMs)
            .put("orderedReadyMs", ready).put("commitMs", done).put("endToCommitMs", done - span.endMs)
            .put("attributionAndPublishMs", done - ready).put("nonblank", segment.text.isNotBlank())
            .put("unresolved", segment.unresolvedOverlap))
        if (paired) {
            val cluster = (speaker as? SpeakerLabel.Remote)?.n ?: (speaker as? SpeakerLabel.Local)?.n
            commits.getJSONObject(commits.length() - 1).put("text", segment.text)
                .put("cluster", cluster ?: JSONObject.NULL)
        }
    }

    fun finish(result: JSONObject): JSONObject {
        val end = wall()
        check(consumed == pcm.size.toLong() && (unpaced || end * 16 >= consumed))
        if (paired) result.put("drafts", drafts).put("unpaced", unpaced)
        check(commits.length() > 0 && (unpaced || marks.any { it.revisions > 0 }))
        val windows = JSONArray()
        marks.forEach { windows.put(it.summary()) }
        return result.put("samples", consumed).put("peakReadLagMs", peakLagMs).put("totalMs", end)
            .put("terminalDrainMs", end - consumed / 16).put("switches", windows).put("commits", commits)
    }
}

/** Onsets are known source cuts, not hand-labelled phonemes. Missing evidence is null, never zero. */
private class Mark(val language: String, val onset: Int) {
    var firstMs: Long? = null
    var firstDraft = ""
    var latest = ""
    var audioMs: Long? = null
    var scriptMs: Long? = null
    var scriptBacklogMs: Long? = null
    var revisions = 0
    var peakFeedMs = 0L

    fun matches(c: Char) = when (language) {
        "zh" -> c.code in 0x4E00..0x9FFF
        "ta" -> c.code in 0x0B80..0x0BFF
        else -> c.lowercaseChar() in 'a'..'z'
    }

    fun summary(): JSONObject = JSONObject().put("source", language).put("onsetMs", onset)
        .put("firstChangedDraftMs", firstMs ?: JSONObject.NULL).put("draftInputMs", audioMs ?: JSONObject.NULL)
        .put("newScriptMs", scriptMs ?: JSONObject.NULL).put("newScriptBacklogMs", scriptBacklogMs ?: JSONObject.NULL)
        .put("initialChars", firstDraft.length)
        .put("retainedPrefixChars", latest.commonPrefixWith(firstDraft, true).length)
        .put("peakReadToPartialMs", peakFeedMs).put("revisions", revisions)
}
