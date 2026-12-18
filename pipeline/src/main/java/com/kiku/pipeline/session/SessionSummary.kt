package com.kiku.pipeline.session

import com.kiku.core.DerivedTitle
import com.kiku.core.TitleSource
import com.kiku.pipeline.meeting.MetadataEdit
import com.kiku.pipeline.meeting.TitleTopicExtractor
import java.io.File

/** An unfinished meeting is visible to its reader for recovery but not offered as an AI source. */
data class SessionSummary(val sessionId: String, val title: String, val fileName: String, val startedAtMs: Long,
    val participants: List<String>, val utteranceCount: Int, val hasNotes: Boolean,
    val tags: List<String> = emptyList(), val hasMyNotes: Boolean = false, val unfinished: Boolean = false)

internal const val USER_TAGS = "x_kiku_user_tags"
internal const val AUTO_TAGS = "x_kiku_auto_tags"

/** An explicit empty array suppresses generation; the absence of the field keeps older meetings automatic. */
fun MeetingFile.Parsed.displayTags(): List<String> = frontmatter[USER_TAGS]?.let(MeetingYaml::array)
    ?: frontmatter[AUTO_TAGS]?.let(MeetingYaml::array)?.takeIf { it.isNotEmpty() }
    ?: autoTags()

/** Derive suggestions only from visible turns, never reader notes or generated sections. */
internal fun MeetingFile.Parsed.autoTags(): List<String> =
    TitleTopicExtractor.tags(transcript.asSequence().map { it.text }, participants.toSet())

/** Save both fields as reader-owned metadata in one meeting-file patch, including a deliberate tag clear. */
fun SessionStore.updateMetadata(sessionId: String, title: String, tags: List<String>): File? {
    val edit = MetadataEdit(title, tags)
    edit.error?.let { throw IllegalArgumentException(it) }
    return replaceMetadata(sessionId, DerivedTitle(edit.title, TitleSource.USER), edit.tags)
}
