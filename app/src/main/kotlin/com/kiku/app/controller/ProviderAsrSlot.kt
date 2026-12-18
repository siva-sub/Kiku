package com.kiku.app.controller

import com.kiku.app.recognition.SystemRecognizerSlot
import com.kiku.core.SlotStatus
import com.kiku.pipeline.asr.AsrCapabilities
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.asr.AsrSlot
import com.kiku.pipeline.audio.Mixdown
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A selected external ASR is explicit, segment-based, and audited; it never becomes a hidden fallback. */
internal class ProviderAsrSlot(
    private val env: AppEnvironment,
    private val providers: ProviderActions,
    private val sessionId: String
) : AsrSlot {
    private val selection = env.gateway.selected(Role.ASR)
    private val system = if (selection.providerClass == ProviderClass.SYSTEM_RECOGNIZER) {
        SystemRecognizerSlot(env.context)
    } else null
    override val displayName: String get() = selection.displayName
    override val capabilities: AsrCapabilities get() = system?.capabilities ?: AsrCapabilities(streaming = false)
    override fun status(): SlotStatus = system?.status() ?: SlotStatus.Ready
    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        check(env.gateway.selected(Role.ASR).id == selection.id) { "ASR provider changed; start a new session" }
        if (system != null) system.prepare(onStatus, onProgress)
        else { onStatus(displayName); onProgress(1.0) }
    }

    override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions): String {
        check(env.gateway.selected(Role.ASR).id == selection.id) { "ASR provider changed during this meeting" }
        try {
            if (system != null) {
                return env.gateway.authorise(Role.ASR, sessionId, samples.size * 2L) {
                    system.transcribe(samples, previousContext, options)
                }
            }
            val buffer = ByteBuffer.allocate(44 + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            buffer.put(Mixdown.wavHeader(samples.size * 2, channels = 1))
            samples.forEach { buffer.putShort((it * 32767).toInt().coerceIn(-32768, 32767).toShort()) }
            val wav = buffer.array()
            check(providers.ensureConsent(Role.ASR, sessionId, wav.size.toLong())) {
                "Audio stayed on this device because network consent was refused"
            }
            return env.gateway.transcribe(Role.ASR, sessionId, wav).text
        } finally { providers.persistAudit(sessionId) }
    }

    override fun close() { system?.close() }
}
