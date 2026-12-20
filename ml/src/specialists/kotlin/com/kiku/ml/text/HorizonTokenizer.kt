package com.kiku.ml.text

import com.google.gson.stream.JsonReader
import java.io.File
import java.util.PriorityQueue

/** Token ends are exclusive UTF-16 offsets in the normalized input, or zero for BOS/EOS. */
internal class HorizonEncoding(val ids: LongArray, val ends: IntArray)

/**
 * BPE for the verified Horizon tokenizer only (checked 2026-12-20):
 * https://huggingface.co/Horizon-Labs/multilingual-punctuation-truecase-small
 * Revision 7659418dcd2c0e44ecc6da3ea92e8443e3cf0f85.
 *
 * All 580,604 merges are exactly the splits of vocabulary entries into two vocabulary entries.
 * After whitespace normalization the merge order is result id, then longest left part first.
 * This property of the pin avoids retaining another large table on the Java heap.
 */
internal class HorizonTokenizer(file: File) {
    private val vocabulary = HashMap<String, Int>(350_000)
    private val bytes: IntArray

    init {
        JsonReader(file.bufferedReader()).use { json ->
            json.beginObject()
            while (json.hasNext()) {
                if (json.nextName() == "model") readModel(json) else json.skipValue()
            }
            json.endObject()
        }
        require(vocabulary.size == VOCAB_SIZE && vocabulary["<bos>"] == BOS && vocabulary["<eos>"] == EOS)
        bytes = IntArray(256) { value ->
            val hex = value.toString(16).uppercase().padStart(2, '0')
            requireNotNull(vocabulary[if (value == 9) "\t" else "<0x$hex>"])
        }
    }

    private fun readModel(json: JsonReader) {
        json.beginObject()
        while (json.hasNext()) {
            when (json.nextName()) {
                "type" -> require(json.nextString() == "BPE")
                "byte_fallback" -> require(json.nextBoolean())
                "ignore_merges" -> require(!json.nextBoolean())
                "vocab" -> {
                    json.beginObject()
                    while (json.hasNext()) {
                        checkHorizonCancellation()
                        val token = json.nextName()
                        val id = json.nextInt()
                        require(id == vocabulary.size && id < VOCAB_SIZE)
                        vocabulary[token] = id
                    }
                    json.endObject()
                }
                else -> json.skipValue()
            }
        }
        json.endObject()
    }

    /** Encode a normalized turn, declining reserved markers and oversized input rather than truncating. */
    fun encode(text: String): HorizonEncoding? {
        if (text.isEmpty() || text.length > MAX_CHARS) return null
        if (SPACE in text || '<' in text || "[toxicity=0]" in text) return null
        val ids = LongArray(MAX_TOKENS)
        val ends = IntArray(MAX_TOKENS)
        var size = 0
        ids[size++] = BOS.toLong()
        var start = 0
        while (start < text.length) {
            checkHorizonCancellation()
            val end = text.indexOf(' ', start).let { if (it < 0) text.length else it }
            var piece: Piece? = mergeWord(text, start, end)
            while (piece != null) {
                if (size == MAX_TOKENS - 1) return null
                ids[size] = piece.id.toLong()
                ends[size++] = piece.end
                piece = piece.next
            }
            start = end + 1
        }
        ids[size++] = EOS.toLong()
        return HorizonEncoding(ids.copyOf(size), ends.copyOf(size))
    }

    private class Piece(val text: String, val id: Int, val end: Int) {
        var previous: Piece? = null
        var next: Piece? = null
    }

    private class Merge(val left: Piece, val right: Piece, val id: Int)

    private fun mergeWord(text: String, start: Int, end: Int): Piece {
        // A synthetic initial metaspace shares the first code point’s span. Subsequent ones own a space.
        val prefixEnd = if (start == 0) Character.charCount(text.codePointAt(0)) else start
        var first = Piece(SPACE, vocabulary.getValue(SPACE), prefixEnd)
        val queue = PriorityQueue(MERGE_ORDER)
        fun link(left: Piece?, right: Piece?) {
            left?.next = right
            right?.previous = left
            if (left == null || right == null) return
            if (left.text.isEmpty() || right.text.isEmpty()) return
            val id = vocabulary[left.text + right.text] ?: return
            if (id in MERGED_IDS) queue.add(Merge(left, right, id))
        }

        var last = first
        var offset = start
        while (offset < end) {
            val next = offset + Character.charCount(text.codePointAt(offset))
            val char = text.substring(offset, next)
            val id = vocabulary[char]
            if (id != null) {
                last = Piece(char, id, next).also { link(last, it) }
            } else {
                for (byte in char.toByteArray()) {
                    last = Piece("", bytes[byte.toInt() and 255], next).also { link(last, it) }
                }
            }
            offset = next
        }

        while (queue.isNotEmpty()) {
            val merge = queue.remove()
            val left = merge.left
            val right = merge.right
            if (left.next !== right) continue // A higher-priority merge already consumed one side.
            val result = Piece(left.text + right.text, merge.id, right.end)
            if (left === first) first = result
            link(left.previous, result)
            link(result, right.next)
            left.next = null
            right.next = null
        }
        return first
    }

    companion object {
        const val MAX_CHARS = 4096
        private const val MAX_TOKENS = 399
        private const val VOCAB_SIZE = 256_000
        private const val BOS = 2
        private const val EOS = 1
        private const val SPACE = "▁"
        private val MERGED_IDS = 473..235_247
        private val MERGE_ORDER = compareBy<Merge> { it.id }
            .thenByDescending { it.left.text.length }.thenBy { it.right.end }
    }
}
