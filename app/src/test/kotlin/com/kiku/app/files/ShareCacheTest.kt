package com.kiku.app.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class ShareCacheTest {
    @get:Rule val root = TemporaryFolder()

    @Test
    fun eachGrantGetsAnIndependentFileAndStaleCopiesAreRemoved() {
        val cache = ShareCache(root.root)
        val first = cache.stage(ExportFormat.MARKDOWN) { it.write(1) }
        val second = cache.stage(ExportFormat.MEETING) { it.write(2) }
        assertNotEquals(first, second)
        assertEquals("exports", first.parentFile?.name)
        assertEquals("md", first.extension)
        assertEquals(1, first.readBytes().single().toInt())
        assertTrue(first.setLastModified(1))
        cache.stage(ExportFormat.TEXT) { it.write(3) }
        assertFalse(first.exists())
        assertTrue(second.isFile)
    }

    @Test
    fun aMidWriteFailureDoesNotLeaveSensitiveBytesBehind() {
        val cache = ShareCache(root.root)
        assertThrows(IOException::class.java) {
            cache.stage(ExportFormat.WAV) {
                it.write(5)
                throw IOException("out of space")
            }
        }
        assertTrue(root.root.resolve("exports").listFiles().orEmpty().isEmpty())
    }
}
