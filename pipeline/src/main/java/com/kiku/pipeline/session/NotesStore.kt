package com.kiku.pipeline.session

import com.kiku.core.BulletKind
import com.kiku.core.DerivedTitle
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion
import com.kiku.core.TitleSource
import com.kiku.pipeline.notes.NotesMetadata

/** All notes state travels with the meeting file; no second index/database can lose its citations. */
data class StoredNotes(
    val myNotes: String = "",
    val versions: List<NoteVersion> = emptyList(),
    val selectedVersion: Int = 0
) {
    val current: NoteVersion? get() = versions.getOrNull(selectedVersion)
}

class NotesStore(private val sessions: SessionStore) {
    fun read(sessionId: String): StoredNotes {
        val file = sessions.fileFor(sessionId) ?: return StoredNotes()
        val parsed = MeetingFile.parse(file.readText())
        return NoteStateCodec.decode(parsed.frontmatter["x_kiku_note_versions"])
            .copy(myNotes = PersonalNotesMarkdown.decode(parsed.sections["My notes"].orEmpty()))
    }

    fun saveMyNotes(sessionId: String, text: String) {
        require(sessions.updateContent(sessionId) { PersonalNotesMarkdown.update(it, text) } != null) {
            "session does not exist"
        }
    }

    fun append(
        sessionId: String,
        version: NoteVersion,
        metadata: NotesMetadata = NotesMetadata(),
        fallbackTitle: DerivedTitle? = null
    ) = synchronized(sessions) {
        check(sessions.isActive(sessionId)) { "Generated notes require an active meeting" }
        val state = read(sessionId)
        val edited = state.current?.bullets.orEmpty().filter { it.edited }
        val bullets = edited + version.bullets.filter { proposed ->
            edited.none { it.kind == proposed.kind && it.citations == proposed.citations }
        }
        val editedTasks = edited.filter { it.kind == BulletKind.ACTION }.map { it.text }.toSet()
        val tasks = bullets.filter { it.kind == BulletKind.ACTION }.map { it.text }.toSet()
        val actions = state.current?.actionItems.orEmpty().filter { it.task in editedTasks } +
            version.actionItems.filter { it.task in tasks && it.task !in editedTasks }
        val replacement = version.copy(bullets = bullets, actionItems = actions)
        val next = state.copy(versions = state.versions + replacement, selectedVersion = state.versions.size)
        // A late answer may be kept for review, but must not relabel a corrected transcript.
        if (write(sessionId, next, metadata.tags)) {
            val title = metadata.title?.let { DerivedTitle(it, TitleSource.TOPIC) } ?: fallbackTitle
            if (title != null && title.source != TitleSource.USER) sessions.rename(sessionId, title.text, title.source)
        }
    }

    fun restore(sessionId: String, version: Int) {
        val state = read(sessionId)
        require(version in state.versions.indices) { "unknown notes version" }
        write(sessionId, state.copy(selectedVersion = version))
    }

    fun editBullet(sessionId: String, index: Int, text: String) {
        require(text.isNotBlank()) { "a note bullet cannot be blank" }
        val state = read(sessionId)
        val current = requireNotNull(state.current) { "notes were not generated" }
        require(index in current.bullets.indices) { "unknown bullet" }
        val bullets = current.bullets.mapIndexed { i, bullet ->
            if (i == index) bullet.copy(text = text, edited = true) else bullet
        }
        val versions = state.versions.toMutableList()
        val original = current.bullets[index]
        val actions = if (original.kind == BulletKind.ACTION) current.actionItems.map { action ->
            if (action.task == original.text) action.copy(task = text) else action
        } else current.actionItems
        versions[state.selectedVersion] = current.copy(bullets = bullets, actionItems = actions)
        write(sessionId, state.copy(versions = versions))
    }

    /** Return whether the selected version was generated from the current visible input. */
    private fun write(sessionId: String, state: StoredNotes, tags: List<String> = emptyList()): Boolean {
        val current = requireNotNull(state.current)
        val projection = MeetingProjector.build(sessionId, sessions.events(sessionId), includeHidden = false)
        val stale = NotesReview.isStale(state.current, projection)
        val result = sessions.updateContent(sessionId) { content ->
            val fields = mutableMapOf(
                "x_kiku_note_versions" to NoteStateCodec.encode(state),
                "x_kiku_note_citations" to NoteStateCodec.citations(state.versions),
                "x_kiku_notes_engine" to current.engine
            )
            if (!stale && tags.isNotEmpty() && USER_TAGS !in MeetingFile.parse(content).frontmatter) {
                fields[AUTO_TAGS] = tags.joinToString(",", "[", "]", transform = MeetingYaml::quote)
            }
            var updated = MeetingPatch.metadata(content, fields)
            val grouped = current.bullets.groupBy { it.kind }
            updated = MeetingPatch.section(updated, "Summary", grouped[BulletKind.FACT].orEmpty()
                .joinToString("\n\n") { it.text })
            val actionLines = current.actionItems.map { MeetingFile.renderActionItem(it) } +
                grouped[BulletKind.ACTION].orEmpty().filter { bullet ->
                    current.actionItems.none { it.task == bullet.text }
                }.map { "- [ ] ${singleLine(it.text)}" }
            updated = MeetingPatch.section(updated, "Action Items", actionLines.joinToString("\n"))
            updated = MeetingPatch.section(updated, "Decisions", grouped[BulletKind.DECISION].orEmpty()
                .joinToString("\n") { "- ${singleLine(it.text)}" })
            val other = grouped[BulletKind.QUESTION].orEmpty() + grouped[BulletKind.INFERRED].orEmpty()
            if (other.isNotEmpty()) updated = MeetingPatch.section(updated, "Open questions", other.joinToString("\n") {
                "- ${singleLine(it.text)}${if (it.kind == BulletKind.INFERRED) " (inferred)" else ""}"
            })
            NotesReview.sync(updated, stale)
        }
        require(result != null) { "session does not exist" }
        return !stale
    }

    private fun singleLine(text: String): String = text.replace(Regex("\\s+"), " ").trim()
}
