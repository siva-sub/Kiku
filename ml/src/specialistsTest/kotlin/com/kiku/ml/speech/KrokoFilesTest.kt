package com.kiku.ml.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KrokoFilesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `only accepted complete Kroko files are used and never regional aliases`() {
        val components = listOf("encoder", "decoder", "joiner", "tokens")
        val expected = components.associateWith { folder.newFile() }
        val names = listOf("kroko-encoder.onnx", "kroko-decoder.onnx", "kroko-joiner.onnx", "kroko-tokens.txt")
        val pack = names.zip(expected.values).toMap() + components.associateWith { folder.newFile() }
        assertNull(krokoFiles(pack, accepted = false))
        assertEquals(expected, krokoFiles(pack, accepted = true))
        for (name in names) {
            assertNull(krokoFiles(pack - name, accepted = true))
            assertNull(krokoFiles(pack + (name to folder.root.resolve("absent")), accepted = true))
        }
    }
}
