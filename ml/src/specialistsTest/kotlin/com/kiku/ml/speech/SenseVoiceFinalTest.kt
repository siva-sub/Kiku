package com.kiku.ml.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SenseVoiceFinalTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `only a complete pinned Mandarin pair makes a lazy optional slot`() {
        val other = mapOf("tokens.txt" to folder.newFile(), "model.int8.onnx" to folder.newFile())
        val names = listOf("sensevoice.int8.onnx", "sensevoice-tokens.txt")
        val files = other + names.associateWith { folder.newFile() }
        assertNotNull(senseVoiceOpener(files)?.invoke())
        for (name in names) {
            assertNull(senseVoiceOpener(files - name))
            assertNull(senseVoiceOpener(files + (name to folder.root)))
        }
    }

    @Test
    fun `only plain nonblank Mandarin text may replace the transcript`() {
        assertEquals("今天 8 点", senseVoiceText("<|zh|>", " 今天 8 点 "))
        assertEquals("你好", senseVoiceText("zh", "你好"))
        for (lang in listOf("", "en", "<|yue|>", "<|nospeech|>", "zh-Hant", "<|zh|><|en|>")) {
            assertEquals("", senseVoiceText(lang, "你好"))
        }
        for (text in listOf(" ", "<|zh|>你好", "你好<|HAPPY|>", "<|Speech|>", "<|NEUTRAL", "Speech|>你好")) {
            assertEquals("", senseVoiceText("zh", text))
        }
    }
}
