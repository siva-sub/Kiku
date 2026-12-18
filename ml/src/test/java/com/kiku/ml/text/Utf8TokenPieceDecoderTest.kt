package com.kiku.ml.text

import org.junit.Assert.assertEquals
import org.junit.Test

class Utf8TokenPieceDecoderTest {
    @Test
    fun completeAsciiPiecePassesThrough() {
        val decoder = Utf8TokenPieceDecoder()
        assertEquals("hello", decoder.accept("hello".toByteArray(Charsets.UTF_8)))
        assertEquals("", decoder.finish())
    }

    @Test
    fun multiByteCharacterSplitAcrossTokenPiecesIsNotCorrupted() {
        val decoder = Utf8TokenPieceDecoder()
        val bytes = "あ".toByteArray(Charsets.UTF_8)
        assertEquals("", decoder.accept(bytes.copyOfRange(0, 1)))
        assertEquals("", decoder.accept(bytes.copyOfRange(1, 2)))
        assertEquals("あ", decoder.accept(bytes.copyOfRange(2, 3)))
    }

    @Test
    fun twoCharactersInOnePieceAndOneSplitKeepOrder() {
        val decoder = Utf8TokenPieceDecoder()
        val bytes = "aあb".toByteArray(Charsets.UTF_8)
        assertEquals("a", decoder.accept(bytes.copyOfRange(0, 1)))
        assertEquals("あ", decoder.accept(bytes.copyOfRange(1, 4)))
        assertEquals("b", decoder.accept(bytes.copyOfRange(4, 5)))
    }

    @Test
    fun genuinelyTruncatedTailBecomesOneReplacementCharacter() {
        val decoder = Utf8TokenPieceDecoder()
        val bytes = "あ".toByteArray(Charsets.UTF_8)
        assertEquals("", decoder.accept(bytes.copyOfRange(0, 2)))
        assertEquals("\uFFFD", decoder.finish())
    }

    @Test
    fun invalidByteBecomesReplacementCharacterAndLaterTextSurvives() {
        val decoder = Utf8TokenPieceDecoder()
        assertEquals("a\uFFFDb", decoder.accept(byteArrayOf(0x61, 0xFF.toByte(), 0x62)))
    }
}
