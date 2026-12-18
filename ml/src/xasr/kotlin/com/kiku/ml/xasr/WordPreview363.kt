package com.kiku.ml.xasr

/** A complete replacement for one open line, never a delta to append to the previous preview. */
internal data class Preview363(val revision: Int, val stable: String, val draft: String, val final: Boolean) {
    val text: String get() = stable + draft
}

/**
 * Serial, per-utterance readout. The decoder proves [agreed] by intersecting all surviving paths.
 * Its final word can still grow. Only a delimiter inside that proof closes it. Where Han has no
 * spaces, each ideograph is a display unit; leave the last one open for any variation selector.
 */
internal class WordPreview363 {
    private var proof = ""
    private var revision = 0
    private var ended = false

    /** Replace the speculative suffix, even when the new guess is shorter or empty. */
    fun update(best: String, agreed: String): Preview363 {
        check(!ended)
        require(agreed.startsWith(proof) && best.startsWith(agreed))
        val end = closedThrough(agreed)
        proof = agreed
        return Preview363(++revision, best.substring(0, end), best.substring(end), false)
    }

    /** Called once, after the complete terminal acoustic packet(s), including any final correction. */
    fun finish(best: String): Preview363 {
        check(!ended)
        require(best.startsWith(proof))
        ended = true
        return Preview363(++revision, best, "", true)
    }

    private fun closedThrough(value: String): Int {
        var end = 0
        var i = 0
        while (i < value.length) {
            val cp = value.codePointAt(i)
            if (isSeparator(cp)) end = i
            i += Character.charCount(cp)
        }
        return end
    }

    // Match the recorder across different Android and JVM Unicode tables, including supplementary Han.
    private fun isSeparator(cp: Int): Boolean = when (cp) {
        in 9..13, in 28..32, 0x85, 0xa0, 0x1680, in 0x2000..0x200a,
        0x2028, 0x2029, 0x202f, 0x205f, 0x3000, 0x3007, in 0x3400..0x4dbf,
        in 0x4e00..0x9fff, in 0xf900..0xfaff, in 0x20000..0x2a6df, in 0x2a700..0x2ee5f,
        in 0x2f800..0x2fa1f, in 0x30000..0x3347f -> true
        else -> false
    }
}
