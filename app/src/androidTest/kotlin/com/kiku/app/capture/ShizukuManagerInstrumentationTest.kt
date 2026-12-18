package com.kiku.app.capture

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.platform.shizuku.ShizukuIntents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import rikka.shizuku.ShizukuProvider

/** Metadata-only checks for the official manager app id; no Shizuku grant or service start. */
@RunWith(AndroidJUnit4::class)
class ShizukuManagerInstrumentationTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun `the installed official manager is detected without a grant`() {
        assertEquals(ShizukuProvider.MANAGER_APPLICATION_ID, ShizukuIntents.MANAGER_PACKAGE)
        val packageVisible = runCatching {
            context.packageManager.getPackageInfo(ShizukuIntents.MANAGER_PACKAGE, 0)
        }.isSuccess
        if (packageVisible) {
            assertEquals(true, ShizukuIntents.isManagerInstalled(context))
            assertEquals(
                "package:${ShizukuIntents.MANAGER_PACKAGE}",
                ShizukuIntents.managerSettingsIntent(context)?.dataString
            )
        }
    }

    @Test
    fun `the manager launch intent targets the official package when visible`() {
        val launch = ShizukuIntents.managerLaunchIntent(context) ?: return
        assertEquals(ShizukuIntents.MANAGER_PACKAGE, launch.component?.packageName)
        assertTrue(launch.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }
}
