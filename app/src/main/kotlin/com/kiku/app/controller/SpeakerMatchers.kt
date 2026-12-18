package com.kiku.app.controller

import com.kiku.ml.diarize.LiteRtWeSpeaker
import com.kiku.ml.diarize.SherpaCampPlus
import com.kiku.ml.optional.OptionalEngines
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.model.ModelRuntime
import com.kiku.pipeline.speaker.SpeakerIdentifier

/**
 * Opens the selected speaker-embedding pack, whichever runtime it is.
 *
 * LiteRT packs hold a `.tflite` graph; the FUTO pack holds an ONNX graph plus its external weights, reached
 * through the optional-engine boundary. CAM++ uses Sherpa. All produce the same [SpeakerIdentifier],
 * so enrolment and matching do not branch on the runtime afterwards.
 */
internal object SpeakerMatchers {

    suspend fun open(env: AppEnvironment, pack: ModelPack, lease: ModelPackLease): SpeakerIdentifier {
        if (pack.runtime == ModelRuntime.ONNX_SPEAKER_EMBEDDING) {
            val directory = lease.files.values.firstOrNull()?.parentFile
                ?: error("${pack.displayName} has no installed files")
            val engine = OptionalEngines.create(env.context, "futo-sv", directory.absolutePath)
            val identifier = engine?.speakerIdentifier()
                ?: error("this build does not include the ONNX speaker runtime (-Pkiku.futo=true)")
            identifier.prepare({}, {})
            return identifier
        }
        val modelId = pack.artifacts.firstOrNull()?.deliverable?.id ?: pack.id
        val file = lease.files.entries.firstOrNull { it.key.endsWith(".tflite") }?.value
            ?: lease.files.values.firstOrNull()
            ?: error("${pack.displayName} has no installed files")
        val identifier = if (pack.runtime == ModelRuntime.SHERPA_SPEAKER_EMBEDDING) {
            SherpaCampPlus(file, modelId)
        } else LiteRtWeSpeaker(file, modelId)
        identifier.prepare({}, {})
        return identifier
    }
}
