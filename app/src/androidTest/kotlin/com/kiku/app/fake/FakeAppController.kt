package com.kiku.app.fake

import android.content.Intent
import android.net.Uri
import com.kiku.app.capture.TierAvailability
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.EnrolmentProgress
import com.kiku.app.controller.ModelUiState
import com.kiku.app.controller.ProviderSetting
import com.kiku.app.controller.SessionDocument
import com.kiku.core.CaptureTier
import com.kiku.core.CaptureScope
import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatScope
import com.kiku.core.MeetingParticipant
import com.kiku.core.NameSource
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.SpeakerCorrectionScope
import com.kiku.core.SpeakerProfile
import com.kiku.core.Stream
import com.kiku.core.SuggestionFeedback
import com.kiku.core.TrashedMeeting
import com.kiku.core.UtteranceSource
import com.kiku.core.Utterance
import com.kiku.core.Verbosity
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.session.SessionSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Test-only AppController. It is not packaged in the app: it lives in androidTest and is installed directly
 * into [com.kiku.app.ui.KikuApp], so the production seam keeps no fallback implementation.
 */
class FakeAppController(
    initial: AppSnapshot = AppSnapshot(),
    private val documents: MutableMap<String, SessionDocument> = mutableMapOf()
) : AppController {

    private val mutableState = MutableStateFlow(initial)
    override val state: StateFlow<AppSnapshot> = mutableState
    override fun setAiEnabled(enabled: Boolean) { mutableState.value = state.value.copy(aiEnabled = enabled) }
    override fun setKrokoEnabled(enabled: Boolean) { mutableState.value = state.value.copy(krokoEnabled = enabled) }
    val actions = mutableListOf<String>()
    private val undo = mutableMapOf<String, ArrayDeque<SessionDocument>>()
    private val redo = mutableMapOf<String, ArrayDeque<SessionDocument>>()

    fun installDocument(document: SessionDocument) {
        documents[document.id] = document
    }

    private fun update(block: AppSnapshot.() -> AppSnapshot) {
        mutableState.value = mutableState.value.block()
    }

    private fun noteAction(action: String) {
        actions += action
    }

    override fun refresh() = noteAction("refresh")

    override fun acknowledgeRecordingConsent() {
        noteAction("acknowledgeRecordingConsent")
        update { copy(consentAccepted = true) }
    }

    override fun completeSetup() {
        noteAction("completeSetup")
        update { copy(setupComplete = true) }
    }

    override fun newChat() = noteAction("newChat")
    override fun openChat(id: String) = noteAction("openChat:$id")
    override fun setChatScope(scope: ChatScope) = noteAction("setChatScope:$scope")
    override fun refreshChatScope() = noteAction("refreshChatScope")
    override fun sendChat(question: String) = noteAction("sendChat:$question")
    override fun cancelChat() = noteAction("cancelChat")
    override fun retryChat(messageId: String) = noteAction("retryChat:$messageId")
    override fun deleteChat(id: String) = noteAction("deleteChat:$id")
    override fun archiveChat(id: String) = noteAction("archiveChat:$id")
    override fun unarchiveChat(id: String) = noteAction("unarchiveChat:$id")
    override fun renameChat(id: String, title: String) = noteAction("renameChat:$id:$title")
    override fun setChatTags(id: String, tags: List<String>) = noteAction("setChatTags:$id")
    override fun saveChatDraft(id: String?, text: String) {
        update { copy(chat = chat.copy(draft = text)) }
    }
    override fun clearChatError() = update { copy(chat = chat.copy(error = null)) }
    override fun openChatCitation(citation: ChatCitation, seekAudio: Boolean) = noteAction("chatCitation:${citation.meetingId}:$seekAudio")
    override fun openChatForMeeting(sessionId: String) = noteAction("chatMeeting:$sessionId")
    override fun openSessionFromLink(sessionId: String) = openSession(sessionId)
    override fun consumeNavigation(ticket: Long) = update { copy(navigation = null) }
    override fun consumeAudioSeek(ticket: Long) = update { copy(audioSeek = null) }
    override fun chooseCaptureScope(scope: CaptureScope) = update { copy(captureUi = captureUi.copy(scope = scope)) }
    override fun refreshCaptureSettings(includeCatalog: Boolean) = noteAction("refreshCaptureSettings")
    fun publishAvailability(tiers: List<TierAvailability>) = update {
        copy(captureUi = captureUi.copy(availability = tiers))
    }
    override fun requestShizukuAccess() = noteAction("requestShizukuAccess")
    override fun openShizukuManager() = noteAction("openShizukuManager")
    override fun setFloatingControlsEnabled(enabled: Boolean) = noteAction("floating:$enabled")
    override fun setFloatingPreviewEnabled(enabled: Boolean) = noteAction("floatingPreview:$enabled")
    override fun requestOverlayAccess() = noteAction("requestOverlayAccess")
    override fun setAppVisible(visible: Boolean) = noteAction("appVisible:$visible")
    override fun checkModelRuntime(packId: String) = noteAction("checkModelRuntime:$packId")
    override fun cancelModelRuntimeCheck() = noteAction("cancelModelRuntimeCheck")
    override fun checkProviderConnection(role: Role) = noteAction("checkProviderConnection:$role")

    override fun chooseCaptureTier(tier: CaptureTier) {
        noteAction("chooseCaptureTier:$tier")
        update { copy(captureTier = tier) }
    }

    override var pendingCaptureTier: CaptureTier? = null
        private set

    override fun prepareStart(personalMic: Boolean) {
        noteAction(if (personalMic) "prepareStart:personal" else "prepareStart")
        pendingCaptureTier = state.value.captureTier
    }

    override fun commitStart(resultCode: Int, projectionData: Intent?) {
        noteAction("commitStart:$resultCode")
        pendingCaptureTier = null
        update {
            copy(
                liveSessionId = "live",
                phase = SessionPhase.RECORDING,
                status = "Recording",
                elapsedMs = 1_000,
                transcript = transcript,
                error = null
            )
        }
    }

    override fun cancelStart() {
        noteAction("cancelStart")
        pendingCaptureTier = null
        update { copy(phase = SessionPhase.IDLE, liveSessionId = null) }
    }

    override fun discardRecording(sessionId: String) = noteAction("discard:$sessionId")

    override fun stop() {
        noteAction("stop")
        val live = mutableState.value
        val document = documents[live.liveSessionId.orEmpty()]
            ?: SessionDocument(
                id = "stopped",
                title = "Stopped meeting",
                transcript = live.transcript,
                audioFile = null
            )
        documents[document.id] = document
        update {
            copy(
                liveSessionId = null,
                phase = SessionPhase.DONE,
                document = document,
                status = "Transcript saved",
                paused = false,
                muted = false
            )
        }
    }

    override fun pauseResume() {
        noteAction("pauseResume")
        update { copy(paused = !paused) }
    }

    override fun toggleMute() {
        noteAction("toggleMute")
        update { copy(muted = !muted) }
    }

    override fun openSession(id: String) {
        noteAction("openSession:$id")
        update { copy(document = documents[id] ?: document) }
    }

    override fun closeSession() {
        noteAction("closeSession")
        update { copy(document = null) }
    }

    override fun renameSession(id: String, title: String) {
        noteAction("renameSession:$id:$title")
        documents[id]?.let { documents[id] = it.copy(title = title, titleSource = "user") }
        update {
            copy(
                document = document?.takeIf { it.id == id }?.copy(title = title, titleSource = "user")
                    ?: document,
                sessions = sessions.map { if (it.sessionId == id) it.copy(title = title) else it }
            )
        }
    }

    override fun archiveSession(id: String) {
        noteAction("archiveSession:$id")
        update {
            val item = sessions.firstOrNull { it.sessionId == id }
                ?: document?.takeIf { it.id == id }?.let { summary(id, it.title).copy(tags = it.tags) }
                ?: return@update this
            copy(sessions = sessions - item, archivedMeetings = archivedMeetings + item)
        }
    }

    override fun unarchiveSession(id: String) {
        noteAction("unarchiveSession:$id")
        update {
            val item = archivedMeetings.firstOrNull { it.sessionId == id } ?: return@update this
            copy(sessions = sessions + item, archivedMeetings = archivedMeetings - item)
        }
    }

    override fun updateSessionMetadata(id: String, title: String, tags: List<String>) {
        noteAction("updateSessionMetadata:$id:$title:${tags.joinToString(",")}")
        fun SessionDocument.changed() = if (this.id == id) copy(title = title, titleSource = "user", tags = tags) else this
        fun SessionSummary.changed() = if (sessionId == id) copy(title = title, tags = tags) else this
        documents[id]?.let { documents[id] = it.changed() }
        update {
            copy(document = document?.changed(), sessions = sessions.map { it.changed() },
                archivedMeetings = archivedMeetings.map { it.changed() })
        }
    }

    override fun deleteSession(id: String) {
        noteAction("deleteSession:$id")
        val trashed = documents[id] ?: state.value.document?.takeIf { it.id == id }
        val summary = (state.value.archivedMeetings + state.value.sessions).firstOrNull { it.sessionId == id }
        update {
            copy(
                sessions = sessions.filterNot { it.sessionId == id },
                archivedMeetings = archivedMeetings.filterNot { it.sessionId == id },
                document = document?.takeIf { it.id != id },
                trashedMeetings = trashedMeetings + TrashedMeeting(
                    sessionId = id,
                    title = trashed?.title ?: summary?.title ?: "Meeting",
                    startedAtMs = 1_700_000_000_000,
                    trashedAtMs = 1_700_000_100_000,
                    utteranceCount = trashed?.transcript?.size ?: summary?.utteranceCount ?: 0,
                    participants = trashed?.participants?.map { it.displayName } ?: summary?.participants.orEmpty()
                )
            )
        }
    }

    override fun renameSpeaker(sessionId: String, storageKey: String, name: String) {
        noteAction("renameSpeaker:$sessionId:$storageKey:$name")
        val current = documents[sessionId] ?: return
        val existing = current.participants.firstOrNull {
            SpeakerLabel.LocalParticipant(it).storageKey == storageKey
        }
        if (existing != null) {
            renameMeetingParticipant(sessionId, existing.id, name)
            return
        }
        val target = current.participants.firstOrNull { it.displayName.equals(name.trim(), ignoreCase = true) }
        if (target != null) {
            reassignMeetingSpeaker(sessionId, SpeakerCorrectionScope.Speaker(storageKey), target.id)
            return
        }
        addMeetingParticipant(sessionId, name, null)
        val added = documents[sessionId]?.participants?.lastOrNull()
        if (added != null) {
            reassignMeetingSpeaker(sessionId, SpeakerCorrectionScope.Speaker(storageKey), added.id)
        }
    }

    override fun saveMyNotes(sessionId: String, text: String) {
        noteAction("saveMyNotes:$sessionId")
        documents[sessionId]?.let { documents[sessionId] = it.copy(myNotes = text) }
        update { copy(document = document?.copy(myNotes = text)) }
    }

    override fun generateNotes(sessionId: String, templateId: String) {
        noteAction("generateNotes:$sessionId:$templateId")
        val version = NoteVersion(
            templateId = templateId,
            generatedAtMs = 1_700_000_000_000,
            engine = "test",
            bullets = listOf(
                NoteBullet("Cited fact from the meeting", emptyList(), com.kiku.core.BulletKind.INFERRED)
            )
        )
        documents[sessionId]?.let { current ->
            documents[sessionId] = current.copy(versions = current.versions + version, selectedVersion = current.versions.size)
        }
        update {
            val current = document
            if (current == null) this else copy(
                document = current.copy(
                    versions = current.versions + version,
                    selectedVersion = current.versions.size
                ),
                notesProgress = null
            )
        }
    }

    override fun cancelNotes() {
        noteAction("cancelNotes")
        update { copy(notesProgress = null) }
    }

    override fun restoreVersion(sessionId: String, version: Int) {
        noteAction("restoreVersion:$sessionId:$version")
        documents[sessionId]?.let { documents[sessionId] = it.copy(selectedVersion = version) }
        update { copy(document = document?.copy(selectedVersion = version)) }
    }

    override fun editBullet(sessionId: String, index: Int, text: String) {
        noteAction("editBullet:$sessionId:$index")
        fun edit(document: SessionDocument): SessionDocument {
            val version = document.versions.getOrNull(document.selectedVersion) ?: return document
            val bullets = version.bullets.toMutableList()
            val bullet = bullets.getOrNull(index) ?: return document
            bullets[index] = bullet.copy(text = text, edited = true)
            val versions = document.versions.toMutableList()
            versions[document.selectedVersion] = version.copy(bullets = bullets)
            return document.copy(versions = versions)
        }
        documents[sessionId]?.let { documents[sessionId] = edit(it) }
        update { copy(document = document?.let(::edit)) }
    }

    override fun installGatedModel(id: String, token: String) = noteAction("installGatedModel:$id")

    override fun installModel(packId: String) {
        noteAction("installModel:$packId")
        update {
            copy(models = models.map {
                if (it.pack.id == packId) {
                    it.copy(
                        progress = 0.5,
                        state = ModelUiState.Downloading(packId, 1, 1, 6_000_000, 12_000_000, 1_500_000)
                    )
                } else {
                    it
                }
            })
        }
    }

    override fun cancelModel(packId: String) {
        noteAction("cancelModel:$packId")
        update {
            copy(models = models.map {
                if (it.pack.id == packId) it.copy(progress = null, state = ModelUiState.Cancelled) else it
            })
        }
    }

    override fun verifyModel(packId: String) = noteAction("verifyModel:$packId")

    override fun deleteModel(packId: String) {
        noteAction("deleteModel:$packId")
        update {
            copy(models = models.map {
                if (it.pack.id == packId) {
                    it.copy(installed = false, state = ModelUiState.NotDownloaded, progress = null)
                } else {
                    it
                }
            })
        }
    }

    override fun selectModel(packId: String) {
        noteAction("selectModel:$packId")
        update {
            val row = models.firstOrNull { it.pack.id == packId }
            if (row == null) this else copy(selectedModels = selectedModels + (row.pack.slot.name to packId))
        }
    }

    override fun importAudio(uri: Uri) = noteAction("importAudio:$uri")
    override fun importMeeting(uri: Uri) = noteAction("importMeeting:$uri")
    override fun exportSession(sessionId: String) = noteAction("exportSession:$sessionId")
    override fun chooseNotesFolder(uri: Uri) = noteAction("chooseNotesFolder:$uri")
    override fun chooseKnowledgeFolder(uri: Uri) = noteAction("chooseKnowledgeFolder:$uri")

    override fun ask(question: String) {
        noteAction("ask:$question")
        update { copy(queryMessage = "Answer grounded in the meeting: $question") }
    }

    override fun feedback(suggestionId: String, feedback: SuggestionFeedback) {
        noteAction("feedback:$suggestionId:$feedback")
    }

    override fun setVerbosity(verbosity: Verbosity) {
        noteAction("setVerbosity:$verbosity")
        update { copy(verbosity = verbosity) }
    }

    override fun setSilenceTimeout(seconds: Int) {
        noteAction("setSilenceTimeout:$seconds")
        update { copy(silenceTimeoutSeconds = seconds) }
    }

    override fun setMeetingDetectionEnabled(enabled: Boolean) {
        noteAction("setMeetingDetectionEnabled:$enabled")
        update { copy(meetingDetectionEnabled = enabled) }
    }

    override fun setExternalCommandsEnabled(enabled: Boolean) {
        noteAction("setExternalCommandsEnabled:$enabled")
        update { copy(externalCommandsEnabled = enabled) }
    }

    override fun configureProvider(setting: ProviderSetting, key: String?) {
        noteAction("configureProvider:${setting.role}:${setting.providerClass}:$key")
        update {
            copy(
                providers = providers.map {
                    if (it.role == setting.role) {
                        setting.copy(hasKey = if (key == null) setting.hasKey else key.isNotEmpty())
                    } else {
                        it
                    }
                }
            )
        }
    }

    override fun grantEgress(role: Role) {
        noteAction("grantEgress:$role")
        update { copy(pendingEgressRole = null) }
    }

    override fun refuseEgress() {
        noteAction("refuseEgress")
        update { copy(pendingEgressRole = null) }
    }

    override fun enrolSpeaker(name: String, isOwner: Boolean) {
        noteAction("enrolSpeaker:$name:$isOwner")
        val profile = SpeakerProfile(
            id = SpeakerId("profile-${mutableState.value.profiles.size + 1}"),
            displayName = name,
            nameSource = NameSource.TYPED,
            enrolledSegments = 2,
            createdAtMs = 1_700_000_000_000
        )
        update { copy(profiles = profiles + profile) }
    }

    override fun reEnrolSpeaker(id: String) {
        noteAction("reEnrolSpeaker:$id")
        update { copy(enrolment = EnrolmentProgress("Speak naturally", 0.25f)) }
    }

    override fun cancelEnrolment() {
        noteAction("cancelEnrolment")
        update { copy(enrolment = null) }
    }

    override fun chooseOwnerProfile(id: String?) {
        noteAction("chooseOwner:$id")
        update { copy(profiles = profiles.map { it.copy(isOwner = it.id.value == id) }, suggestions = emptyList()) }
    }

    override fun updateSpeakerProfile(id: String, name: String, tags: Set<String>) {
        noteAction("updateSpeakerProfile:$id")
        update { copy(profiles = profiles.map {
            if (it.id.value == id) it.copy(displayName = name, tags = tags) else it
        }) }
    }

    override fun deleteSpeaker(id: String) {
        noteAction("deleteSpeaker:$id")
        update { copy(profiles = profiles.filterNot { it.id.value == id }) }
    }

    override fun createMeeting(title: String) {
        noteAction("createMeeting:$title")
        val clean = title.trim().ifBlank { "Meeting" }
        val id = "created-${documents.size + 1}"
        val document = SessionDocument(id = id, title = clean, transcript = emptyList(), audioFile = null,
            titleSource = "user")
        documents[id] = document
        update {
            copy(
                sessions = listOf(FakeAppController.summary(id, clean)) + sessions,
                document = document,
                error = null
            )
        }
    }

    override fun addMeetingParticipant(sessionId: String, name: String, profileId: String?) {
        noteAction("addMeetingParticipant:$sessionId:$name:${profileId.orEmpty()}")
        val current = documents[sessionId] ?: return
        recordEdit(sessionId)
        val participant = MeetingParticipant(
            id = nextParticipantId(current),
            sessionId = sessionId,
            displayName = name.trim(),
            profileId = profileId?.let { SpeakerId(it) }
        )
        publishEdit(sessionId, corrected(current.copy(participants = current.participants + participant)))
    }

    override fun renameMeetingParticipant(sessionId: String, participantId: String, name: String) {
        noteAction("renameMeetingParticipant:$sessionId:$participantId:$name")
        val current = documents[sessionId] ?: return
        recordEdit(sessionId)
        val participants = current.participants.map {
            if (it.id == participantId) it.copy(displayName = name.trim()) else it
        }
        publishEdit(sessionId, corrected(current.copy(
            participants = participants,
            transcript = relabelLocal(current.transcript, participants)
        )))
    }

    override fun removeMeetingParticipant(sessionId: String, participantId: String) {
        noteAction("removeMeetingParticipant:$sessionId:$participantId")
        val current = documents[sessionId] ?: return
        recordEdit(sessionId)
        val participants = current.participants.filterNot { it.id == participantId }
        publishEdit(sessionId, corrected(current.copy(
            participants = participants,
            transcript = relabelLocal(current.transcript, participants)
        )))
    }

    override fun reassignMeetingSpeaker(
        sessionId: String,
        scope: SpeakerCorrectionScope,
        participantId: String?
    ) {
        noteAction("reassignMeetingSpeaker:$sessionId:${scope.actionKey()}:${participantId.orEmpty()}")
        val current = documents[sessionId] ?: return
        val target = participantId?.let { id -> current.participants.firstOrNull { it.id == id } }
        if (participantId != null && target == null) return
        val ids = scopeIds(current, scope)
        recordEdit(sessionId)
        val transcript = current.transcript.map { line ->
            if (line.id in ids) {
                line.copy(speaker = target?.let(SpeakerLabel::LocalParticipant) ?: SpeakerLabel.Unassigned)
            } else {
                line
            }
        }
        publishEdit(sessionId, corrected(current.copy(transcript = transcript)))
    }

    override fun addTranscriptTurn(
        sessionId: String,
        text: String,
        startMs: Long,
        endMs: Long,
        participantId: String?
    ) {
        noteAction("addTranscriptTurn:$sessionId:$text:$startMs:$endMs:${participantId.orEmpty()}")
        val current = documents[sessionId] ?: return
        val participant = participantId?.let { id -> current.participants.firstOrNull { it.id == id } }
        recordEdit(sessionId)
        val line = Utterance(
            id = "$sessionId-manual-${current.transcript.size + 1}",
            sessionId = sessionId,
            stream = Stream.THEM,
            speaker = participant?.let(SpeakerLabel::LocalParticipant) ?: SpeakerLabel.Unassigned,
            text = text.trim(),
            cleanupStatus = com.kiku.core.CleanupStatus.SKIPPED,
            startMs = startMs,
            endMs = endMs,
            source = UtteranceSource.MANUAL
        )
        publishEdit(sessionId, corrected(current.copy(transcript = (current.transcript + line).sortedBy { it.startMs })))
    }

    override fun retimeTranscriptTurn(
        sessionId: String, utteranceId: String, startMs: Long, endMs: Long, corrected: String?
    ) {
        noteAction("retimeTranscriptTurn:$sessionId:$utteranceId:$startMs:$endMs")
        val current = documents[sessionId] ?: return
        recordEdit(sessionId)
        val transcript = current.transcript.map {
            if (it.id == utteranceId) it.copy(startMs = startMs, endMs = endMs,
                correctedText = corrected ?: it.correctedText) else it
        }.sortedBy { it.startMs }
        publishEdit(sessionId, corrected(current.copy(transcript = transcript)))
    }

    override fun editTranscriptTurn(sessionId: String, utteranceId: String, text: String) {
        noteAction("editTranscriptTurn:$sessionId:$utteranceId:$text")
        val current = documents[sessionId] ?: return
        recordEdit(sessionId)
        val transcript = current.transcript.map {
            if (it.id == utteranceId) it.copy(correctedText = text.trim()) else it
        }
        publishEdit(sessionId, corrected(current.copy(transcript = transcript)))
    }

    override fun removeTranscriptTurn(sessionId: String, utteranceId: String) {
        noteAction("removeTranscriptTurn:$sessionId:$utteranceId")
        hideTurns(sessionId, setOf(utteranceId))
    }

    override fun removeTranscriptTurns(sessionId: String, ids: Set<String>) {
        noteAction("removeTranscriptTurns:$sessionId:${ids.sorted().joinToString(",")}")
        hideTurns(sessionId, ids)
    }

    private fun hideTurns(sessionId: String, ids: Set<String>) {
        val current = documents[sessionId] ?: return
        val visible = current.transcript.filter { !it.hiddenByUser && it.droppedReason == null }.map { it.id }
        if (ids.isEmpty() || !visible.containsAll(ids)) return
        recordEdit(sessionId)
        publishEdit(sessionId, corrected(current.copy(
            transcript = current.transcript.filterNot { it.id in ids },
            hiddenUtteranceIds = current.hiddenUtteranceIds + ids
        )))
    }

    override fun undoMeetingEdit(sessionId: String) {
        noteAction("undoMeetingEdit:$sessionId")
        val previous = undo[sessionId]?.removeLastOrNull() ?: return
        val current = documents[sessionId] ?: return
        redo.getOrPut(sessionId) { ArrayDeque() }.addLast(current)
        publishEdit(sessionId, previous)
    }

    override fun redoMeetingEdit(sessionId: String) {
        noteAction("redoMeetingEdit:$sessionId")
        val next = redo[sessionId]?.removeLastOrNull() ?: return
        val current = documents[sessionId] ?: return
        undo.getOrPut(sessionId) { ArrayDeque() }.addLast(current)
        publishEdit(sessionId, next)
    }

    override fun restoreTrashedSession(sessionId: String) {
        noteAction("restoreTrashedSession:$sessionId")
        val meeting = mutableState.value.trashedMeetings.firstOrNull { it.sessionId == sessionId } ?: return
        update {
            copy(
                sessions = listOf(FakeAppController.summary(sessionId, meeting.title)) + sessions,
                trashedMeetings = trashedMeetings.filterNot { it.sessionId == sessionId },
                document = documents[sessionId] ?: document
            )
        }
    }

    override fun permanentlyDeleteSession(sessionId: String) {
        noteAction("permanentlyDeleteSession:$sessionId")
        update { copy(trashedMeetings = trashedMeetings.filterNot { it.sessionId == sessionId }) }
        documents.remove(sessionId)
    }

    override fun mergeMeetingParticipants(
        sessionId: String,
        sourceParticipantId: String,
        targetParticipantId: String
    ) {
        noteAction("mergeMeetingParticipants:$sessionId:$sourceParticipantId:$targetParticipantId")
        if (sourceParticipantId == targetParticipantId) return
        val current = documents[sessionId] ?: return
        val target = current.participants.firstOrNull { it.id == targetParticipantId } ?: return
        if (current.participants.none { it.id == sourceParticipantId }) return
        recordEdit(sessionId)
        val participants = current.participants.filterNot { it.id == sourceParticipantId }
        val transcript = current.transcript.map { line ->
            val local = line.speaker as? SpeakerLabel.LocalParticipant
            if (local?.participant?.id == sourceParticipantId) {
                line.copy(speaker = SpeakerLabel.LocalParticipant(target))
            } else {
                line
            }
        }
        publishEdit(sessionId, corrected(current.copy(participants = participants, transcript = transcript)))
    }

    override fun assignNewMeetingParticipant(
        sessionId: String,
        name: String,
        scope: SpeakerCorrectionScope,
        profileId: String?
    ) {
        noteAction("assignNewMeetingParticipant:$sessionId:$name:${scope.actionKey()}:${profileId.orEmpty()}")
        val current = documents[sessionId] ?: return
        recordEdit(sessionId)
        val participant = MeetingParticipant(
            id = nextParticipantId(current),
            sessionId = sessionId,
            displayName = name.trim(),
            profileId = profileId?.let { SpeakerId(it) }
        )
        val ids = scopeIds(current, scope)
        val transcript = current.transcript.map { line ->
            if (line.id in ids) line.copy(speaker = SpeakerLabel.LocalParticipant(participant)) else line
        }
        publishEdit(sessionId, corrected(current.copy(
            participants = current.participants + participant,
            transcript = transcript
        )))
    }

    override fun linkMeetingParticipantProfile(
        sessionId: String,
        participantId: String,
        profileId: String?
    ) {
        noteAction("linkMeetingParticipantProfile:$sessionId:$participantId:${profileId.orEmpty()}")
        val current = documents[sessionId] ?: return
        if (current.participants.none { it.id == participantId }) return
        recordEdit(sessionId)
        val participants = current.participants.map {
            if (it.id == participantId) {
                it.copy(profileId = profileId?.let { raw -> SpeakerId(raw) })
            } else {
                it
            }
        }
        publishEdit(sessionId, current.copy(participants = participants))
    }

    private fun nextParticipantId(current: SessionDocument): String {
        val max = current.participants.mapNotNull { it.id.removePrefix("participant-").toIntOrNull() }
            .maxOrNull() ?: 0
        return "participant-${max + 1}"
    }

    private fun scopeIds(current: SessionDocument, scope: SpeakerCorrectionScope): Set<String> = when (scope) {
        is SpeakerCorrectionScope.Utterances -> scope.utteranceIds
        is SpeakerCorrectionScope.Speaker ->
            current.transcript.filter { it.speaker.storageKey == scope.storageKey }.mapTo(HashSet()) { it.id }
    }

    private fun recordEdit(sessionId: String) {
        val current = documents[sessionId] ?: return
        undo.getOrPut(sessionId) { ArrayDeque() }.addLast(current)
        redo[sessionId]?.clear()
    }

    private fun corrected(document: SessionDocument): SessionDocument = document.copy(
        notesNeedReview = document.notesNeedReview || document.versions.isNotEmpty()
    )

    private fun publishEdit(sessionId: String, document: SessionDocument) {
        val flags = document.copy(
            canUndo = undo[sessionId]?.isNotEmpty() == true,
            canRedo = redo[sessionId]?.isNotEmpty() == true
        )
        documents[sessionId] = flags
        update { if (this.document?.id == sessionId) copy(document = flags) else this }
    }

    private fun relabelLocal(
        transcript: List<Utterance>,
        participants: List<MeetingParticipant>
    ): List<Utterance> = transcript.map { line ->
        val local = line.speaker as? SpeakerLabel.LocalParticipant ?: return@map line
        val updated = participants.firstOrNull { it.id == local.participant.id }
        line.copy(speaker = updated?.let(SpeakerLabel::LocalParticipant) ?: SpeakerLabel.Unassigned)
    }

    private fun SpeakerCorrectionScope.actionKey(): String = when (this) {
        is SpeakerCorrectionScope.Utterances -> "selected:" + utteranceIds.sorted().joinToString(",")
        is SpeakerCorrectionScope.Speaker -> "speaker:$storageKey"
    }

    companion object {
        fun summary(id: String, title: String = "Standup"): SessionSummary = SessionSummary(
            sessionId = id,
            title = title,
            fileName = "$id.md",
            startedAtMs = 1_700_000_000_000,
            participants = listOf("You", "Ana"),
            utteranceCount = 3,
            hasNotes = true
        )
    }
}
