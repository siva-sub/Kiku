package com.kiku.app.controller

import com.kiku.pipeline.gateway.EgressAudit
import com.kiku.pipeline.gateway.EgressRecord
import java.io.File

/**
 * Egress that is not tied to a meeting still needs a durable record (ADR-0022 rule 4).
 *
 * The meeting file is the normal journal. A settings connection check has no meeting markdown, so it appends
 * to this bounded-purpose file using the same [EgressAudit] schema and event-id idempotency. Only the safe
 * audit fields are written: never a request, response, prompt or key.
 */
internal class DiagnosticEgressLog(private val root: File) {

    @Synchronized
    fun append(record: EgressRecord) {
        root.mkdirs()
        val target = File(root, FILE_NAME)
        val previous = if (target.exists()) target.readText() else null
        val merged = EgressAudit.merge(previous, listOf(record))
        val temp = File(root, "$FILE_NAME.tmp")
        temp.writeText(merged)
        if (!temp.renameTo(target)) {
            target.writeText(merged)
            temp.delete()
        }
    }

    private companion object {
        const val FILE_NAME = "provider-egress.json"
    }
}
