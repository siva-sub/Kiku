package com.kiku.app.files

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ExportDocumentTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val documents = DocumentAccess(context)
    private val bytes = byteArrayOf(42, -1, 127, 8)

    @Test
    fun fileProviderSharesOneReadOnlyStreamWithTheRightMimeAndNoTextOrTitle() {
        val formats = mapOf(ExportFormat.TEXT to "text/plain", ExportFormat.MARKDOWN to "text/markdown",
            ExportFormat.MEETING to "text/markdown", ExportFormat.SRT to "application/x-subrip",
            ExportFormat.M4A to "audio/mp4", ExportFormat.WAV to "audio/wav")
        formats.forEach { (format, mime) ->
            val staged = ShareCache(context.cacheDir).stage(format) { it.write(bytes) }
            try {
                val intent = documents.shareIntent(staged, format)
                assertEquals(Intent.ACTION_SEND, intent.action)
                assertEquals(mime, intent.type)
                assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
                assertFalse(intent.hasExtra(Intent.EXTRA_TEXT))
                assertFalse(intent.hasExtra(Intent.EXTRA_SUBJECT))
                val uri = requireNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
                assertEquals("content", uri.scheme)
                assertEquals("${context.packageName}.files", uri.authority)
                assertEquals(uri, intent.clipData?.getItemAt(0)?.uri)
                assertArrayEquals(bytes, context.contentResolver.openInputStream(uri)?.use { it.readBytes() })
                val name = arrayOf(OpenableColumns.DISPLAY_NAME)
                val cursor = requireNotNull(context.contentResolver.query(uri, name, null, null, null))
                cursor.use { check(it.moveToFirst()); assertEquals(format.fileName, it.getString(0)) }
            } finally {
                staged.delete()
            }
        }
    }

    @Test
    fun saveAsStreamsOnlySelectedBytesIntoAContentUri() = runBlocking {
        val directory = File(context.cacheDir, "exports").apply { mkdirs() }
        val target = File.createTempFile("save-test-", ".m4a", directory)
        try {
            target.writeText("previous content")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", target)
            documents.saveAs(uri) { it.write(bytes) }
            assertArrayEquals(bytes, target.readBytes())
        } finally {
            target.delete()
        }
    }
}
