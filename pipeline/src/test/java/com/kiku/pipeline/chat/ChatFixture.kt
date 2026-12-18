package com.kiku.pipeline.chat

import com.kiku.core.CleanupStatus
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.session.NotesStore
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.session.SessionStore
import java.io.File
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

/** A small real session store for chat tests: the chat domain reads projections, never raw audio. */
internal class ChatFixture(root: File) {

    val sessions = SessionStore(root, ZoneId.of("Asia/Singapore"))
    val notes = NotesStore(sessions)
    private val nextUtterance = AtomicInteger()

    fun meeting(
        id: String,
        title: String,
        startMs: Long,
        lines: List<Utterance>,
        myNotes: String? = null
    ) {
        val meta = SessionMeta(
            id = id,
            startedAtMs = startMs,
            endedAtMs = startMs + 3_600_000,
            phase = SessionPhase.DONE
        )
        sessions.writeMeeting(meta, title, null, lines)
        lines.forEach { sessions.append(SessionEvent.Heard(it)) }
        if (myNotes != null) notes.saveMyNotes(id, myNotes)
    }

    fun line(
        sessionId: String,
        text: String,
        startMs: Long,
        speaker: SpeakerLabel = SpeakerLabel.Them,
        id: String = "$sessionId-u${nextUtterance.incrementAndGet()}",
        droppedReason: String? = null
    ): Utterance = Utterance(
        id = id,
        sessionId = sessionId,
        stream = if (speaker == SpeakerLabel.You) Stream.ME else Stream.THEM,
        speaker = speaker,
        text = text,
        cleaned = null,
        cleanupStatus = CleanupStatus.COMPLETED,
        startMs = startMs,
        endMs = startMs + 1_500,
        droppedReason = droppedReason
    )
}
