package com.kiku.pipeline.session

import com.kiku.core.ActionItem
import com.kiku.core.BulletKind
import com.kiku.core.Citation
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion
import com.kiku.core.SpeakerId

/** Flat scalars contain encoded JSON strings so frontmatter stays flat, while ids/text remain lossless. */
internal object NoteStateCodec {
    fun encode(state: StoredNotes): String = Json.encodeFlat(buildMap {
        put("selected", state.selectedVersion.toString())
        state.versions.forEachIndexed { index, version -> put("v$index", encodeVersion(version)) }
    })

    fun decode(encoded: String?): StoredNotes {
        val fields = encoded?.let(Json::decodeFlat).orEmpty()
        val versions = fields.entries.filter { it.key.matches(Regex("v[0-9]+")) }
            .sortedBy { it.key.drop(1).toInt() }.mapNotNull { (_, raw) -> raw?.let(::decodeVersion) }
        val selected = (fields["selected"]?.toIntOrNull() ?: versions.lastIndex)
            .coerceIn(0, versions.lastIndex.coerceAtLeast(0))
        return StoredNotes(versions = versions, selectedVersion = selected)
    }

    fun citations(versions: List<NoteVersion>): String = Json.encodeFlat(buildMap {
        versions.forEachIndexed { versionIndex, version -> version.bullets.forEachIndexed { bulletIndex, bullet ->
            put("v${versionIndex}b$bulletIndex", encodeCitations(bullet.citations))
        } }
    })

    private fun encodeVersion(version: NoteVersion): String = Json.encodeFlat(buildMap {
        put("template", version.templateId)
        put("at", version.generatedAtMs.toString())
        put("engine", version.engine)
        put("afterEdit", version.afterMyNotesEdit.toString())
        put("transcript_revision", version.transcriptRevision)
        put("actions", Json.encodeFlat(buildMap {
            version.actionItems.forEachIndexed { index, action -> put("a$index", Json.encodeFlat(mapOf(
                "task" to action.task, "owner" to action.owner, "due" to action.dueIsoDate))) }
        }))
        version.bullets.forEachIndexed { index, bullet -> put("b$index", Json.encodeFlat(mapOf(
            "text" to bullet.text, "kind" to bullet.kind.name, "edited" to bullet.edited.toString(),
            "assignee" to bullet.assignee?.value, "citations" to encodeCitations(bullet.citations)))) }
    })

    private fun encodeCitations(citations: List<Citation>): String = Json.encodeFlat(buildMap {
        citations.forEachIndexed { index, citation -> put("c$index", Json.encodeFlat(mapOf(
            "id" to citation.utteranceId, "at" to citation.atMs.toString()))) }
    })

    private fun decodeVersion(encoded: String): NoteVersion? = runCatching {
        val fields = requireNotNull(Json.decodeFlat(encoded))
        val bullets = fields.entries.filter { it.key.matches(Regex("b[0-9]+")) }
            .sortedBy { it.key.drop(1).toInt() }.map { (_, raw) ->
                val bullet = requireNotNull(raw?.let(Json::decodeFlat))
                val citations = bullet["citations"]?.let(Json::decodeFlat).orEmpty().entries
                    .sortedBy { it.key.drop(1).toInt() }.map { (_, citationText) ->
                        val citation = requireNotNull(citationText?.let(Json::decodeFlat))
                        Citation(requireNotNull(citation["id"]), requireNotNull(citation["at"]).toLong())
                    }
                NoteBullet(requireNotNull(bullet["text"]), citations,
                    BulletKind.valueOf(requireNotNull(bullet["kind"])), bullet["edited"] == "true",
                    bullet["assignee"]?.let(::SpeakerId))
            }
        val actions = fields["actions"]?.let(Json::decodeFlat).orEmpty().entries
            .sortedBy { it.key.drop(1).toInt() }.map { (_, raw) ->
                val action = requireNotNull(raw?.let(Json::decodeFlat))
                ActionItem(requireNotNull(action["task"]), action["owner"], action["due"])
            }
        NoteVersion(requireNotNull(fields["template"]), requireNotNull(fields["at"]).toLong(),
            requireNotNull(fields["engine"]), bullets, fields["afterEdit"] == "true", actions,
            fields["transcript_revision"])
    }.getOrNull()
}
