package com.kiku.app.controller

import com.kiku.app.models.OfflineSpeech
import com.kiku.core.SlotName
import com.kiku.core.Stream
import com.kiku.ml.speech.SherpaOfflineAsr
import com.kiku.ml.speech.SherpaStreamingAsr
import com.kiku.ml.speech.SherpaStreamingCtcAsr
import com.kiku.ml.speech.SileroVad
import com.kiku.ml.speech.SpecialistModels
import com.kiku.pipeline.asr.AsrSlot
import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.asr.BufferedSpeechWorker
import com.kiku.pipeline.asr.LivePass
import com.kiku.pipeline.asr.OverlapReplay
import com.kiku.pipeline.asr.RegionalFinals
import com.kiku.pipeline.asr.SpecialistAsr
import com.kiku.pipeline.asr.StreamingAsrSlot
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.speechEndpoint
import com.kiku.pipeline.model.KikuCatalogue
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.model.ModelRuntime
import java.io.File

internal class SpeechRuntimes(private val env: AppEnvironment, private val providers: ProviderActions) {
    fun readiness(): String? {
        val livePack = if (env.gateway.selected(Role.ASR).providerClass == ProviderClass.ON_DEVICE) {
            env.selectedPack(SlotName.LIVE_ASR)
        } else null
        if (livePack?.runtime == ModelRuntime.SHERPA_ROUTED_TRANSDUCER && !SpecialistModels.available) {
            return "This build does not include language specialists"
        }
        val needed = when {
            livePack?.runtime == com.kiku.pipeline.model.ModelRuntime.MOONSHINE_STREAMING ->
                listOf(SlotName.LIVE_ASR)
            env.gateway.selected(Role.ASR).providerClass == ProviderClass.ON_DEVICE ->
                listOf(SlotName.LIVE_ASR, SlotName.VAD)
            else -> listOf(SlotName.VAD)
        }
        for (slot in needed) {
            val pack = env.selectedPack(slot) ?: return "No $slot deliverable is selected"
            val row = env.models.rows.value.firstOrNull { it.pack.id == pack.id }
            if (row?.installed != true) return missingSpeechPack(pack.displayName)
            if (row.fitReason != null) return row.fitReason
        }
        return RuntimeBudget.coldSpeechReason(env)
    }

    @Suppress("CyclomaticComplexMethod", "NestedBlockDepth") // one setup path across provider families
    suspend fun live(
        id: String,
        sources: Map<Stream, AudioSource>,
        worker: BufferedSpeechWorker,
        partial: (Stream, String, String) -> Unit
    ): LiveRuntimes {
        val leases = mutableListOf<ModelPackLease>()
        val slots = mutableListOf<AsrSlot>()
        val vads = mutableListOf<SileroVad>()
        var overlap: OverlapReplay? = null
        var retry: RegionalFinals? = null
        val reservation = when (val admission = RuntimeBudget.captureAdmission(env, ModelOwner.LIVE)) {
            is RuntimeAdmission.Granted -> admission.reservation
            is RuntimeAdmission.Refused -> error(admission.reason)
        }
        try {
            val settings = env.snapshot.value
            check(!settings.importingAudio || env.gateway.selected(Role.ASR).providerClass == ProviderClass.ON_DEVICE) {
                "Audio imports require on-device transcription"
            }
            val selected = env.selectedPack(SlotName.LIVE_ASR)
            if (env.gateway.selected(Role.ASR).providerClass == ProviderClass.ON_DEVICE &&
                selected?.runtime == com.kiku.pipeline.model.ModelRuntime.MOONSHINE_STREAMING) {
                return moonshineLive(id, sources, selected, partial, leases, reservation)
            }
            val vadPack = requireNotNull(env.selectedPack(SlotName.VAD))
            val vadLease = env.models.lease(vadPack.id) ?: error("VAD files are not installed")
            leases += vadLease
            val root = when (env.gateway.selected(Role.ASR).providerClass) {
                ProviderClass.ON_DEVICE -> {
                    val pack = requireNotNull(env.selectedPack(SlotName.LIVE_ASR))
                    val lease = env.models.lease(pack.id) ?: error("Live ASR files are not installed")
                    leases += lease
                    if (pack.runtime == ModelRuntime.SHERPA_ROUTED_TRANSDUCER) {
                        retry = env.regionalFinals(reservation, leases, slots, ::status)
                        overlap = when {
                            !settings.overlapEnabled && !env.needsVoiceScreen() -> OverlapReplay.withoutSeparation()
                            !settings.overlapEnabled -> SpecialistModels.screening(lease.files, ::status)
                            else -> {
                                val trackVad = SileroVad.fromPack(vadLease.files)
                                vads += trackVad
                                trackVad.prepare({ status(it) }, {})
                                val compact = settings.fastSeparator(lease.files)
                                SpecialistModels.overlap(lease.files, trackVad, retry?.verifier != null,
                                    fastModel = compact,
                                    qualityModel = QualityOverlap.open(env.context, compact, ::status),
                                    warn = ::status)
                            }
                        }
                    }
                    env.speechStandby.claim(pack.id)?.use { it.forkFor(lease) } ?: deviceAsr(lease)
                }
                ProviderClass.DEEPGRAM -> DeepgramStreamingAsr(env, id)
                ProviderClass.ELEVENLABS -> ElevenLabsStreamingAsr(env, id)
                else -> ProviderAsrSlot(env, providers, id)
            }
            slots += root
            root.prepare({ status(it) }, {})
            if (root is SpecialistAsr) root.prepareLiveRoutes(settings, ::status)
            if (env.gateway.selected(Role.ASR).providerClass.speechEndpoint != null) {
                // Online ASR is opt-in per meeting: the prompt appears before capture starts, not mid-sentence.
                if (!providers.ensureConsent(Role.ASR, id, 1_000_000L)) {
                    error("Online ASR consent was refused; the meeting will not send audio")
                }
            }
            val passes = linkedMapOf<Stream, SegmentPass>()
            val timeout = speechPauseMs(settings.silenceTimeoutSeconds, routed = root is SpecialistAsr)
            for ((index, entry) in sources.entries.withIndex()) {
                val (stream, source) = entry
                val slot = if (index == 0) root else when (root) {
                    is SherpaStreamingCtcAsr -> root.fork().also { slots += it }
                    is StreamingAsrSlot -> root.fork().also { slots += it }
                    else -> root
                }
                val vad = SileroVad(vadLease.files.values.single())
                vads += vad
                vad.prepare({ status(it) }, {})
                passes[stream] = if (slot is StreamingAsrSlot) {
                    val activity = if (slot is SpecialistAsr) vad.withQuietOnsets(vads, ::status) else vad
                    val pass = LivePass(id, stream, slot, activity, partial, silenceTimeoutMs = timeout,
                        minSpeechSamples = minimumVoicedSamples(root is SpecialistAsr),
                        overlap = overlap, worker = worker.takeIf { overlap != null }, regionalFinals = retry)
                    pass.begin()
                    NativeSegmentPass(pass)
                } else BatchSegmentPass(id, stream, vad, slot, source, timeout)
            }
            return LiveRuntimes(passes, slots, vads, leases, reservation, listOfNotNull(overlap, retry?.verifier),
                router = root as? SpecialistAsr, screenVoices = settings.overlapEnabled || overlap?.screenOnly == true)
        } catch (failure: Exception) {
            retry?.verifier?.close()
            overlap?.close()
            slots.asReversed().forEach { it.close() }
            vads.forEach { it.close() }
            leases.asReversed().forEach { it.close() }
            reservation.close()
            throw failure
        }
    }

    private fun moonshineLive(
        id: String,
        sources: Map<Stream, AudioSource>,
        pack: com.kiku.pipeline.model.ModelPack,
        partial: (Stream, String, String) -> Unit,
        leases: MutableList<ModelPackLease>,
        reservation: ModelReservation
    ): LiveRuntimes {
        val lease = env.models.lease(pack.id) ?: error("Moonshine files are not installed")
        leases += lease
        val directory = stageMoonshineFiles(id, lease.files)
        val engines = mutableListOf<AutoCloseable>()
        return try {
            val passes = linkedMapOf<Stream, SegmentPass>()
            for (stream in sources.keys) {
                // Both streams are diarized: the playback side has remote speakers, and an in-room meeting can
                // have several people on the microphone. Identity then maps their clusters to You/Local/Named.
                val engine = openMoonshineEngine(directory, directory, pack.displayName)
                engine.prepare { status(it) }
                engine.start()
                engines += engine
                passes[stream] = MoonshineSegmentPass(id, stream, engine, partial)
            }
            LiveRuntimes(passes, emptyList(), emptyList(), listOf(lease), reservation, engines, listOf(directory))
        } catch (failure: Exception) {
            android.util.Log.e("Kiku", "moonshine init failed: ${failure.message}", failure)
            engines.asReversed().forEach { runCatching { it.close() } }
            directory.deleteRecursively()
            lease.close()
            throw failure
        }
    }

    /** The Moonshine loader takes a directory; the store keeps one blob per artifact, so stage them together. */
    private fun stageMoonshineFiles(sessionId: String, files: Map<String, File>): File {
        val directory = File(env.context.cacheDir, "moonshine-${sessionId.take(8)}-${System.nanoTime()}")
        check(directory.mkdirs()) { "Could not create the Moonshine staging directory" }
        for ((name, file) in files) file.copyTo(File(directory, name), overwrite = true)
        return directory
    }

    /** Optional build: the Moonshine classes exist only with -Pkiku.moonshine=true. */
    private fun openMoonshineEngine(
        modelDirectory: File,
        diarizationDirectory: File?,
        displayName: String
    ): com.kiku.pipeline.asr.DiarizingLiveEngine {
        val type = try {
            Class.forName("com.kiku.ml.moonshine.MoonshineLiveAsr")
        } catch (missing: ClassNotFoundException) {
            error("Moonshine is selected but this build has no -Pkiku.moonshine=true engine")
        }
        val constructor = type.constructors.firstOrNull { it.parameterCount == 3 }
            ?: error("Moonshine engine constructor is unavailable")
        return constructor.newInstance(modelDirectory, diarizationDirectory, displayName)
            as com.kiku.pipeline.asr.DiarizingLiveEngine
    }

    fun final(sessionId: String): FinalRuntime {
        if (env.gateway.selected(Role.ASR).providerClass != ProviderClass.ON_DEVICE) {
            return FinalRuntime(ProviderAsrSlot(env, providers, sessionId), null)
        }
        // An optional engine the reader selected and downloaded replaces the catalogue final pass. The guard
        // is silent: an unavailable engine is the normal build, not an error (ADR-0031, optional engines).
        val optional = OptionalEngineSelection(env.context)
        if (optional.usable("voz")) {
            optional.engine("voz")?.asrSlot()?.let { slot ->
                status("Final pass: Voz (Desert Ant)")
                return FinalRuntime(slot, null)
            }
        }
        val desired = requireNotNull(env.selectedPack(SlotName.FINAL_ASR))
        val reason = RuntimeBudget.reason(env, listOf(desired), live = false)
        var lease = if (reason == null) env.models.lease(desired.id) else null
        if (lease == null) {
            val smaller = requireNotNull(env.selectedPack(SlotName.LIVE_ASR))
            status("${desired.displayName}: ${reason ?: "not installed"}; re-decoding with ${smaller.displayName}")
            lease = env.models.lease(smaller.id) ?: error("No installed final-pass deliverable is available")
        }
        val reservation = when (val admission = RuntimeBudget.admit(env, ModelOwner.FINAL,
            listOf(lease.pack), includeLive = false)) {
            is RuntimeAdmission.Granted -> admission.reservation
            is RuntimeAdmission.Refused -> { lease.close(); error(admission.reason) }
        }
        return try { FinalRuntime(deviceAsr(lease), lease, reservation) }
        catch (failure: Exception) { lease.close(); reservation.close(); throw failure }
    }

    private fun status(text: String) { env.update { it.copy(status = text) } }

    /** A catalogue ASR pack, including the optional ONNX streaming runtime when the build includes it. */
    private fun deviceAsr(lease: ModelPackLease): AsrSlot {
        if (lease.pack.runtime != ModelRuntime.ONNX_STREAMING_CTC) return native(lease)
        val directory = lease.files.values.firstOrNull()?.parentFile
            ?: error("${lease.pack.displayName} has no installed files")
        val engine = com.kiku.ml.optional.OptionalEngines.create(
            env.context, "futo-asr", directory.absolutePath
        )
        return engine?.asrSlot()
            ?: error("this build does not include the ONNX ASR runtime (-Pkiku.futo=true)")
    }

    companion object {
        fun native(lease: ModelPackLease): AsrSlot {
            val files = runtimeFiles(lease)
            return when (lease.pack.runtime) {
                ModelRuntime.SHERPA_ROUTED_TRANSDUCER -> SpecialistModels.recognizer(lease.files)
                ModelRuntime.SHERPA_OFFLINE_TRANSDUCER -> if (lease.pack.id in KikuCatalogue.regionalFinalIds) {
                    SherpaOfflineAsr(files, lease.pack.displayName, modelType = "", numThreads = 1)
                } else SherpaOfflineAsr(files, displayName = lease.pack.displayName)
                ModelRuntime.SHERPA_STREAMING_CTC -> SherpaStreamingCtcAsr(files, name = lease.pack.displayName)
                ModelRuntime.SHERPA_STREAMING_TRANSDUCER -> if (lease.pack.id == OfflineSpeech.SCICOM_LIVE) {
                    SherpaStreamingAsr(files, name = lease.pack.displayName, modelType = "", numThreads = 1,
                        decodingMethod = "greedy_search", tailSamples = 10_560)
                } else SherpaStreamingAsr.create(files, displayName = lease.pack.displayName)
                ModelRuntime.MOONSHINE_STREAMING ->
                    error("Moonshine is a live engine; install a final ASR pack for the final pass")
                ModelRuntime.LITERT_LM_ASR -> openLiteRtLmAsr(lease)
                else -> error("${lease.pack.runtime} is not an ASR runtime")
            }
        }

        /** Optional build: the LiteRT-LM ASR class exists only with -Pkiku.litertlm=true. */
        private fun openLiteRtLmAsr(lease: ModelPackLease): AsrSlot {
            val bundle = lease.files.entries.firstOrNull { it.key.endsWith(".litertlm") }?.value
                ?: lease.files.values.firstOrNull { it.name.endsWith(".litertlm") }
                ?: error("the Qwen3-ASR pack has no .litertlm file")
            val type = try {
                Class.forName("com.kiku.ml.litertlm.LiteRtLmAsr")
            } catch (missing: ClassNotFoundException) {
                error("Qwen3-ASR is selected but this build has no -Pkiku.litertlm=true runtime")
            }
            return type.getConstructor(File::class.java).newInstance(bundle) as AsrSlot
        }

        fun runtimeFiles(lease: ModelPackLease): Map<String, File> = buildMap {
            for ((name, file) in lease.files) {
                val key = when {
                    name.startsWith("encoder") -> "encoder"
                    name.startsWith("decoder") -> "decoder"
                    name.startsWith("joiner") -> "joiner"
                    name.startsWith("tokens") -> "tokens"
                    name.startsWith("model") -> "model"
                    else -> name
                }
                put(key, file)
            }
        }
    }
}
