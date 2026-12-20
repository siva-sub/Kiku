package com.kiku.app.controller

import com.kiku.app.capture.CapturePhase
import com.kiku.app.models.OfflineSpeech
import com.kiku.app.recognition.RecognitionOptions
import com.kiku.core.SlotName
import com.kiku.core.SlotStatus
import com.kiku.pipeline.asr.AsrCapabilities
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.asr.AsrSlot
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.model.ModelRuntime

internal fun ModelPack.supportsRecognitionLanguage(language: String?): Boolean {
    val regional = runtime == ModelRuntime.SHERPA_ROUTED_TRANSDUCER || id == OfflineSpeech.SCICOM_LIVE
    return when (language?.substringBefore('-')?.lowercase()) {
        null, "en" -> true
        "zh", "ms", "ta" -> regional
        else -> false
    }
}

/**
 * A caller of Android's RecognitionService always gets the actual on-device slot, never the app's optional
 * network provider. Its one model lease lasts exactly as long as the platform recognition session.
 */
internal class RecognitionRuntime(private val env: AppEnvironment, private val request: RecognitionOptions) : AsrSlot {
    private val pack = env.selectedPack(SlotName.LIVE_ASR)
    private var lease: ModelPackLease? = null
    private var native: AsrSlot? = null
    private var stage: AutoCloseable? = null
    private var ownsDictation = false
    override val displayName: String get() = pack?.displayName ?: "Kiku on-device ASR"
    override val capabilities: AsrCapabilities get() = native?.capabilities ?: AsrCapabilities(streaming = true)
    override fun status(): SlotStatus = native?.status() ?: if (pack != null &&
        env.models.rows.value.any { it.pack.id == pack.id && it.installed }) SlotStatus.Ready else
        SlotStatus.Error(missingSpeechPack(displayName), "ASR_MODEL_MISSING")

    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        if (native != null) return
        check(env.capture.state.value.phase !in setOf(CapturePhase.PREPARED, CapturePhase.RECORDING,
            CapturePhase.PAUSED, CapturePhase.STOPPING) && !env.enrolmentActive.get() &&
            env.snapshot.value.liveSessionId == null && env.snapshot.value.notesProgress == null) {
            "Kiku's recording or notes pipeline is already in use"
        }
        check(env.dictationActive.compareAndSet(false, true)) { "Kiku is already recognizing another request" }
        ownsDictation = true
        try {
            check(!env.modelLane.busy) { "Kiku is processing another model. Try dictation when it finishes." }
            stage = env.modelLane.acquire(ModelStage.DICTATION)
            val selected = requireNotNull(pack) { "No on-device ASR pack is selected" }
            val language = request.language
            require(selected.supportsRecognitionLanguage(language)) {
                "The selected live pack does not support $language"
            }
            val opened = env.models.lease(selected.id) ?: error("The selected ASR pack is not installed")
            lease = opened
            val model = SpeechRuntimes.native(opened)
            native = model
            model.prepare(onStatus, onProgress)
        } catch (failure: Exception) { close(); throw failure }
    }

    override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions): String =
        requireNotNull(native) { "Recognition runtime has not been prepared" }.transcribe(samples, previousContext, options)

    override fun close() {
        val held = stage
        stage = null
        try {
            held.use { lease.use { native?.close() } }
        } finally {
            native = null
            lease = null
            if (ownsDictation) { ownsDictation = false; env.dictationActive.set(false) }
        }
    }
}
