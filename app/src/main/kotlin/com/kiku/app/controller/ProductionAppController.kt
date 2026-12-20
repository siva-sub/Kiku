package com.kiku.app.controller

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.kiku.app.audio.AudioVersion
import com.kiku.app.controller.chat.LibraryChatActions
import com.kiku.core.CaptureScope
import com.kiku.core.CaptureTier
import com.kiku.core.SuggestionFeedback
import com.kiku.core.Verbosity
import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.gateway.ModelList
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.gateway.ThinkingLevel
import com.kiku.pipeline.gateway.speechEndpoint
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The production application, wired to real capture, repositories and native inference rather than demo data. */
class ProductionAppController(context: Context) : AppController, PendingEditsFlusher {
    private val env = AppEnvironment(context.applicationContext)
    override val state: StateFlow<AppSnapshot> = env.snapshot.asStateFlow()
    private val sessions = SessionActions(env)
    private val meetings = MeetingCrudActions(env, sessions) { hiddenId ->
        if (hiddenId != null) {
            providers.revoke(hiddenId)
            assistance.cancelNotesFor(hiddenId)
        }
        chat.cancel()
        chat.search.clear()
        if (state.value.aiEnabled) chat.refresh()
    }
    private val providers = ProviderActions(env)
    private val assistance = IntelligenceActions(env, sessions, providers)
    override val transcriptCleanup: TranscriptCleanupActions = OfflineCleanupActions(env, sessions, assistance.texts)
    private val modelChecks = ModelRuntimeActions(env) { action -> assistance.texts.withDiagnosticSlot(action) }
    private val captureSettings = CaptureSettingsActions(env)
    private val chat = LibraryChatActions(env, providers, assistance.texts)
    private val navigator = AppNavigator(env, sessions, chat) { assistance.ask(it) }
    private val overlay = LiveOverlayActions(env, this, navigator::surface)
    private val recording = RecordingActions(env, sessions, providers, assistance, captureSettings)
    private val speakers = SpeakerActions(env, sessions, assistance::identityChanged)
    private val optionalEngines = OptionalEngineSelection(context.applicationContext)
    init {
        com.kiku.app.recognition.RecognitionEngines.install { options -> RecognitionRuntime(env, options) }
        env.work("model-catalogue") {
            env.models.rows.collect { env.modelRows() }
        }
        env.scope.launch {
            providers.providerConnectionChecks.collect { checks -> env.update { it.copy(providerChecks = checks) } }
        }
        captureSettings.start()
        overlay.start()
        env.scope.launch { captureSettings.state.collect { value -> env.update { it.copy(captureUi = value) } } }
        env.scope.launch { overlay.state.collect { value -> env.update { it.copy(liveSurface = value) } } }
        refresh()
        refreshOptionalEngines()
        if (state.value.meetingDetectionEnabled) env.detection(true)
    }

    override fun refresh() {
        sessions.refresh()
        if (state.value.aiEnabled) chat.refresh()
        captureSettings.refresh(includeCatalog = true)
        env.work("refresh-models") { env.models.refresh(); providers.refresh() }
    }
    override fun acknowledgeRecordingConsent() {
        env.preferences.edit()
            .putBoolean("recording-consent", true)
            // A new reader must finish the explicit setup even if the process dies after consent. Existing
            // installations have no setup-complete key and default to already reviewed.
            .putBoolean("setup-complete", false)
            .apply()
        env.update { it.copy(consentAccepted = true) }
    }
    override fun completeSetup() {
        env.preferences.edit().putBoolean("setup-complete", true).apply()
        env.update { it.copy(setupComplete = true) }
    }
    override suspend fun findInLibrary(request: LibraryQuery) = chat.search.find(request)
    override suspend fun runAudioProcessing(action: suspend () -> Unit) = env.withModelStage(ModelStage.AUDIO, action)
    override suspend fun checkTurnAudio(sessionId: String, id: String?, start: Long, end: Long, expression: Boolean) =
        env.checkClip(sessionId, id, start, end, expression)
    override fun newChat() { chat.newConversation() }
    override fun openChat(id: String) { chat.openConversation(id) }
    override fun setChatScope(scope: ChatScope) { chat.setScope(scope) }
    override fun refreshChatScope() { chat.refreshScope() }
    override fun sendChat(question: String) { if (state.value.aiEnabled) chat.send(question) }
    override fun cancelChat() { chat.cancel() }
    override fun retryChat(messageId: String) { if (state.value.aiEnabled) chat.retry(messageId) }
    override fun deleteChat(id: String) { chat.deleteConversation(id) }
    override fun archiveChat(id: String) { chat.archiveConversation(id) }
    override fun unarchiveChat(id: String) { chat.unarchiveConversation(id) }
    override fun renameChat(id: String, title: String) { chat.renameConversation(id, title) }
    override fun setChatTags(id: String, tags: List<String>) { chat.setConversationTags(id, tags) }
    override fun saveChatDraft(id: String?, text: String) { chat.saveDraft(id, text) }
    override fun clearChatError() { chat.clearError() }
    override fun openChatCitation(citation: ChatCitation, seekAudio: Boolean) { navigator.source(citation, seekAudio) }
    override fun openChatForMeeting(sessionId: String) { navigator.meetingChat(sessionId) }
    override fun openSessionFromLink(sessionId: String) { navigator.sessionLink(sessionId) }
    override fun consumeNavigation(ticket: Long) {
        env.update { if (it.navigation?.ticket == ticket) it.copy(navigation = null) else it }
    }
    override fun consumeAudioSeek(ticket: Long) {
        env.update { if (it.audioSeek?.ticket == ticket) it.copy(audioSeek = null) else it }
    }
    override fun chooseCaptureScope(scope: CaptureScope) = editCapture { captureSettings.saveScope(scope) }
    override fun setNoiseSuppression(enabled: Boolean) = editCapture { captureSettings.setNoiseSuppression(enabled) }
    override fun setCommunicationEffects(enabled: Boolean) =
        editCapture { captureSettings.setCommunicationEffects(enabled) }
    private fun editCapture(change: () -> Unit) {
        if (RuntimeBudget.anyCaptureActive(env) || pendingCaptureTier != null) {
            env.update { it.copy(error = "Change audio settings after recording stops") }
        } else change()
    }
    override fun refreshCaptureSettings(includeCatalog: Boolean) = captureSettings.refresh(includeCatalog)
    override fun requestShizukuAccess() { captureSettings.requestAccess() }
    override fun openShizukuManager() { navigator.external(captureSettings.managerIntent()) }
    override fun setFloatingControlsEnabled(enabled: Boolean) { overlay.setFloatingControlsEnabled(enabled) }
    override fun setFloatingPreviewEnabled(enabled: Boolean) { overlay.setPreviewEnabled(enabled) }
    override fun requestOverlayAccess() { navigator.external(overlay.overlayAccessIntent()) }
    override fun setAppVisible(visible: Boolean) {
        overlay.setAppVisible(visible)
        if (visible) captureSettings.refresh(includeCatalog = true)
    }
    override fun chooseCaptureTier(tier: CaptureTier) {
        if (RuntimeBudget.anyCaptureActive(env) || pendingCaptureTier != null) {
            return env.update { it.copy(error = "Change the capture source after stopping this recording") }
        }
        env.preferences.edit().putString("capture-tier", tier.name).apply()
        env.update { it.copy(captureTier = tier, roomRecovery = false) }
    }
    override fun chooseMeetingLanguages(languages: Set<MeetingLanguage>, amberNetEnabled: Boolean?) =
        env.chooseMeetingLanguages(languages, amberNetEnabled)
    override fun setFastOverlap(enabled: Boolean) = env.setFastOverlap(enabled)
    override fun setOverlapEnabled(enabled: Boolean) = editCapture {
        env.preferences.edit().putBoolean(OVERLAP_ENABLED, enabled).apply()
        env.update { it.copy(overlapEnabled = enabled) }
    }
    override fun setRoomRecovery(enabled: Boolean) = editCapture {
        env.update { it.copy(roomRecovery = enabled) }
    }
    override fun setRecordOnly(enabled: Boolean) = editCapture {
        env.preferences.edit().putBoolean(RECORD_ONLY, enabled).apply()
        env.update { it.copy(recordOnly = enabled) }
        if (enabled) {
            assistance.yieldAutoNotes()
            env.work("release-warm-speech") { env.speechStandby.discardUnless(null) }
        }
    }
    override fun setAutoNotes(enabled: Boolean) {
        env.preferences.edit().putBoolean(AUTO_NOTES, enabled).apply()
        env.update { it.copy(autoNotes = enabled) }
        if (!enabled) assistance.yieldAutoNotes()
    }
    override fun setWebSearch(id: String, provider: com.kiku.pipeline.gateway.SearchProvider?) =
        providers.web.set(id, provider)
    override fun queueCurrentSpeech() = recording.queueSpeech()
    override fun processQueuedSpeech(id: String) = recording.processQueued(id)
    override fun removeQueuedSpeech(id: String) = recording.removeQueued(id)
    override val pendingCaptureId: String? get() = recording.pendingId
    override fun setThinkingLevel(role: Role, level: ThinkingLevel) = env.chooseThinking(role, level)
    override fun sendWithThinking(question: String, thinking: ThinkingLevel?) {
        if (state.value.aiEnabled) chat.send(question, thinking)
    }
    override fun askWithThinking(question: String, thinking: ThinkingLevel?) {
        if (state.value.aiEnabled) assistance.ask(question, thinking)
    }
    override fun setKrokoEnabled(enabled: Boolean) = env.setEnglishFinals(enabled)
    override fun swapSpeakers(sessionId: String, firstKey: String, secondKey: String) {
        meetings.swap(sessionId, firstKey, secondKey)
    }
    override fun moveMeetingSpeaker(sessionId: String, sourceKey: String, targetKey: String?) {
        meetings.moveSpeaker(sessionId, sourceKey, targetKey)
    }
    override fun dismissVoiceHint(hint: VoiceHint) = env.dismissHint(hint)
    override fun rememberSpeaker(hint: VoiceHint, name: String, isOwner: Boolean) {
        env.saveVoice(hint, name, isOwner, sessions, assistance::identityChanged)
    }
    override fun setAiEnabled(enabled: Boolean) {
        if (enabled == state.value.aiEnabled) return
        env.preferences.edit().putBoolean(AI_PREFERENCE, enabled).apply()
        if (!enabled) {
            state.value.liveSessionId?.let { env.gateway.revokeSearch(it) }
            assistance.revokeVoyage()
        }
        env.update { it.withAssistance(enabled) }
        if (enabled) {
            chat.refresh()
        } else {
            chat.cancel()
            chat.search.clear()
            env.voiceOffers.clear()
            val check = state.value.modelChecks.runningPackId
            val aiSlots = setOf("NOTES", "EMBEDDING", "DICTATION")
            if (state.value.models.any { it.pack.id == check && it.pack.slot.name in aiSlots }) {
                cancelModelRuntimeCheck()
            }
            env.work("stop-assistance") { assistance.disableAi() }
        }
    }
    override fun warmLiveSpeech() { env.warmSpeech() }
    override val pendingCaptureTier: CaptureTier? get() = recording.pendingTier
    override fun prepareStart(personalMic: Boolean) {
        if (state.value.modelChecks.runningPackId != null) return env.update {
            it.copy(error = "Finish the model check before recording") }
        warmLiveSpeech()
        recording.prepare(personalMic)
    }
    override fun commitStart(resultCode: Int, projectionData: Intent?) = recording.commit(resultCode, projectionData)
    override fun cancelStart() { recording.cancel() }
    override fun stop() { if (!speakers.cancelEnrolment()) recording.stop() }
    override fun discardRecording(sessionId: String) = recording.discard(sessionId)
    override fun pauseResume() { recording.pauseResume() }
    override fun toggleMute() { env.capture.setMuted(!env.capture.state.value.muted) }
    override fun openSession(id: String) { sessions.open(id) }
    override fun closeSession() {
        val id = state.value.document?.id ?: return
        if (state.value.voiceHints.any { it.sessionId == id }) {
            env.voiceOffers.clear()
            env.update { it.copy(voiceHints = emptyList()) }
        }
        env.work("close-session") {
            sessions.flushMyNotes(id)
            env.update { if (it.document?.id == id) it.copy(document = null) else it }
        }
    }
    override fun flushPendingEdits() {
        env.work("flush-reader-notes") {
            try { sessions.flushAllMyNotes() } finally { chat.flushDrafts() }
        }
    }
    override fun renameSession(id: String, title: String) { sessions.rename(id, title) }
    override fun deleteSession(id: String) { meetings.moveToTrash(id) }
    override fun archiveSession(id: String) { meetings.archive(id) }
    override fun unarchiveSession(id: String) { meetings.unarchive(id) }
    override fun updateSessionMetadata(id: String, title: String, tags: List<String>) {
        env.updateSessionMetadata(id, title, tags, sessions)
    }
    override fun renameSpeaker(sessionId: String, storageKey: String, name: String) {
        meetings.renameLegacySpeaker(sessionId, storageKey, name)
    }
    override fun confirmSpeaker(sessionId: String, personId: String, name: String) {
        check(
            env.store.append(
                com.kiku.pipeline.session.SessionEvent.Named(
                    sessionId = sessionId,
                    atMs = System.currentTimeMillis(),
                    label = "maybe:$personId",
                    name = name,
                    personId = personId
                )
            )
        )
        sessions.reloadIfOpen(sessionId)
    }
    override fun saveMyNotes(sessionId: String, text: String) { sessions.myNotes(sessionId, text) }
    override fun generateNotes(sessionId: String, templateId: String) =
        generateNotesWithThinking(sessionId, templateId, null)
    override fun generateNotesWithThinking(sessionId: String, templateId: String, thinking: ThinkingLevel?) {
        if (!state.value.aiEnabled) return
        if (state.value.modelChecks.runningPackId != null) {
            env.update { it.copy(error = "Wait for the model check to finish") }
            return
        }
        assistance.generateNotes(sessionId, templateId, thinking)
    }
    override fun cancelNotes() { assistance.cancelNotes() }
    override fun restoreVersion(sessionId: String, version: Int) { sessions.restore(sessionId, version) }
    override fun editBullet(sessionId: String, index: Int, text: String) { sessions.edit(sessionId, index, text) }
    override fun installModel(packId: String) { modelChecks.forget(packId); env.models.install(packId) }
    override fun installGatedModel(id: String, token: String) { modelChecks.forget(id); env.models.install(id, token) }
    override fun cancelModel(packId: String) { env.models.cancel(packId) }
    override fun verifyModel(packId: String) { env.models.verify(packId) }
    override fun checkModelRuntime(packId: String) { modelChecks.check(packId) }
    override fun cancelModelRuntimeCheck() { env.scope.launch { modelChecks.cancelAndDrain() } }
    override fun deleteModel(packId: String) {
        env.scope.launch {
            modelChecks.cancelAndDrain()
            modelChecks.forget(packId)
            env.models.delete(packId)
        }
    }
    override fun selectModel(packId: String) {
        val pack = env.models.packs().firstOrNull { it.id == packId } ?: return
        env.preferences.edit().putString("model.${pack.slot.name}", pack.id).apply()
        env.modelRows()
    }
    override fun refreshOptionalEngines() { env.update { it.copy(optionalEngines = optionalEngines.rows()) } }
    override fun setOptionalEngine(id: String, enabled: Boolean) {
        optionalEngines.setEnabled(id, enabled)
        refreshOptionalEngines()
    }

    override fun downloadOptionalEngine(id: String) = env.downloadEngine(optionalEngines, id)

    override fun importAudio(uri: Uri) { recording.importAudio(listOf(uri)) }
    override fun importAudioFiles(uris: List<Uri>) { recording.importAudio(uris) }
    override fun importAudioFiles(uris: List<Uri>, language: MeetingLanguage?) { recording.importAudio(uris, language) }
    override fun rerunTranscript(sessionId: String, language: MeetingLanguage?, audio: AudioVersion?) =
        recording.replay(sessionId, language, audio)
    override fun restoreTranscript(sessionId: String, versionId: String) { meetings.restoreTranscript(sessionId, versionId) }
    override fun importMeeting(uri: Uri) { sessions.importMeeting(uri) }
    override fun exportSession(sessionId: String) { sessions.export(sessionId) }
    override fun dismissExport() { sessions.dismissExport() }
    override fun finishExport(sessionId: String, options: com.kiku.app.files.ExportOptions, saveTo: Uri?) {
        sessions.finishExport(sessionId, options, saveTo)
    }
    override fun chooseNotesFolder(uri: Uri) {
        env.work("notes-folder") {
            env.documents.rememberWrite(uri)
            env.preferences.edit().putString("notes-folder", uri.toString()).apply()
            env.update { it.copy(status = "Notes folder selected; exports remain explicit") }
        }
    }
    override fun chooseKnowledgeFolder(uri: Uri) { if (state.value.aiEnabled) assistance.chooseKnowledgeFolder(uri) }
    override fun refreshKnowledge() = assistance.refreshKnowledge()
    override fun indexWithVoyage(key: String?) = assistance.indexWithVoyage(key)
    override fun setVoyage(id: String, key: String?, rerank: Boolean) = assistance.setVoyage(id, key, rerank)
    override fun ask(question: String) { if (state.value.aiEnabled) assistance.ask(question) }
    override fun markSuggestionsRead(latestId: String) { overlay.markSuggestionsRead(latestId) }
    override fun feedback(suggestionId: String, feedback: SuggestionFeedback) =
        assistance.feedback(suggestionId, feedback)
    override fun setVerbosity(verbosity: Verbosity) = assistance.setVerbosity(verbosity)
    override fun setSilenceTimeout(seconds: Int) {
        require(seconds == QUICK_LOCAL_PAUSE || seconds in 0..120)
        env.preferences.edit().putInt("silence-timeout", seconds).apply()
        env.update { it.copy(silenceTimeoutSeconds = seconds) }
    }
    override fun setMeetingDetectionEnabled(enabled: Boolean) { env.detection(enabled) }
    override fun setExternalCommandsEnabled(enabled: Boolean) {
        env.preferences.edit().putBoolean("external-commands", enabled).apply()
        env.update { it.copy(externalCommandsEnabled = enabled) }
    }
    override fun configureProvider(setting: ProviderSetting, key: String?) { providers.configure(setting, key) }
    override fun checkProviderConnection(role: Role) { providers.checkConnection(role) }
    override fun listProviderModels(setting: ProviderSetting, draftKey: String?): ModelList =
        if (setting.providerClass.speechEndpoint != null) env.gateway.listSpeechModels(setting.providerClass, draftKey)
        else env.gateway.listTextModels(setting.role, setting.endpoint, draftKey)
    override fun grantEgress(role: Role) { if (role == Role.ASR || state.value.aiEnabled) providers.grant(role) }
    override fun refuseEgress() { providers.refuse() }
    override fun enrolSpeaker(name: String, isOwner: Boolean) { speakers.enrol(name, isOwner) }
    override suspend fun speakerSample(id: String) = env.profileSample(id)
    override fun reEnrolSpeaker(id: String) { speakers.reEnrol(id) }
    override fun cancelEnrolment() { speakers.cancelEnrolment() }
    override fun deleteSpeaker(id: String) { speakers.delete(id) }
    override fun chooseOwnerProfile(id: String?) { speakers.chooseOwner(id) }
    override fun updateSpeakerProfile(id: String, name: String, tags: Set<String>) { speakers.edit(id, name, tags) }
    override fun createMeeting(title: String) { meetings.create(title) }
    override fun addMeetingParticipant(sessionId: String, name: String, profileId: String?) {
        meetings.addParticipant(sessionId, name, profileId)
    }
    override fun renameMeetingParticipant(sessionId: String, participantId: String, name: String) {
        meetings.renameParticipant(sessionId, participantId, name)
    }
    override fun removeMeetingParticipant(sessionId: String, participantId: String) {
        meetings.removeParticipant(sessionId, participantId)
    }
    override fun reassignMeetingSpeaker(sessionId: String, scope: com.kiku.core.SpeakerCorrectionScope,
        participantId: String?) { meetings.reassign(sessionId, scope, participantId) }
    override fun addTranscriptTurn(sessionId: String, text: String, startMs: Long, endMs: Long,
        participantId: String?) {
        meetings.addTurn(sessionId, text, startMs, endMs, participantId)
    }
    override fun editTranscriptTurn(sessionId: String, utteranceId: String, text: String) {
        meetings.editTurn(sessionId, utteranceId, text)
    }
    override fun retimeTranscriptTurn(
        sessionId: String, utteranceId: String, startMs: Long, endMs: Long, corrected: String?
    ) {
        meetings.retimeTurn(sessionId, utteranceId, startMs, endMs, corrected)
    }
    override fun removeTranscriptTurns(sessionId: String, ids: Set<String>) {
        meetings.removeTurns(sessionId, ids.toSet())
    }
    override fun undoMeetingEdit(sessionId: String) { meetings.undo(sessionId) }
    override fun redoMeetingEdit(sessionId: String) { meetings.redo(sessionId) }
    override fun restoreTrashedSession(sessionId: String) { meetings.restore(sessionId) }
    override fun permanentlyDeleteSession(sessionId: String) { meetings.deletePermanently(sessionId) }
    override fun mergeMeetingParticipants(sessionId: String, sourceParticipantId: String, targetParticipantId: String) {
        meetings.merge(sessionId, sourceParticipantId, targetParticipantId)
    }
    override fun assignNewMeetingParticipant(sessionId: String, name: String,
        scope: com.kiku.core.SpeakerCorrectionScope, profileId: String?) {
        meetings.assignNew(sessionId, name, scope, profileId)
    }
    override fun linkMeetingParticipantProfile(sessionId: String, participantId: String, profileId: String?) {
        meetings.linkProfile(sessionId, participantId, profileId)
    }
}
