package com.kiku.app.controller

import com.kiku.core.Stream
import com.kiku.pipeline.asr.LiveSegment
import com.kiku.pipeline.asr.SpeechSpan
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechBatchTest {
    @Test fun onlyLastSiblingReplacesTheSealedDraft() = runBlocking {
        val ids = listOf("a", "a/turn-1", "b/source-0/me/0", "c", "b/source-1/me/20")
        val finals = mutableListOf<Boolean>()
        val actual = mutableListOf<String>()
        ids.map { LiveSegment(SpeechSpan(it, Stream.ME, 0, 100, 100), "words") }
            .publishSpeech { segment, final ->
                finals += final
                actual += segment.span.id
            }
        assertEquals(ids, actual)
        assertEquals(listOf(false, true, false, true, true), finals)
    }
}
