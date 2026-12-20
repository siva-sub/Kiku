package com.kiku.ml.speech

import com.kiku.pipeline.asr.OverlapReplay
import com.kiku.pipeline.asr.SelectiveVerifier
import com.kiku.pipeline.asr.SpecialistAsr
import java.io.File

/** Alternate build for AARs that bundle an incompatible ONNX runtime. */
@Suppress("UNUSED_PARAMETER")
object SpecialistModels {
    const val available = false
    private const val MESSAGE = "Rebuild with -Pkiku.specialists=true and without Moonshine"
    fun recognizer(files: Map<String, File>): SpecialistAsr = error(MESSAGE)
    fun verifier(
        files: Map<String, File>, warn: (String) -> Unit, krokoAccepted: Boolean = false, amberNetEnabled: Boolean = true
    ): SelectiveVerifier =
        error(MESSAGE)
    fun screening(files: Map<String, File>, warn: (String) -> Unit): OverlapReplay = error(MESSAGE)
    fun overlap(
        files: Map<String, File>, vad: SileroVad, retryNearMiss: Boolean = false,
        fastModel: File? = null, qualityModel: File? = null, warn: (String) -> Unit
    ): OverlapReplay = error(MESSAGE)
}
