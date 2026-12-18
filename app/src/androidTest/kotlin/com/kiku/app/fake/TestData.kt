package com.kiku.app.fake

import com.kiku.app.controller.ModelRow
import com.kiku.app.controller.ModelUiState
import com.kiku.app.controller.SessionDocument
import com.kiku.core.Citation
import com.kiku.core.CleanupStatus
import com.kiku.core.Deliverable
import com.kiku.core.Licence
import com.kiku.core.MeetingParticipant
import com.kiku.core.NameSource
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion
import com.kiku.core.SlotName
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.SpeakerProfile
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.model.ModelArtifact
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.model.ModelRuntime

object TestData {
    const val SESSION_ID = "s1"

    fun line(id: String, text: String, startMs: Long, speaker: SpeakerLabel = SpeakerLabel.You): Utterance =
        Utterance(
            id = id,
            sessionId = SESSION_ID,
            stream = if (speaker == SpeakerLabel.You) Stream.ME else Stream.THEM,
            speaker = speaker,
            text = text,
            cleaned = text,
            cleanupStatus = CleanupStatus.COMPLETED,
            startMs = startMs,
            endMs = startMs + 2_000
        )

    fun transcript(): List<Utterance> = listOf(
        line("u1", "Let us start with the pricing deck.", 0),
        line("u2", "The 40-seat tier is the floor.", 3_000, SpeakerLabel.Named(SpeakerId("ana"), "Ana")),
        line("u3", "I will send the comparison today.", 6_000)
    )

    fun participant(id: String, name: String, profileId: SpeakerId? = null): MeetingParticipant =
        MeetingParticipant(id = id, sessionId = SESSION_ID, displayName = name, profileId = profileId)

    fun profile(id: String = "p1", name: String = "Ana"): SpeakerProfile = SpeakerProfile(
        id = SpeakerId(id),
        displayName = name,
        nameSource = NameSource.TYPED,
        enrolledSegments = 3,
        createdAtMs = 1_700_000_000_000
    )

    fun localLine(id: String, text: String, startMs: Long, participant: MeetingParticipant): Utterance =
        Utterance(
            id = id,
            sessionId = SESSION_ID,
            stream = Stream.THEM,
            speaker = SpeakerLabel.LocalParticipant(participant),
            text = text,
            cleaned = text,
            cleanupStatus = CleanupStatus.COMPLETED,
            startMs = startMs,
            endMs = startMs + 2_000
        )

    fun documentWithRoster(): SessionDocument {
        val ana = participant("participant-1", "Ana", SpeakerId("p1"))
        val ben = participant("participant-2", "Ben")
        val version = NoteVersion(
            templateId = "customer-discovery",
            generatedAtMs = 1_700_000_000_000,
            engine = "test",
            bullets = listOf(
                NoteBullet(
                    text = "Ana owns the renewal.",
                    citations = listOf(Citation("u2", 3_000)),
                    kind = com.kiku.core.BulletKind.FACT
                )
            )
        )
        return SessionDocument(
            id = SESSION_ID,
            title = "Acme renewal",
            transcript = listOf(
                localLine("u1", "Let us start with the pricing deck.", 0, ana),
                localLine("u2", "The 40-seat tier is the floor.", 3_000, ben),
                localLine("u3", "I will send the comparison today.", 6_000, ana)
            ),
            audioFile = null,
            participants = listOf(ana, ben),
            versions = listOf(version),
            selectedVersion = 0,
            markdown = "# Acme renewal",
            notesNeedReview = true
        )
    }

    fun document(): SessionDocument {
        val version = NoteVersion(
            templateId = "generic",
            generatedAtMs = 1_700_000_000_000,
            engine = "test",
            bullets = listOf(
                NoteBullet(
                    text = "Ana said the 40-seat tier is the floor.",
                    citations = listOf(Citation("u2", 3_000)),
                    kind = com.kiku.core.BulletKind.FACT
                ),
                NoteBullet(
                    text = "Send the tier comparison today.",
                    citations = listOf(Citation("u3", 6_000)),
                    kind = com.kiku.core.BulletKind.ACTION,
                    edited = true
                )
            )
        )
        return SessionDocument(
            id = SESSION_ID,
            title = "Acme renewal",
            transcript = transcript(),
            audioFile = null,
            myNotes = "they want the 40-seat tier",
            versions = listOf(version, version.copy(templateId = "customer-discovery")),
            selectedVersion = 1,
            markdown = "# Acme renewal\n\n## Summary\n\nTest meeting.",
            titleSource = "topic"
        )
    }

    fun pack(id: String = "m1", installed: Boolean = false, slot: SlotName = SlotName.NOTES): ModelPack {
        val deliverable = Deliverable(
            id = "$id-file",
            displayName = "Test model",
            slot = slot,
            pinnedUrl = "https://example.com/resolve/abc123/file.bin",
            sha256 = "a".repeat(64),
            downloadBytes = 12_000_000,
            residentBytes = 24_000_000,
            licence = Licence.APACHE_2,
            licenceCheckedOn = "2026-10-25",
            evidence = "test fixture"
        )
        return ModelPack(
            id = id,
            displayName = "Test notes model",
            slot = slot,
            runtime = ModelRuntime.LLAMA_GGUF,
            artifacts = listOf(ModelArtifact("file.bin", deliverable)),
            description = "A model row used by the UI test."
        )
    }

    fun modelRow(
        id: String = "m1",
        installed: Boolean = false,
        fitReason: String? = null,
        slot: SlotName = SlotName.NOTES,
        state: ModelUiState = if (installed) ModelUiState.Installed(12_000_000) else ModelUiState.NotDownloaded
    ): ModelRow = ModelRow(
        pack = pack(id, installed, slot),
        state = state,
        progress = null,
        installed = installed,
        fitReason = fitReason
    )
}
