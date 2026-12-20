package com.kiku.pipeline.notes

import com.kiku.core.ActionItem
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion
import com.kiku.core.Utterance
import com.kiku.pipeline.query.speechContext
import com.kiku.pipeline.text.TextGenerator

/** Both LAN and network gateways use the transcript-only prompt; only on-device models may see My notes. */
data class NotesRung(
    val engineId: String,
    val generator: TextGenerator,
    val external: Boolean = engineId.startsWith("gateway:")
)

/**
 * Chunked, cited notes generation (ADR-0010/0016/0027).
 *
 * Each rung is tried in order; a rung that produces a malformed, uncited or incomplete answer is abandoned
 * whole, never half-merged. When every rung fails the result is an explicit transcript-only outcome, because a
 * clean transcript is a valid artefact and an invented summary is not.
 */
class NotesGenerator(
    private val rungs: List<NotesRung>,
    private val clock: () -> Long = System::currentTimeMillis,
    private val chunkChars: Int = 6_000,
    private val maxTokensPerChunk: Int = 700,
    private val deadlineMsPerChunk: Long = 60_000
) {

    suspend fun generate(
        transcript: List<Utterance>,
        template: NoteTemplate,
        myNotes: String = "",
        participants: List<String> = emptyList(),
        previous: NoteVersion? = null,
        previousActionItems: List<ActionItem> = emptyList(),
        onProgress: (NotesProgress) -> Unit = {},
        shouldCancel: () -> Boolean = { false }
    ): NotesResult {
        val started = clock()
        val rows = transcript.filter { it.droppedReason == null && !it.hiddenByUser }
        val revision = TranscriptRevision.of(rows, participants)
        val effectiveChunkChars = rungs.map { it.generator.suggestedChunkChars }
            .minOrNull()?.coerceAtMost(chunkChars) ?: chunkChars
        val chunks = chunk(rows, effectiveChunkChars)
        val attempts = mutableListOf<NotesAttempt>()
        val invalid = when {
            rows.isEmpty() -> "no transcript to summarise"
            rows.any { it.sessionId != rows.first().sessionId } -> "a notes request must use one meeting"
            else -> null
        }
        if (invalid != null) return transcriptOnly(invalid, myNotes, 0, attempts, started)
        if (rungs.isEmpty()) {
            return transcriptOnly("no notes engine is configured", myNotes, chunks.size, attempts, started)
        }
        if (shouldCancel()) return cancelled(myNotes, chunks.size, 0, 0, 0, attempts, started)

        var lastCompleted = 0
        var modelCalls = 0
        var tokens = 0
        for (rung in rungs) {
            val run = runRung(
                rung, chunks, template, myNotes, participants, previous, previousActionItems,
                onProgress, shouldCancel
            )
            attempts += NotesAttempt(rung.engineId, chunks.size, run.success, run.failure?.reason, run.failure)
            lastCompleted = run.completed
            modelCalls += run.calls
            tokens += run.tokens
            if (run.cancelled || shouldCancel()) {
                return cancelled(
                    myNotes, chunks.size, lastCompleted, modelCalls, tokens, attempts, started
                )
            }
            if (run.success) {
                return generated(
                    run, rung, template, myNotes, chunks, modelCalls, tokens, attempts, started, revision
                )
            }
        }
        val reason = attempts.joinToString("; ") { "${it.engineId}: ${it.reason ?: "failed"}" }
        return transcriptOnly(
            "no notes engine produced a valid cited result ($reason)",
            myNotes, chunks.size, attempts, started, lastCompleted, modelCalls, tokens
        )
    }

    private suspend fun runRung(
        rung: NotesRung,
        chunks: List<List<Utterance>>,
        template: NoteTemplate,
        myNotes: String,
        participants: List<String>,
        previous: NoteVersion?,
        previousActionItems: List<ActionItem>,
        onProgress: (NotesProgress) -> Unit,
        shouldCancel: () -> Boolean
    ): RungRun {
        val sections = mutableListOf<NoteSectionResult>()
        val actions = mutableListOf<ActionItem>()
        val metadata = mutableListOf<NotesMetadata>()
        var completed = 0
        var calls = 0
        var tokens = 0
        val extractive = rung.useExtraction(template)
        for (chunk in chunks) {
            val request = when {
                extractive -> ExtractiveNotes.request(chunk, myNotes, maxTokensPerChunk, deadlineMsPerChunk)
                rung.external -> ExternalNotes.request(
                    template, chunk, participants, maxTokensPerChunk, deadlineMsPerChunk
                )
                else -> NotesFormatting.localRequest(
                    template, chunk, participants, myNotes, rung.generator.supportsGrammar,
                    maxTokensPerChunk, deadlineMsPerChunk
                )
            }
            if (shouldCancel()) return RungRun(cancelled = true, completed = completed, calls = calls, tokens = tokens)
            val call = NotesRungCall.run(rung.generator, request)
            if (call is NotesRungCall.Failed) {
                return RungRun(completed = completed, calls = calls, tokens = tokens, failure = call.failure)
            }
            val generated = (call as NotesRungCall.Generated).text
            calls++
            tokens += generated.tokenCount
            val terminalFailure = NotesRungCall.outputFailure(generated)
            if (terminalFailure != null) {
                return RungRun(completed = completed, calls = calls, tokens = tokens, failure = terminalFailure)
            }
            val text = generated.text
            val parsed = when {
                extractive -> ExtractiveNotes.parse(text, chunk, participants)
                rung.external -> ExternalNotes.parse(text, template, chunk, participants)
                else -> NotesParser.parse(text, template, chunk.associate { it.id to it.startMs }, participants)
            }
            when (parsed) {
                is ParsedNotes.Malformed -> return RungRun(
                    completed = completed, calls = calls, tokens = tokens,
                    failure = NotesFailure(NotesFailurePhase.PARSE, "malformed_output", parsed.reason)
                )
                is ParsedNotes.Ok -> {
                    sections += parsed.sections
                    actions += parsed.actionItems
                    metadata += parsed.metadata
                    completed++
                    onProgress(NotesProgress(chunks.size, completed, rung.engineId))
                }
            }
        }
        val merged = mergeSections(template, sections)
        val withEdits = NoteVersionMerger.mergeSections(previous, merged)
        if (withEdits.all { it.bullets.isEmpty() }) {
            return RungRun(
                completed = completed, calls = calls, tokens = tokens,
                failure = NotesFailure(NotesFailurePhase.EMPTY_OUTPUT, "no_usable_bullets")
            )
        }
        return RungRun(
            success = true,
            sections = withEdits,
            metadata = NotesMetadata.merge(metadata),
            actionItems = NoteVersionMerger.mergeActions(previous, previousActionItems, actions),
            completed = completed, calls = calls, tokens = tokens
        )
    }

    private fun generated(
        run: RungRun,
        rung: NotesRung,
        template: NoteTemplate,
        myNotes: String,
        chunks: List<List<Utterance>>,
        modelCalls: Int,
        tokens: Int,
        attempts: List<NotesAttempt>,
        started: Long,
        revision: String
    ): NotesResult {
        val version = NoteVersion(
            templateId = template.id,
            generatedAtMs = clock(),
            engine = if (rung.useExtraction(template)) "${rung.engineId}/extractive" else rung.engineId,
            bullets = run.sections.flatMap { it.bullets },
            afterMyNotesEdit = !rung.external && myNotes.isNotBlank(),
            actionItems = run.actionItems,
            transcriptRevision = revision
        )
        val stats = NotesStats(
            totalChunks = chunks.size,
            completedChunks = run.completed,
            modelCalls = modelCalls,
            tokensGenerated = tokens,
            durationMs = (clock() - started).coerceAtLeast(0),
            attempts = attempts
        )
        return NotesResult(
            outcome = NotesOutcome.Generated(version.engine),
            version = version,
            sections = run.sections,
            myNotes = myNotes,
            markdown = NotesFormatting.renderMarkdown(run.sections, myNotes, run.actionItems),
            stats = stats,
            actionItems = run.actionItems,
            metadata = run.metadata,
            meetingNotes = NotesFormatting.meetingNotes(run.sections, run.actionItems)
        )
    }

    private fun transcriptOnly(
        reason: String,
        myNotes: String,
        totalChunks: Int,
        attempts: List<NotesAttempt>,
        started: Long,
        completed: Int = 0,
        modelCalls: Int = 0,
        tokens: Int = 0
    ): NotesResult = NotesResult(
        outcome = NotesOutcome.TranscriptOnly(reason),
        version = null,
        sections = emptyList(),
        myNotes = myNotes,
        markdown = "",
        stats = NotesStats(totalChunks, completed, modelCalls, tokens, (clock() - started).coerceAtLeast(0), attempts)
    )

    private fun cancelled(
        myNotes: String,
        totalChunks: Int,
        completed: Int,
        modelCalls: Int,
        tokens: Int,
        attempts: List<NotesAttempt>,
        started: Long
    ): NotesResult = NotesResult(
        outcome = NotesOutcome.Cancelled,
        version = null,
        sections = emptyList(),
        myNotes = myNotes,
        markdown = "",
        stats = NotesStats(totalChunks, completed, modelCalls, tokens, (clock() - started).coerceAtLeast(0), attempts)
    )

    private fun chunk(transcript: List<Utterance>, limit: Int = chunkChars): List<List<Utterance>> {
        val chunks = mutableListOf<List<Utterance>>()
        var current = mutableListOf<Utterance>()
        var size = 0
        for (utterance in transcript) {
            val cues = speechContext(utterance)
            val length = utterance.displayText.length + 1 + if (cues.isEmpty()) 0 else cues.length + 1
            if (current.isNotEmpty() && size + length > limit) {
                chunks += current
                current = mutableListOf()
                size = 0
            }
            current += utterance
            size += length
        }
        if (current.isNotEmpty()) chunks += current
        return chunks
    }

    private fun mergeSections(template: NoteTemplate, chunks: List<NoteSectionResult>): List<NoteSectionResult> =
        template.sections.map { section ->
            val bullets = chunks.filter { it.heading == section.heading }.flatMap { it.bullets }
            section.toResult(dedupe(bullets))
        }

    private fun dedupe(bullets: List<NoteBullet>): List<NoteBullet> {
        val byText = LinkedHashMap<String, NoteBullet>()
        for (bullet in bullets) {
            val key = normalise(bullet.text)
            val existing = byText[key]
            byText[key] = if (existing == null) {
                bullet
            } else {
                existing.copy(citations = (existing.citations + bullet.citations).distinct())
            }
        }
        return byText.values.toList()
    }

    private fun NoteSection.toResult(bullets: List<NoteBullet>) = NoteSectionResult(heading, kind, bullets)

    private fun normalise(text: String): String =
        text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }.joinToString(" ")

    private data class RungRun(
        val success: Boolean = false,
        val metadata: NotesMetadata = NotesMetadata(),
        val sections: List<NoteSectionResult> = emptyList(),
        val actionItems: List<ActionItem> = emptyList(),
        val completed: Int = 0,
        val calls: Int = 0,
        val tokens: Int = 0,
        val cancelled: Boolean = false,
        val failure: NotesFailure? = null
    )
}
