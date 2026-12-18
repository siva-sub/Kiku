package com.kiku.ml.text

import java.io.ByteArrayOutputStream

/**
 * Turns raw token pieces into text without corrupting a multi-byte character.
 *
 * A llama.cpp token can end in the middle of a UTF-8 sequence: "あ" is three tokens in some vocabularies
 * and one token in others. Decoding each piece independently would print U+FFFD for every split character.
 * This buffers the incomplete tail until the rest arrives; [finish] is the only place a genuinely truncated
 * sequence becomes the replacement character.
 */
class Utf8TokenPieceDecoder {
    private val pending = ByteArrayOutputStream()

    /** Feed one token's bytes; returns the complete characters now available, possibly empty. */
    fun accept(piece: ByteArray): String {
        pending.write(piece)
        val bytes = pending.toByteArray()
        val complete = completePrefixLength(bytes)
        if (complete == 0) return ""
        pending.reset()
        pending.write(bytes, complete, bytes.size - complete)
        return String(bytes, 0, complete, Charsets.UTF_8)
    }

    /** Flush the tail. Only call after the model stopped; an incomplete sequence is then a real defect. */
    fun finish(): String {
        val bytes = pending.toByteArray()
        pending.reset()
        return String(bytes, Charsets.UTF_8)
    }

    private fun completePrefixLength(bytes: ByteArray): Int {
        var index = 0
        while (index < bytes.size) {
            val lead = bytes[index].toInt() and 0xFF
            val width =
                when {
                    lead < 0x80 -> 1

                    lead in 0xC2..0xDF -> 2

                    lead in 0xE0..0xEF -> 3

                    lead in 0xF0..0xF4 -> 4

                    // Invalid lead: let the decoder replace it and keep scanning.
                    else -> 1
                }
            if (index + width > bytes.size) return index
            if (width > 1 &&
                (1 until width).any { offset ->
                    (bytes[index + offset].toInt() and 0xC0) != 0x80
                }
            ) {
                // Invalid continuation: consume the lead, let the replacement stand, continue after it.
                index++
                continue
            }
            index += width
        }
        return index
    }
}
