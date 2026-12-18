package com.kiku.pipeline.gateway

/** Provider ids and descriptors, shared by the gateway's selection and consent paths. */
internal object ProviderDescriptors {

    val ON_DEVICE = ProviderId("on-device")
    val SYSTEM_RECOGNIZER = ProviderId("system-recognizer")
    val LOCAL_SERVER = ProviderId("local-server")
    val NETWORK = ProviderId("openai-compatible")
    val DEEPGRAM = ProviderId("deepgram")
    val ELEVENLABS = ProviderId("elevenlabs")
    /** Chat-shaped inference; each role requires its own endpoint-scoped grant in the cloud. */
    val CHAT_ROLES = setOf(Role.NOTES, Role.SUGGESTIONS, Role.CHAT)

    fun idFor(providerClass: ProviderClass): ProviderId = when (providerClass) {
        ProviderClass.ON_DEVICE -> ON_DEVICE
        ProviderClass.SYSTEM_RECOGNIZER -> SYSTEM_RECOGNIZER
        ProviderClass.LOCAL_SERVER -> LOCAL_SERVER
        ProviderClass.NETWORK -> NETWORK
        ProviderClass.DEEPGRAM -> DEEPGRAM
        ProviderClass.ELEVENLABS -> ELEVENLABS
    }

    fun descriptors(role: Role): List<ProviderDescriptor> =
        ProviderClassPolicy.supportedClasses(role).map { descriptor(role, it) }

    fun descriptor(role: Role, providerClass: ProviderClass): ProviderDescriptor = when (providerClass) {
        ProviderClass.ON_DEVICE -> onDevice(role)
        ProviderClass.SYSTEM_RECOGNIZER -> systemRecognizer()
        ProviderClass.LOCAL_SERVER -> localServer(role)
        ProviderClass.NETWORK -> network(role)
        ProviderClass.DEEPGRAM -> speech(providerClass, "Deepgram")
        ProviderClass.ELEVENLABS -> speech(providerClass, "ElevenLabs")
    }

    fun onDevice(role: Role) = ProviderDescriptor(
        id = ON_DEVICE,
        displayName = "On this device",
        role = role,
        providerClass = ProviderClass.ON_DEVICE,
        capabilities = if (role == Role.ASR) Capabilities(streaming = true) else Capabilities(),
        egressSummary = "Audio and text stay on this device."
    )

    fun systemRecognizer() = ProviderDescriptor(
        id = SYSTEM_RECOGNIZER,
        displayName = "System recogniser (may use the network)",
        role = Role.ASR,
        providerClass = ProviderClass.SYSTEM_RECOGNIZER,
        capabilities = Capabilities(
            streaming = true, wordTiming = true, wordConfidence = true,
            biasingStrings = true, languageDetection = true
        ),
        egressSummary = "The platform recogniser may use the network; Android does not promise it is offline."
    )

    fun localServer(role: Role) = ProviderDescriptor(
        id = LOCAL_SERVER,
        displayName = "Local server",
        role = role,
        providerClass = ProviderClass.LOCAL_SERVER,
        capabilities = Capabilities(),
        egressSummary = "Requests go to the server on your own network that you explicitly configured."
    )

    private fun speech(provider: ProviderClass, name: String) = ProviderDescriptor(
        id = idFor(provider),
        displayName = "$name (online)",
        role = Role.ASR,
        providerClass = provider,
        capabilities = Capabilities(streaming = true, wordTiming = true, diarization = true),
        egressSummary = "Audio leaves the phone for $name; consent is required for every meeting or file."
    )

    fun network(role: Role) = ProviderDescriptor(
        id = NETWORK,
        displayName = "OpenAI-compatible endpoint",
        role = role,
        providerClass = ProviderClass.NETWORK,
        capabilities = Capabilities(),
        egressSummary = "Requests leave the phone for the endpoint you configured; consent is required every session."
    )
}
