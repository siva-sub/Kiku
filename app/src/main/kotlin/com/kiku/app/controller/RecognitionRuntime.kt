package com.kiku.app.controller

import com.kiku.app.capture.CapturePhase
import com.kiku.app.recognition.RecognitionOptions
import com.kiku.core.SlotName
import com.kiku.core.SlotStatus
import com.kiku.pipeline.asr.AsrCapabilities
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.asr.AsrSlot
import com.kiku.pipeline.model.ModelPackLease

/**
 * A caller of Android's RecognitionService always gets the actual on-device slot, never the app's optional
 * network provider. Its one model lease lasts exactly as long as the platform recognition session.
 */
internal class RecognitionRuntime(private val env: AppEnvironment, private val request: RecognitionOptions) : AsrSlot {
    private val pack = env.selectedPack(SlotName.LIVE_ASR)
    private var lease: ModelPackLease? = null
    private var native: AsrSlot? = null
    private var ownsLock = false
    private var ownsDictation = false
    override val displayName: String get() = pack?.displayName ?: "Kiku on-device ASR"
    override val capabilities: AsrCapabilities get() = native?.capabilities ?: AsrCapabilities(streaming = true)
    override fun status(): SlotStatus = native?.status() ?: if (pack != null &&
        env.models.rows.value.any { it.pack.id == pack.id && it.installed }) SlotStatus.Ready else
        SlotStatus.Error("Download a live ASR deliverable in Kiku Settings", "ASR_MODEL_MISSING")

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
            check(env.modelMutex.tryLock().also { ownsLock = it }) { "Kiku's model is already in use" }
            val selected = requireNotNull(pack) { "No on-device ASR pack is selected" }
            val language = request.language
            val supported = if (selected.runtime == com.kiku.pipeline.model.ModelRuntime.SHERPA_ROUTED_TRANSDUCER) {
                setOf("en", "zh", "ms", "ta")
            } else setOf("en")
            require(language == null || language.substringBefore('-').lowercase() in supported) {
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
        native?.close(); native = null
        lease?.close(); lease = null
        if (ownsLock) { ownsLock = false; env.modelMutex.unlock() }
        if (ownsDictation) { ownsDictation = false; env.dictationActive.set(false) }
    }
}
