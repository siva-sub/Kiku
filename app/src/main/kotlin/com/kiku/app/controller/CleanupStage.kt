// Provider failures must leave the deterministic transcript usable.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.controller

import android.os.SystemClock
import com.kiku.core.SlotName
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource
import com.kiku.ml.text.LlamaTextGenerator
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.text.TextGenerator
import com.kiku.pipeline.transcript.CleanupMarkers
import com.kiku.pipeline.transcript.DictationCleanup
import com.kiku.pipeline.transcript.MeetingFormatting157
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** Optional final-pass text cleanup (ADR-0031). The already-formatted ASR stays usable without a model. */
internal class CleanupStage(
    private val openGenerator: suspend () -> TextGenerator?,
    private val nowMs: () -> Long,
    private val onFailure: (Exception) -> Unit = {}
) {
    constructor(env: AppEnvironment) : this(
        openGenerator = { openPlan(env) },
        nowMs = SystemClock::elapsedRealtime,
        onFailure = { env.update { it.copy(error = "Cleanup model unavailable") } }
    )

    suspend fun apply(lines: List<Utterance>): List<Utterance> {
        currentCoroutineContext().ensureActive()
        if (lines.none { it.formattedInput() != null }) return lines
        return try {
            val generator = openGenerator() ?: return lines
            generator.use { cleanLines(it, lines) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            onFailure(failure)
            lines
        }
    }

    private suspend fun cleanLines(generator: TextGenerator, lines: List<Utterance>): List<Utterance> {
        val deadline = nowMs() + BUDGET_MS
        val out = ArrayList<Utterance>(lines.size)
        var index = 0
        while (index < lines.size) {
            currentCoroutineContext().ensureActive()
            if (nowMs() >= deadline) {
                out += lines.subList(index, lines.size)
                break
            }
            val end = batchEnd(lines, index)
            when (end - index) {
                0 -> out += lines[index]
                1 -> out += cleanOne(generator, lines[index], deadline)
                else -> out += cleanBatch(generator, lines.subList(index, end), deadline)
            }
            index = maxOf(index + 1, end)
        }
        return out
    }

    private fun Utterance.formattedInput(): String? {
        if (source != UtteranceSource.ASR || correctedText != null || hiddenByUser || droppedReason != null) return null
        if (text.isBlank()) return null
        // Do not build on legacy formatted lines whose words already differ from the decoder's output.
        // Literal markers cannot serve as reliable batch boundaries. Oversized lines skip the model.
        return cleaned?.takeIf {
            it.isNotBlank() && it.length <= MAX_BATCH_CHARS && !BATCH_MARKER.containsMatchIn(it) &&
                MeetingFormatting157.accept(text, it) != null
        }
    }

    /** Bound each call to consecutive eligible lines and the character budget. */
    private fun batchEnd(lines: List<Utterance>, start: Int): Int {
        var end = start
        var chars = 0
        while (end < lines.size && end - start < MAX_BATCH_LINES) {
            val text = lines[end].formattedInput() ?: break
            if (chars + text.length > MAX_BATCH_CHARS) break
            chars += text.length
            end++
        }
        return end
    }

    private suspend fun cleanBatch(generator: TextGenerator, batch: List<Utterance>, deadline: Long): List<Utterance> {
        val inputs = batch.map { it.formattedInput() ?: return batch }
        val marked = CleanupMarkers.encode(inputs)
        val candidate = rewrite(generator, marked, deadline) ?: return batch
        val decoded = decodeBatch(candidate, batch.size)
            ?: return batch.map { cleanOne(generator, it, deadline) }
        // Marker order is checked separately. Every edit must then be safe within the original line.
        return batch.mapIndexed { index, line -> line.acceptCandidate(inputs[index], decoded[index]) }
    }

    private fun decodeBatch(candidate: String, count: Int): List<String>? {
        if (!candidate.startsWith("[[1]]")) return null
        val markers = BATCH_MARKER.findAll(candidate).take(count + 1).map { it.value }.toList()
        // Compare exact strings before the decoder parses integers from model output.
        if (markers != (1..count).map { "[[$it]]" }) return null
        return CleanupMarkers.decode(candidate, count)?.takeIf { lines -> lines.none { it.isBlank() } }
    }

    private suspend fun cleanOne(generator: TextGenerator, line: Utterance, deadline: Long): Utterance {
        val input = line.formattedInput() ?: return line
        val candidate = rewrite(generator, input, deadline) ?: return line
        if (BATCH_MARKER.containsMatchIn(candidate)) return line
        return line.acceptCandidate(input, candidate)
    }

    private fun Utterance.acceptCandidate(input: String, candidate: String): Utterance {
        val formatted = MeetingFormatting157.accept(input, candidate) ?: return this
        // Prove the total edit against literal ASR too, rather than chaining safety assumptions.
        if (MeetingFormatting157.accept(text, formatted) == null) return this
        return if (formatted != input) copy(cleaned = formatted) else this
    }

    /** The generator owns its decode thread; individual retries share the original remaining time. */
    private suspend fun rewrite(generator: TextGenerator, input: String, deadline: Long): String? {
        currentCoroutineContext().ensureActive()
        val remainingMs = deadline - nowMs()
        if (remainingMs <= 0L) return null
        val request = DictationCleanup.request(input)
        return try {
            val result = withTimeoutOrNull(remainingMs) {
                generator.generate(request.copy(deadlineMs = minOf(request.deadlineMs, remainingMs)))
            }
            currentCoroutineContext().ensureActive()
            result?.takeIf { it.complete && nowMs() < deadline }?.text?.trim()?.takeIf { it.isNotBlank() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            onFailure(failure)
            null
        }
    }

    private class Plan(
        private val generator: TextGenerator,
        private val lease: ModelPackLease,
        private val reservation: ModelReservation
    ) : TextGenerator by generator {
        override fun close() {
            reservation.use { lease.use { generator.close() } }
        }
    }

    private companion object {
        const val BUDGET_MS = 90_000L
        const val MAX_BATCH_LINES = 8
        const val MAX_BATCH_CHARS = 1_200
        val BATCH_MARKER = Regex("""\[\[\d+]]""")

        suspend fun openPlan(env: AppEnvironment): Plan? {
            val pack = env.selectedPack(SlotName.DICTATION) ?: return null
            val installed = env.models.rows.value.firstOrNull { it.pack.id == pack.id }?.installed == true
            if (!installed) return null
            // The session is still visible, but all live and final speech reservations have been returned.
            val admission = RuntimeBudget.admit(env, ModelOwner.DICTATION, listOf(pack), includeLive = false)
            val reservation = when (admission) {
                is RuntimeAdmission.Granted -> admission.reservation
                is RuntimeAdmission.Refused -> return null
            }
            var lease: ModelPackLease? = null
            var opened = false
            try {
                val acquired = env.models.lease(pack.id) ?: return null
                lease = acquired
                return Plan(LlamaTextGenerator.open(acquired), acquired, reservation).also { opened = true }
            } finally {
                if (!opened) reservation.use { lease?.close() }
            }
        }
    }
}
