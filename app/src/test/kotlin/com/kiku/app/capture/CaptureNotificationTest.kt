package com.kiku.app.capture

import android.app.NotificationManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureNotificationTest {
    @Test
    fun `recording controls require both app notifications and an unblocked recording channel`() {
        assertFalse(CaptureNotification.controlsAvailable(false, NotificationManager.IMPORTANCE_LOW))
        assertFalse(CaptureNotification.controlsAvailable(true, NotificationManager.IMPORTANCE_NONE))
        assertFalse(CaptureNotification.controlsAvailable(true, null))
        assertTrue(CaptureNotification.controlsAvailable(true, NotificationManager.IMPORTANCE_LOW))
        assertTrue(CaptureNotification.controlsAvailable(true, NotificationManager.IMPORTANCE_MIN))
    }
}
