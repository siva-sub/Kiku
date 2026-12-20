package com.kiku.app.specialists

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class VerifiedBundleTest {
    @get:Rule val temp = TemporaryFolder()
    private val files = listOf("one", "two").map {
        SpecialistPin(it, it.length.toLong(), MessageDigest.getInstance("SHA-256").digest(it.toByteArray())
            .joinToString("") { b -> "%02x".format(b) })
    }
    private val store by lazy { VerifiedBundle(temp.root, files, partBytes = 2) }

    private fun archive(vararg parts: String): ByteArrayInputStream {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            parts.forEachIndexed { i, s ->
                zip.putNextEntry(ZipEntry("models/${files[i / 2].id}.${i % 2}"))
                zip.write(s.toByteArray())
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("../ignore"))
            zip.write(42)
        }
        return bytes.toByteArray().inputStream()
    }

    @Test fun streamsPinnedPartsWithoutExtractingOtherEntries() {
        val progress = mutableListOf<Long>()
        store.install(archive("on", "e", "tw", "o"), progress::add)
        assertEquals("one", store.requireFile("one").readText())
        assertEquals("two", store.requireFile("two").readText())
        assertEquals(6L, progress.last())
        assertFalse(temp.root.resolve("ignore").exists())
        assertThrows(IllegalArgumentException::class.java) { store.requireFile("../ignore") }
    }

    @Test fun corruptOrIncompletePackNeverPublishesEvenOneModel() {
        listOf(archive("on", "e", "to", "w"), archive("on", "e"), archive("one", "e", "tw", "o")).forEach {
            assertThrows(IOException::class.java) { store.install(it) {} }
            assertFalse(store.ready())
            assertEquals(0, temp.root.listFiles()!!.size)
        }
    }

    @Test fun cancellationCleansStagingAndFreshReaderRejectsDamagedWeight() {
        assertThrows(InterruptedException::class.java) {
            store.install(archive("on", "e", "tw", "o")) { throw InterruptedException() }
        }
        assertFalse(store.ready())
        store.install(archive("on", "e", "tw", "o")) {}
        store.requireFile("one").writeText("bad")
        val reopened = VerifiedBundle(temp.root, files, partBytes = 2)
        assertThrows(IllegalStateException::class.java) { reopened.requireFile("one") }
        assertFalse(reopened.ready())
    }
}
