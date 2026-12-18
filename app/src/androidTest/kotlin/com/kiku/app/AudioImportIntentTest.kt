package com.kiku.app

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioImportIntentTest {
    private val recording = Uri.parse("content://recorder.test/recordings/1")

    @Test fun acceptsOneGrantedRecorderStreamFromEitherShareRepresentation() {
        assertEquals(listOf(recording), share().audioUris())
        assertEquals(listOf(recording), share().apply { clipData = clip(recording) }.audioUris())
        val clipOnly = share().apply { removeExtra(Intent.EXTRA_STREAM); clipData = clip(recording) }
        assertEquals(listOf(recording), clipOnly.audioUris())
        val open = Intent(Intent.ACTION_VIEW).setDataAndType(recording, "audio/3gpp")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(listOf(recording), open.audioUris())
    }

    @Test fun rejectsPathsNetworkUrlsNonAudioMissingGrantsAndHistoryReplay() {
        for (path in listOf("file:///recording.m4a", "https://example.org/song", "content:///recording")) {
            assertNull(share(Uri.parse(path)).audioUris())
        }
        assertNull(share().setType("text/plain").audioUris())
        assertNull(share().setFlags(0).audioUris())
        assertNull(share().addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY).audioUris())
        assertNull(share().setAction(Intent.ACTION_SEND_MULTIPLE).audioUris())
        assertNull(share().putExtra(Intent.EXTRA_STREAM, "not a URI").audioUris())
    }

    @Test fun neverChoosesOneOfSeveralFilesOrConflictingStreams() {
        val other = Uri.parse("content://recorder.test/recordings/2")
        assertNull(share().apply { clipData = clip(other) }.audioUris())
        val several = clip(recording).apply { addItem(ClipData.Item(other)) }
        assertNull(share().apply { clipData = several }.audioUris())
    }

    @Test fun multipleStreamsKeepSelectionOrderWithoutRepeatingMirroredClipData() {
        val batch = (1..20).map { Uri.parse("content://recorder.test/recordings/$it") }
        val clips = clip(batch.first()).apply { batch.drop(1).forEach { addItem(ClipData.Item(it)) } }
        assertEquals(batch, multiple(batch).audioUris())
        val mirrored = multiple(batch).apply { clipData = clips }
        assertEquals(batch, mirrored.audioUris())
        mirrored.removeExtra(Intent.EXTRA_STREAM)
        assertEquals(batch, mirrored.audioUris())
        assertNull(multiple(batch.reversed()).apply { clipData = clips }.audioUris())
    }

    @Test fun oneUnsafeOrExcessItemRejectsTheWholeShare() {
        val many = (1..21).map { Uri.parse("content://recorder.test/recordings/$it") }
        assertNull(multiple(many).audioUris())
        assertNull(multiple(emptyList()).audioUris())
        assertNull(multiple(listOf(recording, recording)).audioUris())
        assertNull(multiple(listOf(recording, Uri.parse("file:///private"))).audioUris())
        assertNull(multiple(many.take(2)).setFlags(0).audioUris())
        assertNull(multiple(many.take(2)).setType("video/mp4").audioUris())
    }

    private fun multiple(uris: List<Uri>) = Intent(Intent.ACTION_SEND_MULTIPLE).setType("audio/*")
        .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    private fun share(uri: Uri = recording) = Intent(Intent.ACTION_SEND).setType("audio/mp4")
        .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    private fun clip(uri: Uri) = ClipData.newRawUri("Recording", uri)
}
