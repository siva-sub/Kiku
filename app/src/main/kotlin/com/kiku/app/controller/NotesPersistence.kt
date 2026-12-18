package com.kiku.app.controller

import com.kiku.core.ActionItem
import com.kiku.core.DerivedTitle
import com.kiku.core.TitleSource
import com.kiku.pipeline.notes.NotesOutcome
import com.kiku.pipeline.notes.NotesResult
import com.kiku.pipeline.session.MeetingFile
import com.kiku.pipeline.session.MeetingPatch
import com.kiku.pipeline.session.NotesStore
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.suggest.FeedbackPolicy

/**
 * Persists a notes run into the meeting file (ADR-0007/0027).
 *
 * [com.kiku.core.NoteBullet] cannot carry an action's owner or due date, so those live beside the version as
 * `x_kiku_action_items` and are rendered into the Action Items section with `openoats/v1`'s
 * `[owner:: Name] [due:: YYYY-MM-DD]` syntax. My notes and the transcript are never passed through this writer.
 * A derived title renames the file and records its real source; a manual title is never overwritten.
 */
internal object NotesPersistence {

    fun persist(
        env: AppEnvironment,
        sessionId: String,
        result: NotesResult,
        title: DerivedTitle,
        unavailableReason: String?
    ) {
        val warning = write(env.store, env.notes, sessionId, result, title, unavailableReason)
        if (warning != null) env.update { it.copy(error = warning) }
    }

    /** The file-writing half, separated so a JVM test can assert the exact sections and metadata. */
    fun write(
        store: SessionStore,
        notes: NotesStore,
        sessionId: String,
        result: NotesResult,
        title: DerivedTitle,
        unavailableReason: String? = null
    ): String? = synchronized(store) {
        // The model may have finished after an archive or deletion. Check under the same lock as those moves.
        if (!store.isActive(sessionId)) return@synchronized null
        // NotesFlow already applied the local fallback before generation. Reapplying it on a failed request
        // can undo a newer transcript edit. Only fresh notes are allowed to update automatic labels.
        result.version?.let { version ->
            notes.append(sessionId, version.copy(actionItems = result.actionItems), result.metadata, title)
        }
        val savedActions = if (result.version == null) result.actionItems else
            notes.read(sessionId).current?.actionItems.orEmpty()
        val reason = (result.outcome as? NotesOutcome.TranscriptOnly)?.reason
            ?.let { listOfNotNull(it, unavailableReason).joinToString("; ") }
            ?: unavailableReason
        val full = linkedMapOf(
            "x_kiku_notes_engine" to result.engine,
            "x_kiku_notes_stats" to statsJson(result, reason),
            "x_kiku_action_items" to actionItemsJson(savedActions)
        ).apply {
            result.version?.templateId?.let { put("x_kiku_notes_template", it) }
            reason?.let { put("x_kiku_notes_reason", it) }
        }
        val compact = mapOf(
            "x_kiku_notes_engine" to result.engine,
            "x_kiku_notes_stats" to statsJson(result, reason)
        )
        val minimal = mapOf("x_kiku_notes_stats" to statsJson(result, reason))
        writeMetadata(store, sessionId, listOf(full, compact, minimal))
            ?: return@synchronized "The meeting no longer exists"
        if (result.version == null && result.actionItems.isNotEmpty()) {
            store.updateContent(sessionId) { content ->
                MeetingPatch.section(content, "Action Items", renderActionItems(result.actionItems))
            }
        }
        null
    }

    /** Fall back to a smaller metadata set when the meeting frontmatter is nearly full. */
    private fun writeMetadata(
        store: SessionStore,
        sessionId: String,
        attempts: List<Map<String, String>>
    ): java.io.File? {
        var lastError: Throwable? = null
        for (metadata in attempts) {
            try {
                return store.updateContent(sessionId) { MeetingPatch.metadata(it, metadata) }
            } catch (error: IllegalStateException) {
                lastError = error
            }
        }
        throw lastError ?: error("the meeting no longer exists")
    }

    fun readActionItems(store: SessionStore, sessionId: String): List<ActionItem> = synchronized(store) {
        if (!store.isActive(sessionId)) return@synchronized emptyList()
        val file = store.fileFor(sessionId) ?: return@synchronized emptyList()
        val section = MeetingFile.parse(file.readText()).sections["Action Items"] ?: return@synchronized emptyList()
        section.lines().mapNotNull { line ->
            val match = ACTION_LINE.matchEntire(line.trim()) ?: return@mapNotNull null
            runCatching {
                ActionItem(
                    task = match.groupValues[1].trim(),
                    owner = match.groupValues[2].trim().takeIf { it.isNotEmpty() },
                    dueIsoDate = match.groupValues[3].trim().takeIf { it.isNotEmpty() }
                )
            }.getOrNull()
        }
    }

    fun statsJson(result: NotesResult, reason: String? = null): String {
        val stats = result.stats
        return JsonText.obj(
            listOf(
                "chunks" to JsonText.number(stats.totalChunks.toLong()),
                "completed" to JsonText.number(stats.completedChunks.toLong()),
                "model_calls" to JsonText.number(stats.modelCalls.toLong()),
                "tokens" to JsonText.number(stats.tokensGenerated.toLong()),
                "duration_ms" to JsonText.number(stats.durationMs),
                "template" to JsonText.string(result.version?.templateId.orEmpty()),
                "reason" to JsonText.nullable(reason),
                "actions" to actionItemsJson(result.actionItems),
                "attempts" to JsonText.array(stats.attempts.map { attempt ->
                    JsonText.obj(
                        listOf(
                            "engine" to JsonText.string(attempt.engineId),
                            "chunks" to JsonText.number(attempt.chunks.toLong()),
                            "success" to JsonText.bool(attempt.success),
                            "reason" to JsonText.nullable(attempt.reason),
                            "phase" to JsonText.nullable(attempt.failure?.phase?.name?.lowercase()),
                            "code" to JsonText.nullable(attempt.failure?.code),
                            "cause" to JsonText.nullable(attempt.failure?.safeCause)
                        )
                    )
                })
            )
        )
    }

    fun actionItemsJson(items: List<ActionItem>): String = JsonText.array(items.map { item ->
        JsonText.obj(
            listOf(
                "task" to JsonText.string(item.task),
                "owner" to JsonText.nullable(item.owner),
                "due" to JsonText.nullable(item.dueIsoDate)
            )
        )
    })

    fun renderActionItems(items: List<ActionItem>): String =
        items.joinToString("\n") { MeetingFile.renderActionItem(it) }

    fun feedbackJson(records: List<FeedbackPolicy.Record>): String = JsonText.array(
        records.takeLast(MAX_FEEDBACK_RECORDS).map { record ->
            JsonText.obj(
                listOf(
                    "suggestion" to JsonText.string(record.suggestionId),
                    "source" to JsonText.string(record.sourceFile),
                    "feedback" to JsonText.string(record.feedback.name),
                    "bonus" to JsonText.number(record.bonusAfter),
                    "at" to JsonText.number(record.atMs)
                )
            )
        }
    )

    /** Recheck ownership inside the rename; a reader edit can race a completed generation. */
    internal fun applyTitle(store: SessionStore, sessionId: String, title: DerivedTitle): String? {
        if (title.source == TitleSource.USER || !store.isActive(sessionId)) return null
        return if (store.rename(sessionId, title.text, title.source) != null) null else "The meeting no longer exists"
    }

    private const val MAX_FEEDBACK_RECORDS = 50

    private val ACTION_LINE = Regex(
        """^- \[ \]\s+(.+?)(?:\s+\[owner::\s*([^\]]+)\])?(?:\s+\[due::\s*(\d{4}-\d{2}-\d{2})\])?\s*$"""
    )
}
