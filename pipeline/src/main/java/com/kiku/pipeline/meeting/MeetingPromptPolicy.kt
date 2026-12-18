package com.kiku.pipeline.meeting

/** Public Android audio configurations are anonymous; foreground/calendar signals are independent evidence. */
data class MeetingSignal(
    val foregroundPackage: String?,
    val recordingActive: Boolean,
    val unlocked: Boolean,
    val kikuRecording: Boolean = false,
    val calendarId: String? = null,
    val calendarTitle: String? = null
)

data class MeetingPrompt(val key: String, val title: String, val packageName: String?)

/** Detection can only produce a prompt. There is deliberately no capture/start dependency here (ADR-0017). */
class MeetingPromptPolicy {
    private val seen = linkedMapOf<String, Long>()
    private val suppressedUntil = mutableMapOf<String, Long>()

    fun evaluate(signal: MeetingSignal, nowMs: Long): MeetingPrompt? {
        if (!signal.unlocked || signal.kikuRecording) return null
        val meetingPackage = signal.foregroundPackage?.takeIf { it in KNOWN_PACKAGES }
        if (meetingPackage != null && (suppressedUntil[meetingPackage] ?: Long.MIN_VALUE) > nowMs) return null
        if (signal.calendarId == null && (!signal.recordingActive || meetingPackage == null)) return null
        val key = signal.calendarId?.let { "calendar:$it" } ?: "package:$meetingPackage"
        seen.entries.removeAll { nowMs - it.value > RETENTION_MS }
        if (key in seen) return null
        seen[key] = nowMs
        return MeetingPrompt(key, signal.calendarTitle?.takeIf { it.isNotBlank() }
            ?: KNOWN_PACKAGES[meetingPackage] ?: "Meeting", meetingPackage)
    }

    fun suppress(packageName: String, nowMs: Long) {
        suppressedUntil[packageName] = nowMs + SUPPRESSION_MS
    }

    companion object {
        val KNOWN_PACKAGES = mapOf(
            "com.google.android.apps.meetings" to "Google Meet",
            "com.google.android.apps.tachyon" to "Google Meet",
            "com.microsoft.teams" to "Microsoft Teams",
            "us.zoom.videomeetings" to "Zoom",
            "com.cisco.webex.meetings" to "Webex",
            "com.Slack" to "Slack"
        )
        private const val RETENTION_MS = 15 * 60_000L
        private const val SUPPRESSION_MS = 60 * 60_000L
    }
}
