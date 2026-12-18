package com.kiku.pipeline.gateway

/** Fixed speech origins. A saved profile always names the file model, never a socket-only model. */
object SpeechProviders {
    const val DEEPGRAM_ENDPOINT = "https://api.deepgram.com"
    const val DEEPGRAM_MODEL = "nova-3"
    const val ELEVENLABS_ENDPOINT = "https://api.elevenlabs.io"
    const val ELEVENLABS_MODEL = "scribe_v2"
    const val ELEVENLABS_REALTIME_MODEL = "scribe_v2_realtime"
    const val ELEVENLABS_DIARIZED_MODEL = "scribe_v3_live"

    /** Use the same model name in the consent preview and the socket handshake. */
    fun liveModel(providerClass: ProviderClass, model: String, diarize: Boolean): String = when {
        providerClass != ProviderClass.ELEVENLABS -> model
        diarize -> ELEVENLABS_DIARIZED_MODEL
        else -> ELEVENLABS_REALTIME_MODEL
    }
}

/** The only accepted base URL for a dedicated speech API, null for other providers. */
val ProviderClass.speechEndpoint: String?
    get() = when (this) {
        ProviderClass.DEEPGRAM -> SpeechProviders.DEEPGRAM_ENDPOINT
        ProviderClass.ELEVENLABS -> SpeechProviders.ELEVENLABS_ENDPOINT
        else -> null
    }

/** Whether the supplied configured (file) model is valid for this provider. */
fun ProviderClass.supportsModel(model: String): Boolean = when (this) {
    ProviderClass.ELEVENLABS -> model == SpeechProviders.ELEVENLABS_MODEL
    ProviderClass.DEEPGRAM -> model.length in 1..128 && model.all { it.isLetterOrDigit() || it in "-_." }
    else -> model.isNotBlank()
}

/** Reject malformed header values before an HTTP library can include the key in an exception. */
fun String.validSpeechKey(): Boolean = length in 1..4096 && all { it in '!'..'~' }
