package com.kiku.app

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.PendingEditsFlusher
import com.kiku.app.ui.KikuApp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.now.AudioImportDialog
import com.kiku.app.ui.now.AudioImports

/**
 * The activity is a thin shell around [KikuApp]. The parent integration owns controller construction and
 * installs it through [KikuControllerHost]; the UI module deliberately has no default implementation to fake.
 *
 * `FLAG_SECURE` covers the transcript in the recents thumbnail and blocks screen capture of the meeting
 * surfaces (the reference app's hidden-from-screen-share rule, docs/features/openoats-parity.md). Debug builds
 * skip it so UI tests and development screenshots can see the screen; release builds always keep it.
 */
class MainActivity : ComponentActivity() {
    private val audioImports by viewModels<AudioImports>()

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Kiku)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (!BuildConfig.DEBUG) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        val controller = KikuControllerHost.controllerOrNull()
        if (savedInstanceState != null) {
            savedInstanceState.getString(OPEN_SESSION)?.let { controller?.openSession(it) }
        } else {
            handleIntent(intent)
        }
        setContent {
            if (controller == null) {
                KikuTheme { ControllerNotInstalled() }
            } else {
                KikuApp(controller)
                AudioImportDialog(controller, hasGrant = ::hasAudioGrant, imports = audioImports)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        if (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE ||
            (intent.action == Intent.ACTION_VIEW && intent.data?.scheme == "content")) {
            // Only the pending request owns the URI. Do not finish the activity that holds its read grant.
            setIntent(Intent())
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
                audioImports.offer(intent.audioUris())
            }
        } else {
            setIntent(intent)
            openDeepLink(intent)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(OPEN_SESSION, KikuControllerHost.controllerOrNull()?.state?.value?.document?.id)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        KikuControllerHost.controllerOrNull()?.setAppVisible(true)
    }

    override fun onStop() {
        KikuControllerHost.controllerOrNull()?.setAppVisible(false)
        (KikuControllerHost.controllerOrNull() as? PendingEditsFlusher)?.flushPendingEdits()
        super.onStop()
    }

    private fun openDeepLink(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme == "kiku" && uri.host == "session" && uri.pathSegments.size == 1) {
            KikuControllerHost.controllerOrNull()?.openSessionFromLink(uri.pathSegments.first())
        }
    }

    private companion object {
        const val OPEN_SESSION = "kiku.open-session"
    }
}

@Composable
private fun ControllerNotInstalled() {
    val colors = KikuTheme.colors
    Box(
        Modifier.fillMaxSize().background(colors.surface).padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column {
            Text(
                "Kiku is not wired to a session backend",
                color = colors.ink,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                "This build has the UI but no AppController implementation installed. The application host " +
                    "must call KikuControllerHost.install(controller) before this activity is created. Kiku " +
                    "does not substitute a demo session or a disabled recorder.",
                color = colors.inkMuted,
                fontSize = 14.sp
            )
        }
    }
}
