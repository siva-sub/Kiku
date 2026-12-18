package com.kiku.app.files

import android.app.Notification
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.controller.AppSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImportProgressServiceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun everyConfirmedBatchHandsTheServiceOnlyTemporaryReadGrants() {
        val requests = mutableListOf<Intent>()
        val caller = object : ContextWrapper(context) {
            override fun startForegroundService(service: Intent): ComponentName? {
                requests.add(service)
                return service.component
            }
        }
        val uris = (1..3).map { Uri.parse("content://recorder.test/$it") }
        val batches = listOf(uris.take(2), uris.drop(2))
        batches.forEach { ImportProgressService.start(caller, it) }
        assertEquals(batches.size, requests.size)
        requests.zip(batches).forEach { (request, expected) ->
            assertEquals(ComponentName(context, ImportProgressService::class.java), request.component)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, request.flags)
            val clip = requireNotNull(request.clipData)
            assertEquals(expected, List(clip.itemCount) { clip.getItemAt(it).uri })
        }
    }

    @Test fun notificationCarriesOnlyProgressAndStopActionsCannotRetargetANewerBatch() {
        val snapshot = AppSnapshot(importingAudio = true, importPosition = 1, importRemaining = 1,
            importBatchId = "first", status = "Opening personal.m4a", provisional = "private", finalProgress = 0.25)
        val first = ImportProgress.from(snapshot).notification(context)
        val next = ImportProgress.from(snapshot.copy(importBatchId = "next")).notification(context)
        assertTrue(first.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals("Processing audio", first.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals("File 1 of 2 · 25%", first.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertEquals(25, first.extras.getInt(Notification.EXTRA_PROGRESS))
        val action = first.actions.single()
        assertEquals("Stop queue", action.title)
        assertTrue(action.actionIntent.isImmutable)
        assertNotEquals(action.actionIntent, next.actions.single().actionIntent)
    }
}
