package com.kiku.app.models

import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QualityAssetTest {
    @get:Rule val folder = TemporaryFolder()
    private val pin = QualityAsset("tiny", 3,
        "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")

    @Test fun cacheIsVerifiedAndRepairedWithoutTrustingLength() {
        val root = folder.newFolder()
        val valid = "abc".toByteArray()
        val file = pin.materialize(root) { valid.inputStream() }
        assertArrayEquals(valid, file.readBytes())
        file.writeText("bad")
        val repaired = pin.materialize(root) { valid.inputStream() }
        assertArrayEquals(valid, repaired.readBytes())
        assertTrue(pin.materialize(root) { error("cached") } == file)
    }

    @Test fun corruptOrInterruptedExtractionIsNeverPublished() {
        val root = folder.newFolder()
        for (s in listOf("no", "bad", "abcd")) {
            assertTrue(runCatching { pin.materialize(root) { s.byteInputStream() } }.isFailure)
            assertFalse(root.listFiles().orEmpty().any(File::isFile))
        }
        assertTrue(runCatching { pin.materialize(root) { throw IOException() } }.isFailure)
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }
}
