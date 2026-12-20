package com.kiku.pipeline.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlin.math.roundToLong

/**
 * Decode provider timestamps into utterances without guessing speaker identities or dropping words.
 * Invalid or partial metadata yields no turns: callers still have the complete, authoritative transcript.
 * Limits cover a ten-minute file chunk; socket timestamps can be relative to a longer meeting.
 */
internal object AsrTurns {
    private const val MAX_WORDS = 16_384
    private const val MAX_TURNS = 4096
    private const val MAX_SECONDS = 86_400.0
    private const val PAUSE_MS = 1000
    private const val SPAN_MS = 20_000
    private const val SPAN_CHARS = 240

    fun deepgram(words: JsonArray, diarize: Boolean, transcript: String? = null): List<AsrTurn> =
        align(group(words, diarize, scribe = false), transcript)

    fun elevenLabs(words: JsonArray, diarize: Boolean, transcript: String? = null): List<AsrTurn> {
        val speech = group(words, diarize, scribe = true)
        val turns = align(speech, transcript?.let { speechText(words, it) })
        if (turns.isEmpty()) return turns
        val events = words.mapNotNull { element ->
            val item = element.asJsonObject
            if (!item.isAudioEvent()) return@mapNotNull null
            val label = ScribeCues.label(item.token(true)) ?: return@mapNotNull null
            val speaker = if (diarize) item.speaker(true) else null
            item.timed(label, speaker)
        }
        return ScribeCues.attach(turns, events)
    }

    /** Remove only literal, position-matched event tokens. Ordinary bracketed words are speech. */
    fun speechText(words: JsonArray, text: String): String {
        if (words.size() > MAX_WORDS || words.none { it.isJsonObject && it.asJsonObject.isAudioEvent() }) return text
        val out = StringBuilder()
        var cursor = 0
        var kept = 0
        for (element in words) {
            val item = element.takeIf { it.isJsonObject }?.asJsonObject ?: return text
            val token = item.token(true)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (!item.isAudioEvent()) {
                cursor = text.matchEnd(cursor, token) ?: return text
                continue
            }
            while (cursor < text.length && text[cursor].isWhitespace()) cursor++
            if (!text.startsWith(token, cursor)) continue
            out.append(text, kept, cursor)
            cursor += token.length
            if (out.isEmpty() || out.last().isWhitespace()) {
                while (cursor < text.length && text[cursor].isWhitespace()) cursor++
            }
            kept = cursor
        }
        return if (kept == 0) text else out.append(text, kept, text.length).toString().trim()
    }

    private fun JsonObject.isAudioEvent() = stringOrNull("type") == "audio_event"

    /** Use every word within a Deepgram utterance: its top-level speaker may not own the whole sentence. */
    fun utterances(items: JsonArray, diarize: Boolean, transcript: String): List<AsrTurn> {
        if (items.size() > MAX_TURNS) return emptyList()
        val turns = mutableListOf<AsrTurn>()
        var count = 0
        for (item in items) {
            val part = item.takeIf { it.isJsonObject }?.asJsonObject ?: return emptyList()
            val speaker = if (diarize) part.speaker(false) else null
            val words = part.arrayOrNull("words")
            count += words?.size() ?: 1
            if (count > MAX_WORDS) return emptyList()
            val groups = if (words != null && words.size() > 0) {
                group(words, diarize, scribe = false, defaultSpeaker = speaker)
            } else {
                listOfNotNull(part.stringOrNull("transcript")?.let { part.timed(it, speaker) })
            }
            if (groups.isEmpty()) return emptyList()
            if (groups.first().startMs < (turns.lastOrNull()?.startMs ?: 0L)) return emptyList()
            turns.addAll(groups)
        }
        return align(turns, transcript)
    }

    private fun group(
        words: JsonArray, diarize: Boolean, scribe: Boolean, defaultSpeaker: Int? = null
    ): List<AsrTurn> {
        if (words.size() > MAX_WORDS) return emptyList()
        val result = mutableListOf<AsrTurn>()
        var previousStart = 0L
        for (element in words) {
            val item = element.takeIf { it.isJsonObject }?.asJsonObject ?: return emptyList()
            if (scribe && item.isAudioEvent()) continue
            val token = item.token(scribe) ?: return emptyList()
            // Space and punctuation tokens may be zero-duration; alignment restores them from the text.
            if (token.none(Char::isLetterOrDigit)) continue
            val speaker = if (diarize) item.speaker(scribe) ?: defaultSpeaker else null
            val word = item.timed(token, speaker, allowPoint = scribe) ?: return emptyList()
            if (word.startMs < previousStart) return emptyList()
            previousStart = word.startMs
            result.append(word)
        }
        // Scribe can align several lexical tokens to one instant during crosstalk. Only retain
        // them inside a same-speaker group with a real span; never invent a turn duration.
        return result.takeUnless { turns -> turns.any { it.endMs <= it.startMs } }.orEmpty()
    }

    private fun JsonObject.token(scribe: Boolean): String? {
        val text = if (scribe) stringOrNull("text") else
            stringOrNull("punctuated_word")?.takeIf(String::isNotBlank) ?: stringOrNull("word")
        return text?.takeIf { it.length <= 512 }
    }

    private fun MutableList<AsrTurn>.append(word: AsrTurn) {
        val previous = lastOrNull()
        if (previous == null || previous.speaker != word.speaker || previous.separate(word)) {
            add(word)
        } else {
            this[lastIndex] = previous.copy(endMs = maxOf(previous.endMs, word.endMs),
                text = "${previous.text} ${word.text}")
        }
    }

    private fun AsrTurn.separate(next: AsrTurn) =
        next.startMs - endMs >= PAUSE_MS || next.endMs - startMs > SPAN_MS || text.length >= SPAN_CHARS

    /**
     * Use the original spelling, punctuation and spacing (including scripts without word separators).
     * A provider may give only a prefix of the words; use timings only if the full text aligns in order.
     */
    private fun align(turns: List<AsrTurn>, transcript: String?): List<AsrTurn> {
        if (turns.isEmpty() || turns.size > MAX_TURNS) return emptyList()
        if (transcript == null) return turns
        val result = ArrayList<AsrTurn>(turns.size)
        var cursor = 0
        for ((index, turn) in turns.withIndex()) {
            val start = cursor
            cursor = transcript.matchEnd(cursor, turn.text) ?: return emptyList()
            if (index == turns.lastIndex) {
                if (transcript.substring(cursor).any(Char::isLetterOrDigit)) return emptyList()
                cursor = transcript.length
            }
            val original = transcript.substring(start, cursor).trim()
            if (original.isEmpty()) return emptyList()
            result += turn.copy(text = original)
        }
        return result
    }

    private fun String.matchEnd(start: Int, words: String): Int? {
        var cursor = start
        for (char in words) {
            if (!char.isLetterOrDigit()) continue
            while (cursor < length && !this[cursor].isLetterOrDigit()) cursor++
            if (cursor >= length || !this[cursor].equals(char, ignoreCase = true)) return null
            cursor++
        }
        while (cursor < length && this[cursor].isTrailingMark()) cursor++
        return cursor
    }

    private fun Char.isTrailingMark() = !isLetterOrDigit() && !isWhitespace() && this !in "“‘«（(「『["

    private fun JsonObject.timed(text: String, speaker: Int?, allowPoint: Boolean = false): AsrTurn? {
        val start = millis("start") ?: return null
        val end = millis("end") ?: return null
        if (text.isBlank()) return null
        if (end < start || (!allowPoint && end == start)) return null
        return AsrTurn(start, end, text.trim(), speaker)
    }

    private fun JsonObject.millis(field: String): Long? =
        get(field)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString
            ?.toDoubleOrNull()?.takeIf { it in 0.0..MAX_SECONDS }?.let { (it * 1000).roundToLong() }

    private fun JsonObject.speaker(scribe: Boolean): Int? {
        val value = if (scribe) stringOrNull("speaker_id")?.removePrefix("speaker_") else
            get("speaker")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString
        return value?.toIntOrNull()?.takeIf { it in 0..255 }
    }
}

internal fun JsonObject.stringOrNull(field: String): String? =
    get(field)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

internal fun JsonObject.arrayOrNull(field: String): JsonArray? =
    get(field)?.takeIf { it.isJsonArray }?.asJsonArray
