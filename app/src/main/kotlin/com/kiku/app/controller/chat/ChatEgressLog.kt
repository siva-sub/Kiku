package com.kiku.app.controller.chat

import com.kiku.pipeline.chat.PreparedChatRequest
import com.kiku.pipeline.gateway.EgressAudit
import com.kiku.pipeline.gateway.EgressRecord
import java.io.File
import java.io.FileOutputStream

/**
 * The durable journal for chat egress (ADR-0029).
 *
 * Chat has no meeting markdown to hold `x_kiku_egress`, and its virtual consent session belongs to a
 * conversation, not a capture. Each batch therefore records the conversation, frozen scope revision/epoch and
 * every contributing meeting id next to the gateway's [EgressAudit] rows. Event ids make a repeat read of the
 * gateway's bounded ring idempotent; the file is trimmed to a bounded number of batches rather than dropping
 * the virtual-session records entirely.
 */
internal class ChatEgressLog(private val root: File) {

    @Synchronized
    fun append(conversationId: String, request: PreparedChatRequest, records: List<EgressRecord>) {
        if (records.isEmpty()) return
        val target = File(root, FILE_NAME)
        val previous = if (target.isFile) target.readText() else ""
        val seen = EVENT_ID.findAll(previous).mapTo(mutableSetOf()) { it.groupValues[1] }
        val fresh = records.filter { it.eventId.isBlank() || seen.add(it.eventId) }
        if (fresh.isEmpty()) return
        val line = batch(conversationId, request, fresh)
        root.mkdirs()
        FileOutputStream(target, true).use { out ->
            out.write((line + "\n").toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        trim(target)
    }

    /** Visible for the storage test; never used by the controller to make a decision. */
    internal fun readText(): String = File(root, FILE_NAME).takeIf { it.isFile }?.readText().orEmpty()

    private fun batch(
        conversationId: String,
        request: PreparedChatRequest,
        records: List<EgressRecord>
    ): String = buildString {
        append("{\"conversationId\":").append(json(conversationId))
        append(",\"scopeRevision\":").append(json(request.scope.revision))
        append(",\"scopeEpoch\":").append(request.scopeEpoch)
        append(",\"meetingIds\":[")
        request.scope.meetingIds.forEachIndexed { index, id ->
            if (index > 0) append(',')
            append(json(id))
        }
        append("],\"egress\":").append(EgressAudit.merge(null, records)).append('}')
    }

    private fun trim(target: File) {
        val lines = target.readLines()
        if (lines.size <= MAX_BATCHES) return
        val kept = lines.takeLast(MAX_BATCHES)
        val temp = File(root, "$FILE_NAME.tmp")
        temp.writeText(kept.joinToString("\n", postfix = "\n"))
        if (!temp.renameTo(target)) {
            target.writeText(kept.joinToString("\n", postfix = "\n"))
            temp.delete()
        }
    }

    private fun json(value: String): String = buildString {
        append('"')
        value.forEach { character ->
            when (character) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (character.code < 0x20) {
                    append("\\u").append(character.code.toString(16).padStart(4, '0'))
                } else {
                    append(character)
                }
            }
        }
        append('"')
    }

    private companion object {
        const val FILE_NAME = "chat-egress.jsonl"
        const val MAX_BATCHES = 200
        val EVENT_ID = Regex("\"eventId\":\"([^\"]+)\"")
    }
}
