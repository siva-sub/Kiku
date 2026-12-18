package com.kiku.ml.text

import org.junit.Assert.assertTrue
import org.junit.Test

class LlamaTextOptionsTest {
    @Test
    fun defaultsLeaveRoomForTheDefaultOutput() {
        val options = LlamaTextOptions()
        assertTrue(options.nCtx > options.maxOutputTokens + 8)
        // NotesGenerator's integrated request is 700 tokens; a lower default cap silently kills the rung.
        assertTrue("local notes must allow a 700-token request", options.maxOutputTokens >= 700)
    }

    @Test(expected = IllegalArgumentException::class)
    fun contextBelowTheFloorIsRejected() {
        LlamaTextOptions(nCtx = 64)
    }

    @Test(expected = IllegalArgumentException::class)
    fun outputThatLeavesNoContextIsRejected() {
        LlamaTextOptions(nCtx = 256, maxOutputTokens = 250)
    }

    @Test(expected = IllegalArgumentException::class)
    fun threadsAreBounded() {
        LlamaTextOptions(threads = 9)
    }
}
