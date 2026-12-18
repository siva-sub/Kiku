package com.kiku.app.platform.shizuku

import android.os.Process
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import rikka.shizuku.ShizukuProvider

class ShizukuIntentsTest {

    @Test
    fun `the manager package is the pinned provider's official application id`() {
        assertEquals(ShizukuProvider.MANAGER_APPLICATION_ID, ShizukuIntents.MANAGER_PACKAGE)
        assertEquals("moe.shizuku.privileged.api", ShizukuIntents.MANAGER_PACKAGE)
    }

    @Test
    fun `the permission namespace is not used as the manager application id`() {
        assertEquals("moe.shizuku.manager", ShizukuIntents.MANAGER_PERMISSION_NAMESPACE)
        assertNotEquals(ShizukuIntents.MANAGER_PERMISSION_NAMESPACE, ShizukuIntents.MANAGER_PACKAGE)
    }

    @Test
    fun `shell and legacy root uids are accepted and an ordinary app uid is not`() {
        assertTrue(ShizukuCaptureSupport.isShellUid(Process.SHELL_UID))
        assertTrue(ShizukuCaptureSupport.isShellUid(Process.ROOT_UID))
        assertFalse(ShizukuCaptureSupport.isShellUid(10_234))
    }
}
