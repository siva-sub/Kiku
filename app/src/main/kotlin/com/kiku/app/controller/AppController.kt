package com.kiku.app.controller

import android.content.Intent
import android.net.Uri
import com.kiku.core.CaptureScope
import com.kiku.core.CaptureTier
import com.kiku.core.MeetingParticipant
import com.kiku.core.NoteVersion
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerCorrectionScope
import com.kiku.core.SpeakerLabel
import com.kiku.core.SpeakerProfile
import com.kiku.core.Suggestion
import com.kiku.core.SuggestionFeedback
import com.kiku.core.TrashedMeeting
import com.kiku.core.Utterance
import com.kiku.core.Verbosity
import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.gateway.ModelList
import com.kiku.pipeline.gateway.ModelTuning
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderConfiguration
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.ThinkingLevel
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.session.SessionSummary
import java.io.File
import kotlinx.coroutines.flow.StateFlow

/** Immutable projections keep Compose independent of service/native resource lifetimes. */
data class ModelRow(
    val pack: ModelPack,
    val state: ModelUiState,
    val progress: Double? = null,
    val installed: Boolean = false,
    val fitReason: String? = null
)

data class SessionDocument(
    val id: String,
    val title: String,
    val transcript: List<Utterance>,
    val audioFile: File?,
    val myNotes: String = "",
    val versions: List<NoteVersion> = emptyList(),
    val selectedVersion: Int = 0,
    val markdown: String = "",
    val titleSource: String = "fallback",
    val participants: List<MeetingParticipant> = emptyList(),
    /** Distinct diarized voices actually present in the saved transcript (clusters are already normalized). */
    val detectedSpeakers: List<SpeakerLabel> = emptyList(),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val notesNeedReview: Boolean = false,
    val hiddenUtteranceIds: Set<String> = emptySet(),
    val tags: List<String> = emptyList(),
    val transcriptVersions: List<com.kiku.pipeline.session.TranscriptVersion> = emptyList()
)

data class ProviderSetting(
    val role: Role,
    val providerClass: ProviderClass = ProviderClass.ON_DEVICE,
    val endpoint: String = "",
    val model: String = "",
    val hasKey: Boolean = false,
    val allowInsecureLocal: Boolean = false,
    val diarize: Boolean = false,
    val configuration: ProviderConfiguration? = null,
    val tuning: ModelTuning? = null
)

/** A visible prompt and optional live microphone peak; no microphone samples reach Compose. */
data class EnrolmentProgress(val prompt: String, val micLevel: Float? = null)

data class AppSnapshot(
    val sessions: List<SessionSummary> = emptyList(),
    val archivedMeetings: List<SessionSummary> = emptyList(),
    val chat: ChatUiState = ChatUiState(),
    val captureUi: CaptureUiState = CaptureUiState(),
    val liveSurface: LiveSurfaceState = LiveSurfaceState(),
    val navigation: AppNavigation? = null,
    val audioSeek: PendingAudioSeek? = null,
    val document: SessionDocument? = null,
    val liveSessionId: String? = null,
    val phase: SessionPhase = SessionPhase.IDLE,
    val elapsedMs: Long = 0,
    val paused: Boolean = false,
    val muted: Boolean = false,
    val micLevel: Float = 0f,
    val remoteLevel: Float = 0f,
    val provisional: String = "",
    val provisionalId: String? = null,
    val pendingSpeech: List<com.kiku.pipeline.asr.SpeechProgress> = emptyList(),
    val transcript: List<Utterance> = emptyList(),
    val suggestions: List<Suggestion> = emptyList(),
    val queryMessage: String? = null,
    val status: String = "Ready",
    val error: String? = null,
    val models: List<ModelRow> = emptyList(),
    val modelStorage: ModelStorageSummary? = null,
    val modelChecks: ModelCheckUiState = ModelCheckUiState(),
    val providerChecks: Map<Role, ProviderConnectionCheck> = emptyMap(),
    val selectedModels: Map<String, String> = emptyMap(),
    val consentAccepted: Boolean = false,
    val setupComplete: Boolean = false,
    val captureTier: CaptureTier = CaptureTier.MIC_ONLY,
    val verbosity: Verbosity = Verbosity.BALANCED,
    val silenceTimeoutSeconds: Int = 5,
    val notesProgress: String? = null,
    /** 0..1 while the meeting is being re-decoded after Stop; null outside a final pass. */
    val finalProgress: Double? = null,
    val importingAudio: Boolean = false,
    val importRemaining: Int = 0,
    val importPosition: Int = 0,
    val importBatchId: String? = null,
    val importLanguage: MeetingLanguage? = null,
    val reprocessing: Boolean = false,
    val pendingExport: com.kiku.app.files.ExportSource? = null,
    val kbStatus: String = "No knowledge folder selected",
    val recoverySessionIds: List<String> = emptyList(),
    val profiles: List<SpeakerProfile> = emptyList(),
    val enrolment: EnrolmentProgress? = null,
    val providers: List<ProviderSetting> = Role.entries.map { ProviderSetting(it) },
    val pendingEgressRole: Role? = null,
    val egressDescription: String = "",
    val meetingDetectionEnabled: Boolean = false,
    val externalCommandsEnabled: Boolean = false,
    val trashedMeetings: List<TrashedMeeting> = emptyList(),
    /** Build-time optional engines (Desert Ant Voz/Who); empty unless this build includes them. */
    val optionalEngines: List<OptionalEngineRow> = emptyList(),
    /** Empty means Auto: no recognizer is preloaded. */
    val meetingLanguages: Set<MeetingLanguage> = emptySet(),
    val fastOverlap: Boolean = false,
    val amberNetEnabled: Boolean = true,
    val aiEnabled: Boolean = true,
    val voiceHints: List<VoiceHint> = emptyList(),
    val krokoEnabled: Boolean = false,
    val thinkingLevels: Map<Role, ThinkingLevel> = emptyMap()
) {
    fun thinkingFor(role: Role): ThinkingLevel = thinkingLevels[role] ?: ThinkingLevel.OFF
}

/** Application actions; implementations enqueue work rather than doing I/O on Compose's thread. */
interface AppController {
    val state: StateFlow<AppSnapshot>
    fun refresh()
    fun acknowledgeRecordingConsent()
    fun completeSetup()
    suspend fun findInLibrary(request: LibraryQuery): LibraryHits = LibraryHits(unavailable = true)
    suspend fun checkTurnAudio(
        sessionId: String, id: String?, start: Long, end: Long, expression: Boolean
    ): ClipCheck = ClipCheck(problem = "Audio models aren’t available.")
    fun newChat()
    fun openChat(id: String)
    fun setChatScope(scope: ChatScope)
    fun refreshChatScope()
    fun sendChat(question: String)
    fun cancelChat()
    fun retryChat(messageId: String)
    fun deleteChat(id: String)
    fun archiveChat(id: String)
    fun unarchiveChat(id: String)
    fun renameChat(id: String, title: String)
    fun setChatTags(id: String, tags: List<String>)
    fun saveChatDraft(id: String?, text: String)
    fun clearChatError()
    fun openChatCitation(citation: ChatCitation, seekAudio: Boolean)
    fun openChatForMeeting(sessionId: String)
    fun openSessionFromLink(sessionId: String)
    fun consumeNavigation(ticket: Long)
    fun consumeAudioSeek(ticket: Long)
    fun chooseCaptureScope(scope: CaptureScope)
    fun refreshCaptureSettings()
    fun requestShizukuAccess()
    fun openShizukuManager()
    fun setFloatingControlsEnabled(enabled: Boolean)
    fun setFloatingPreviewEnabled(enabled: Boolean)
    fun requestOverlayAccess()
    fun setAppVisible(visible: Boolean)
    fun chooseCaptureTier(tier: CaptureTier)
    fun chooseMeetingLanguages(languages: Set<MeetingLanguage>, amberNetEnabled: Boolean? = null) = Unit
    fun setFastOverlap(enabled: Boolean) = Unit
    fun setAiEnabled(enabled: Boolean) = Unit
    fun setKrokoEnabled(enabled: Boolean) = Unit
    fun swapSpeakers(sessionId: String, firstKey: String, secondKey: String) = Unit
    fun moveMeetingSpeaker(sessionId: String, sourceKey: String, targetKey: String?) = Unit
    fun dismissVoiceHint(hint: VoiceHint) = Unit
    fun rememberSpeaker(hint: VoiceHint, name: String, isOwner: Boolean) = Unit
    fun setThinkingLevel(role: Role, level: ThinkingLevel) = Unit
    fun sendWithThinking(question: String, thinking: ThinkingLevel?) = sendChat(question)
    fun askWithThinking(question: String, thinking: ThinkingLevel?) = ask(question)
    fun generateNotesWithThinking(sessionId: String, templateId: String, thinking: ThinkingLevel?) =
        generateNotes(sessionId, templateId)
    fun warmLiveSpeech() = Unit
    fun prepareStart()
    fun commitStart(resultCode: Int = 0, projectionData: Intent? = null)
    fun cancelStart()
    fun stop()
    fun pauseResume()
    fun toggleMute()
    fun openSession(id: String)
    fun closeSession()
    fun renameSession(id: String, title: String)
    fun deleteSession(id: String)
    fun archiveSession(id: String)
    fun unarchiveSession(id: String)
    fun updateSessionMetadata(id: String, title: String, tags: List<String>)
    fun renameSpeaker(sessionId: String, storageKey: String, name: String)

    /** Turn a "maybe Ana" cluster into a named one, keeping the person id the match produced. */
    fun confirmSpeaker(sessionId: String, personId: String, name: String) = Unit
    fun saveMyNotes(sessionId: String, text: String)
    fun generateNotes(sessionId: String, templateId: String)
    fun cancelNotes()
    fun restoreVersion(sessionId: String, version: Int)
    fun editBullet(sessionId: String, index: Int, text: String)
    fun installModel(packId: String)
    fun installGatedModel(id: String, token: String)
    fun cancelModel(packId: String)
    fun verifyModel(packId: String)
    fun checkModelRuntime(packId: String)
    fun cancelModelRuntimeCheck()
    fun deleteModel(packId: String)
    fun selectModel(packId: String)

    /** Toggle an optional engine; default bodies keep handlers that do not care about them compiling. */
    fun setOptionalEngine(id: String, enabled: Boolean) = Unit

    fun downloadOptionalEngine(id: String) = Unit

    fun refreshOptionalEngines() = Unit
    fun importAudio(uri: Uri)
    fun importAudioFiles(uris: List<Uri>) { uris.forEach(::importAudio) }
    fun importAudioFiles(uris: List<Uri>, language: MeetingLanguage?) { importAudioFiles(uris) }
    fun rerunTranscript(sessionId: String, language: MeetingLanguage? = null) = Unit
    fun restoreTranscript(sessionId: String, versionId: String) = Unit
    fun importMeeting(uri: Uri)
    fun exportSession(sessionId: String)
    fun dismissExport() = Unit
    fun finishExport(sessionId: String, options: com.kiku.app.files.ExportOptions, saveTo: Uri? = null) = Unit
    fun chooseNotesFolder(uri: Uri)
    fun chooseKnowledgeFolder(uri: Uri)
    fun ask(question: String)
    fun markSuggestionsRead(latestId: String) = Unit
    fun feedback(suggestionId: String, feedback: SuggestionFeedback)
    fun setVerbosity(verbosity: Verbosity)
    fun setSilenceTimeout(seconds: Int)
    fun setMeetingDetectionEnabled(enabled: Boolean)
    fun setExternalCommandsEnabled(enabled: Boolean)
    fun configureProvider(setting: ProviderSetting, key: String?)
    fun checkProviderConnection(role: Role)
    fun listProviderModels(setting: ProviderSetting, draftKey: String?): ModelList = ModelList.Unavailable
    fun grantEgress(role: Role)
    fun refuseEgress()
    fun enrolSpeaker(name: String, isOwner: Boolean)
    suspend fun speakerSample(id: String): ProfileSample? = null
    fun reEnrolSpeaker(id: String)
    fun cancelEnrolment()
    fun deleteSpeaker(id: String)
    fun chooseOwnerProfile(id: String?)
    fun updateSpeakerProfile(id: String, name: String, tags: Set<String>)
    fun createMeeting(title: String)
    fun addMeetingParticipant(sessionId: String, name: String, profileId: String? = null)
    fun renameMeetingParticipant(sessionId: String, participantId: String, name: String)
    fun removeMeetingParticipant(sessionId: String, participantId: String)
    fun reassignMeetingSpeaker(sessionId: String, scope: SpeakerCorrectionScope, participantId: String?)
    fun addTranscriptTurn(sessionId: String, text: String, startMs: Long, endMs: Long, participantId: String? = null)
    fun editTranscriptTurn(sessionId: String, utteranceId: String, text: String)
    fun retimeTranscriptTurn(
        sessionId: String, utteranceId: String, startMs: Long, endMs: Long, corrected: String? = null
    ) = Unit
    fun removeTranscriptTurn(sessionId: String, utteranceId: String)
    fun undoMeetingEdit(sessionId: String)
    fun redoMeetingEdit(sessionId: String)
    fun restoreTrashedSession(sessionId: String)
    fun permanentlyDeleteSession(sessionId: String)
    fun mergeMeetingParticipants(sessionId: String, sourceParticipantId: String, targetParticipantId: String)
    fun assignNewMeetingParticipant(sessionId: String, name: String, scope: SpeakerCorrectionScope,
        profileId: String? = null)
    fun linkMeetingParticipantProfile(sessionId: String, participantId: String, profileId: String?)
}
