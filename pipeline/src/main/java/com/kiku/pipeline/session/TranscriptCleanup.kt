package com.kiku.pipeline.session

import com.kiku.core.CleanupStatus
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource
import java.util.Collections
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Reader-selected post-meeting tools. No default, routing, or fallback to a different provider. */
enum class CleanupPass(val label: String) {
    SPOKENLY("Spokenly"), HORIZON("Horizon"), LECTIO("Lectio")
}

/** Validate the complete glossary before opening a model; never truncate it or include it in a version. */
class CleanupRequest(val pass: CleanupPass, glossary: String = "") {
    internal val terms: List<String>

    init {
        require(glossary.length <= MAX_GLOSSARY_INPUT)
        val words = glossary.split(',', '\r', '\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        require((pass == CleanupPass.LECTIO) == words.isNotEmpty())
        require(words.size <= 64 && words.sumOf { it.length } <= 1024)
        require(words.all { it.length <= 80 && it.isPlainText() && it.any(Char::isLetterOrDigit) })
        terms = Collections.unmodifiableList(words)
    }

    companion object {
        const val MAX_GLOSSARY_INPUT = 2048
    }
}

enum class CleanupRisk { WORDS, DATE, NUMBER, NEGATION }

/** Speaker and time are for orientation in the preview, never inputs to inference. */
class CleanupChange internal constructor(
    val id: String,
    val speaker: String,
    val stamp: String,
    val before: String,
    val after: String,
    val risks: Set<CleanupRisk>
)

/** An in-memory proposal bound to its exact version and all projected turns, including hidden ones. */
class CleanupPreview internal constructor(
    val sessionId: String,
    val pass: CleanupPass,
    val skipped: Int,
    val rejected: Int,
    changes: List<CleanupChange>,
    internal val head: String?,
    internal val expected: List<Utterance>
) {
    val changes: List<CleanupChange> = Collections.unmodifiableList(changes)

    /** The caller can choose a subset, never supply new text, IDs, or speaker/timing metadata. */
    internal fun applyTo(lines: List<Utterance>, approved: Set<String>): List<Utterance> {
        val selected = changes.filter { it.id in approved }.associateBy { it.id }
        require(selected.isNotEmpty() && selected.keys == approved) { "Select changes from this preview" }
        return lines.map { line ->
            val change = selected[line.id] ?: return@map line
            line.copy(cleaned = change.after, cleanupStatus = CleanupStatus.COMPLETED)
        }
    }
}

/** Called on the bounded inference worker, never under the store monitor or on the UI thread. */
internal suspend fun proposeCleanup(
    sessionId: String,
    head: String?,
    lines: List<Utterance>,
    request: CleanupRequest,
    progress: (Int, Int) -> Unit,
    clean: suspend (String, List<String>) -> String
): CleanupPreview {
    val context = currentCoroutineContext()
    context.ensureActive()
    val eligible = lines.filter { it.canClean(request.pass) }
    val changes = mutableListOf<CleanupChange>()
    var rejected = 0
    progress(0, eligible.size)
    for ((index, line) in eligible.withIndex()) {
        context.ensureActive()
        val before = line.displayText
        val after = clean(before, request.terms)
        context.ensureActive()
        if (after.trim() != before.trim()) {
            val risks = reviewCleanup(request, before, after)
            if (risks == null) rejected++ else {
                changes += CleanupChange(line.id, line.speaker.display, line.stamp, before, after, risks)
            }
        }
        progress(index + 1, eligible.size)
    }
    context.ensureActive()
    return CleanupPreview(sessionId, request.pass, lines.size - eligible.size, rejected, changes, head, lines)
}

private fun Utterance.canClean(pass: CleanupPass): Boolean {
    if (hiddenByUser || droppedReason != null) return false
    if (source == UtteranceSource.MANUAL || correctedText != null) return false
    val value = displayText
    val limit = if (pass == CleanupPass.HORIZON) 4096 else 1024
    return value.length <= limit && value.isPlainText() && value.any(Char::isLetter) && value.all { char ->
        !char.isLetter() || when (Character.UnicodeScript.of(char.code)) {
            Character.UnicodeScript.LATIN -> true
            Character.UnicodeScript.HAN -> pass != CleanupPass.LECTIO
            Character.UnicodeScript.TAMIL -> pass == CleanupPass.HORIZON
            else -> false
        }
    }
}

private val unsafeText = Regex("""<\||\|>|<bos>|<eos>|</?think>|[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]""")

internal fun String.isPlainText(): Boolean = !unsafeText.containsMatchIn(this)
