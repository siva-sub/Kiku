package com.kiku.ml.speech

import com.kiku.pipeline.asr.OverlapReplay
import com.kiku.pipeline.asr.SelectiveVerifier
import com.kiku.pipeline.asr.SpecialistAsr
import com.kiku.pipeline.asr.SpeechRoute
import java.io.File

/** Choose only pinned English components; the same lease also holds a regional transducer. */
internal fun krokoFiles(files: Map<String, File>, accepted: Boolean): Map<String, File>? {
    if (!accepted) return null
    return SherpaOfflineAsr.REQUIRED_FILES.associateWith { component ->
        val suffix = if (component == "tokens") "txt" else "onnx"
        files["kroko-$component.$suffix"]?.takeIf { it.isFile } ?: return null
    }
}

/** Lease-verified paths plus an optional separately verified APK graph, never a mutable model directory. */
object SpecialistModels {
    const val available = true

    fun verifier(
        files: Map<String, File>, warn: (String) -> Unit, krokoAccepted: Boolean = false, amberNetEnabled: Boolean = true
    ) =
        SelectiveVerifier(
            open = if (amberNetEnabled) {
                { AmberLanguageId(files.getValue("ambernet.onnx"), files.getValue("ambernet.json")) }
            } else null,
            warn = warn,
            openEnglish = krokoFiles(files, krokoAccepted)?.let { english ->
                // Same CPU decoder and unpadded spans as KrokoPhoneTest (hf-kroko.md, 2026-12-18).
                {
                    SherpaOfflineAsr(english, "Kroko XL English", modelType = "", numThreads = 1,
                        decodingMethod = "modified_beam_search")
                }
            },
            openMandarin = senseVoiceOpener(files)
        )

    fun recognizer(files: Map<String, File>) = SpecialistAsr(
        openId = { EcapaLanguageId(files.getValue("ecapa.int8pc.onnx"), files.getValue("labels.txt")) },
        openAsr = { route ->
            val language = when (route) {
                SpeechRoute.ENGLISH -> "en"
                SpeechRoute.MANDARIN -> "zh"
                SpeechRoute.REGIONAL -> "sg"
            }
            val selected = SherpaStreamingAsr.REQUIRED_FILES.associateWith { component ->
                val suffix = if (component == "tokens") "txt" else "onnx"
                files.getValue("$language-$component.$suffix")
            }
            val regional = route == SpeechRoute.REGIONAL
            SherpaStreamingAsr(
                selected, name = route.name, modelType = "", numThreads = 1,
                decodingMethod = if (regional) "greedy_search" else "modified_beam_search",
                blankPenalty = if (route == SpeechRoute.MANDARIN) 0.6f else 0f,
                tailSamples = if (regional) 10_560 else 24_000
            )
        }
    )

    fun overlap(
        files: Map<String, File>, vad: SileroVad, retryNearMiss: Boolean = false,
        fastModel: File? = null, warn: (String) -> Unit
    ): OverlapReplay {
        val detector = lazy { OverlapDetector(files.getValue("overlap.onnx"), retryNearMiss) }
        val separator = lazy { SepFormer(files.getValue("sepformer_int8.onnx")) }
        val fast = fastModel?.let(::FastSeparator)
        val diarizen = if (fastModel != null) files["diarizen.onnx"]?.let { DiariZenDetector(it, warn) } else null
        return OverlapReplay(
            detect = { detector.value.classify(it) },
            separate = { separator.value.separate(it) },
            voice = { vad.apply { reset() } },
            warn = warn,
            release = {
                fast.use {
                    diarizen.use {
                        try {
                            if (separator.isInitialized()) separator.value.close()
                        } finally {
                            if (detector.isInitialized()) detector.value.close()
                        }
                    }
                }
            },
            fastSeparate = fast?.let { it::separate },
            diarizen = diarizen?.let { it::detect }
        )
    }
}
