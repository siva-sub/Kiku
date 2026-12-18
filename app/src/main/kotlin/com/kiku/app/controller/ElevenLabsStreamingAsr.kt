package com.kiku.app.controller

import com.kiku.pipeline.asr.ProviderStreamingAsr
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.onlineSpeechSlot

/** Transport, consent and auditing stay inside the gateway. Local VAD owns segment boundaries. */
internal class ElevenLabsStreamingAsr(env: AppEnvironment, sessionId: String) :
    ProviderStreamingAsr by onlineSpeechSlot(env.gateway, sessionId, ProviderClass.ELEVENLABS)
