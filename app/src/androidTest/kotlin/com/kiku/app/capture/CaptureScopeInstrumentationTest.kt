package com.kiku.app.capture

import android.Manifest
import android.content.Intent
import android.os.Process
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.platform.shizuku.ShizukuIntents
import com.kiku.core.CaptureAppIdentity
import com.kiku.core.ResolvedCaptureScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Device-side checks for the real PackageManager seams; no projection, microphone, or Shizuku grant is started. */
@RunWith(AndroidJUnit4::class)
class CaptureScopeInstrumentationTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun `the launcher catalog returns visible packages with stable positive uids`() {
        val apps = CaptureAppCatalog.available(context)
        assertTrue("no launcher apps were visible; the MAIN/LAUNCHER query is missing", apps.isNotEmpty())
        assertTrue("a catalog entry had no uid", apps.all { it.uid > 0 })
        assertEquals(apps.size, apps.distinctBy { it.packageName }.size)
        assertTrue("Kiku listed itself as a capture target", apps.none { it.packageName == context.packageName })
    }

    @Test
    fun `the package lookup resolves Kiku and rejects an absent package`() {
        val lookup = AndroidAppUidLookup(context)
        assertEquals(Process.myUid(), lookup.uidOf(context.packageName))
        assertNull(lookup.uidOf("com.example.kiku.definitely.not.installed"))
    }

    @Test
    fun `an invalid selected scope is rejected before the projection grant is consumed`() {
        val automation = instrumentation.uiAutomation
        val granted = runCatching {
            automation.grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
        }.isSuccess
        if (!granted) {
            automation.executeShellCommand(
                "pm grant ${context.packageName} ${Manifest.permission.RECORD_AUDIO}"
            ).close()
        }
        val grant = ProjectionGrant(1, Intent())
        val source = PlaybackSource(
            context = context,
            grant = grant,
            scope = ResolvedCaptureScope.SelectedApps(
                listOf(CaptureAppIdentity("com.example.kiku.not.installed", 99_999))
            ),
            uidLookup = AppUidLookup { null }
        )
        val failure = runCatching { source.open() }.exceptionOrNull() as? CaptureSourceException
        assertEquals(CaptureErrorCode.CAPTURE_SCOPE_UNAVAILABLE, failure?.code)
        assertFalse("an invalid scope consumed the single-use grant", grant.isConsumed)
        source.close()
    }

    @Test
    fun `shizuku setup intents are explicit factories that launch nothing`() {
        val settings = ShizukuIntents.appSettingsIntent(context)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, settings.action)
        assertEquals("package:${context.packageName}", settings.dataString)
        assertTrue(settings.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        ShizukuIntents.managerLaunchIntent(context)?.let { manager ->
            assertEquals(ShizukuIntents.MANAGER_PACKAGE, manager.component?.packageName)
        }
    }
}
