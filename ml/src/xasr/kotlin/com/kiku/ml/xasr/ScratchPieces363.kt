package com.kiku.ml.xasr

import java.security.MessageDigest

internal fun ByteArray.verified363(hash: String): ByteArray = copyOf().also { bytes ->
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    require(digest.joinToString("") { "%02x".format(it) } == hash) { "Unexpected scratch artifact" }
}

/** Only the fresh r261 tokenizer. Decode the entire path, never concatenate independently decoded chunks. */
internal class ScratchPieces363(table: ByteArray) {
    private val pieces = table.verified363("f413552622e757f1d95a5be116bce9501b1a3bccab32bb24c28f3357a095e72f")
        .decodeToString(throwOnInvalidSequence = true).split('\n').map { it.replace('▁', ' ') }

    /** Hide an incomplete terminal UTF-8 sequence until more evidence arrives or true EOF. */
    fun decode(ids: IntArray, count: Int, final: Boolean): String {
        require(count in 0..ids.size)
        val text = StringBuilder()
        var i = 0
        while (i < count) {
            val id = ids[i]
            if (id in BYTES) {
                val bytes = appendByteScalar(text, ids, i, count, final)
                if (bytes == 0) break
                i += bytes
            } else {
                if (id == 2) text.append(" ⁇ ")
                if (id > BYTES.last) {
                    val piece = pieces[id]
                    text.append(if (text.isEmpty()) piece.removePrefix(" ") else piece)
                }
                i++
            }
        }
        return text.toString()
    }

    // SentencePiece emits one replacement per invalid byte, unlike String's decoder for malformed runs.
    private fun appendByteScalar(text: StringBuilder, ids: IntArray, i: Int, n: Int, final: Boolean): Int {
        val lead = ids[i] - BYTES.first
        val size = when (lead) {
            in 0..0x7f -> 1
            in 0xc2..0xdf -> 2
            in 0xe0..0xef -> 3
            in 0xf0..0xf4 -> 4
            else -> 0
        }
        var scalar = if (size == 1) lead else lead and (0x7f shr size)
        for (offset in 1 until size) {
            if (i + offset == n) return if (final) invalid(text) else 0
            val b = ids[i + offset] - BYTES.first
            if (b !in 0x80..0xbf) return invalid(text)
            scalar = (scalar shl 6) or (b and 63)
        }
        if (size == 0 || scalar in 0xd800..0xdfff || scalar > 0x10ffff ||
            (size == 3 && scalar < 0x800) || (size == 4 && scalar < 0x10000)
        ) return invalid(text)
        text.appendCodePoint(scalar)
        return size
    }

    private fun invalid(text: StringBuilder): Int {
        text.append('�')
        return 1
    }

    private companion object {
        val BYTES = 3..258
    }
}
