package com.kiku.pipeline.session

import com.kiku.core.ActionItem
import com.kiku.core.MeetingNotes
import com.kiku.core.SessionMeta
import com.kiku.core.Utterance
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Reads/writes the upstream openoats/v1 contract; Kiku metadata stays in flat x_kiku_* scalars. */
object MeetingFile {
    const val SCHEMA = "openoats/v1"
    val TRANSCRIPT_LINE = Regex("""^\[(\d{2}:\d{2}:\d{2})\] \*\*(.+?):\*\* (.*)$""")
    private val fileStamp = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm")
    private val forbiddenName = Regex("[*:\\[\\]\\n\\r]")

    fun fileName(meta: SessionMeta, title: String, zone: ZoneId = ZoneId.systemDefault()): String {
        val start = LocalDateTime.ofInstant(Instant.ofEpochMilli(meta.startedAtMs), zone)
        return "${fileStamp.format(start)}-${kebab(title)}.md"
    }

    fun kebab(title: String): String = title.lowercase()
        .map { if (it.isLetterOrDigit() && it.code < 128) it else '-' }.joinToString("")
        .replace(Regex("-+"), "-").trim('-').take(60).trim('-').ifBlank { "meeting" }

    /** A transcript-only meeting is complete without generated sections (upstream specification §Stages). */
    fun render(
        meta: SessionMeta,
        title: String,
        notes: MeetingNotes?,
        transcript: List<Utterance>,
        zone: ZoneId = ZoneId.systemDefault(),
        extensions: Map<String, String> = emptyMap()
    ): String {
        require(extensions.keys.all { it.startsWith("x_") }) { "extensions must use x_ names" }
        val cleanTitle = title.singleLine().ifBlank { "Meeting" }
        val visible = transcript.filter { it.droppedReason == null && !it.hiddenByUser }
        val actionOwners = notes?.actionItems.orEmpty().mapNotNull { item ->
            item.owner?.trim()?.takeIf { it.isNotEmpty() }
        }
        val participants = (meta.participants + visible.map { it.speaker.display } + actionOwners)
            .map(::sanitisedName).distinct().ifEmpty { listOf("You", "Them") }
        val fields = linkedMapOf(
            "schema" to SCHEMA,
            "title" to cleanTitle,
            "date" to Instant.ofEpochMilli(meta.startedAtMs).atZone(zone).toOffsetDateTime().toString(),
            "x_kiku_session_id" to meta.id,
            "x_kiku_capture_tier" to meta.captureTier.name,
            "x_kiku_phase" to meta.phase.name
        )
        meta.endedAtMs?.let { fields["x_kiku_ended_at"] = it.toString() }
        meta.liveModelId?.let { fields["x_kiku_live_model"] = it }
        meta.finalModelId?.let { fields["engine"] = it; fields["x_kiku_final_model"] = it }
        meta.title?.let { fields["x_kiku_title_source"] = it.source.name }
        fields.putAll(extensions)
        val lines = mutableListOf("---")
        fields.forEach { (key, value) -> lines += "$key: ${MeetingYaml.quote(value)}" }
        lines += "duration: ${((meta.durationMs + 30_000) / 60_000).coerceAtLeast(1)}"
        lines += "participants: ${participants.joinToString(", ", "[", "]", transform = MeetingYaml::quote)}"
        lines += "---"
        check(lines.size <= 40) { "frontmatter exceeds the 40-line budget" }
        lines += listOf("", "# $cleanTitle", "")
        if (notes != null && !notes.isEmpty) {
            lines += listOf("## Summary", "", notes.summary?.trim().orEmpty(), "", "## Action Items", "")
            notes.actionItems.forEach { lines += renderActionItem(it) }
            lines += listOf("", "## Decisions", "")
            notes.decisions.forEach { lines += "- ${it.singleLine()}" }
            lines += ""
        }
        lines += listOf("## Transcript", "")
        visible.forEach { lines += renderUtterance(it); lines += "" }
        return lines.joinToString("\n").trimEnd() + "\n"
    }

    fun renderActionItem(item: ActionItem): String {
        val owner = item.owner?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { " [owner:: ${sanitisedName(it)}]" }.orEmpty()
        val due = item.dueIsoDate?.let { " [due:: $it]" }.orEmpty()
        return "- [ ] ${item.task.singleLine().replace(Regex("\\[[^]]+::[^]]*]"), "")}$owner$due"
    }

    /** Action owners already present in a preserved section; they stay declared people in the frontmatter. */
    fun actionOwners(section: String): List<String> = OWNER_TAG.findAll(section)
        .map { it.groupValues[1].trim() }
        .filter { it.isNotEmpty() }
        .toList()

    fun renderUtterance(utterance: Utterance): String =
        "[${utterance.stamp}] **${sanitisedName(utterance.speaker.display)}:** ${utterance.displayText.singleLine()}"

    data class TranscriptLine(val stamp: String, val speaker: String, val text: String) {
        val startMs: Long get() {
            val (h, m, s) = stamp.split(':').map { it.toLong() }
            return (h * 3600 + m * 60 + s) * 1000
        }
    }

    fun parseTranscriptLine(line: String): TranscriptLine? {
        val match = TRANSCRIPT_LINE.matchEntire(line.trimEnd()) ?: return null
        val (stamp, speaker, text) = match.destructured
        val (_, minute, second) = stamp.split(':').map { it.toInt() }
        if (minute > 59 || second > 59) return null
        return TranscriptLine(stamp, speaker, text)
    }

    data class Parsed(
        val title: String?,
        val participants: List<String>,
        val transcript: List<TranscriptLine>,
        val frontmatter: Map<String, String>,
        val sections: Map<String, String> = emptyMap()
    )

    private val OWNER_TAG = Regex("""\[owner::\s*([^]]+)]""")

    fun parse(content: String): Parsed {
        val lines = content.removePrefix("\uFEFF").replace("\r\n", "\n").lines()
        val first = lines.indexOfFirst { it.isNotBlank() }
        val hasMetadata = first >= 0 && lines[first] == "---"
        val close = if (hasMetadata) (first + 1 until lines.size).firstOrNull { lines[it] == "---" } else null
        val (fields, participants) = if (close != null) MeetingYaml.fields(lines.subList(first + 1, close))
            else emptyMap<String, String>() to emptyList()
        var title: String? = null
        val transcript = mutableListOf<TranscriptLine>()
        val sections = linkedMapOf<String, StringBuilder>()
        var currentSection: String? = null
        var sawTranscript = false
        for (line in lines.drop(close?.plus(1) ?: 0)) {
            when {
                title == null && line.startsWith("# ") -> title = line.removePrefix("# ").trim()
                line.startsWith("## ") -> {
                    currentSection = line.removePrefix("## ").trim()
                    sections.getOrPut(currentSection) { StringBuilder() }
                    if (currentSection == "Transcript") sawTranscript = true
                }
                else -> {
                    currentSection?.let { sections.getValue(it).append(line).append('\n') }
                    if (currentSection == "Transcript" || !sawTranscript && currentSection == null) {
                        parseTranscriptLine(line)?.let { transcript += it }
                    }
                }
            }
        }
        return Parsed(title ?: fields["title"], participants, transcript, fields,
            sections.mapValues { it.value.toString().trim() })
    }

    internal fun sanitisedName(name: String): String = name.replace(forbiddenName, "").trim().ifBlank { "Speaker" }
    private fun String.singleLine(): String = replace(Regex("\\s+"), " ").trim()
}
