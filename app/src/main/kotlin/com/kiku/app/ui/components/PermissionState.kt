package com.kiku.app.ui.components

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kiku.app.ui.KikuTheme

/** The platform state of one runtime permission, plus the two actions the reader can take about it. */
class PermissionState(
    val granted: Boolean,
    val request: () -> Unit,
    val openSettings: () -> Unit,
    val refresh: () -> Unit = {}
)

@Composable
fun rememberPermissionState(permission: String, onChecked: () -> Unit = {}): PermissionState {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val checked by rememberUpdatedState(onChecked)
    var granted by remember(permission) { mutableStateOf(context.isGranted(permission)) }
    fun refresh() {
        granted = context.isGranted(permission)
        checked()
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    DisposableEffect(lifecycleOwner, context, permission) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return PermissionState(
        granted = granted,
        request = { if (!granted) launcher.launch(permission) },
        openSettings = { context.openAppSettings() },
        refresh = ::refresh
    )
}

/** A runtime dialog may pause without stopping the activity, so onStart alone cannot refresh the tier rows. */
@Composable
fun rememberMicrophonePermission(onChecked: () -> Unit): PermissionState =
    rememberPermissionState(Manifest.permission.RECORD_AUDIO, onChecked)

@Composable
internal fun MicrophoneAccess(state: PermissionState) {
    if (!state.granted) {
        PermissionRow("Microphone access", "Required for every recording source.", state, required = true)
    }
}

/** POST_NOTIFICATIONS exists from API 33; below that the ongoing notification needs no runtime grant. */
@Composable
fun rememberNotificationPermission(): PermissionState {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        return PermissionState(granted = true, request = {}, openSettings = {})
    }
    return rememberPermissionState(Manifest.permission.POST_NOTIFICATIONS)
}

@Composable
fun PermissionRow(
    title: String,
    why: String,
    state: PermissionState,
    required: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = KikuTheme.colors
    QuietSurface(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, color = colors.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(why, color = colors.inkMuted, fontSize = 12.sp)
                Text(
                    if (state.granted) "Granted" else if (required) "Required to record" else "Optional",
                    color = if (state.granted) colors.success else colors.warn,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Spacer(Modifier.width(8.dp))
            if (!state.granted) {
                QuietPrimaryButton("Allow", state.request)
            } else {
                QuietChip("Granted", tone = ChipTone.SUCCESS)
            }
        }
        if (!state.granted) {
            Spacer(Modifier.height(4.dp))
            QuietTextAction("Open app settings", state.openSettings)
        }
    }
}

internal fun Context.isGranted(permission: String): Boolean =
    checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

internal fun Context.openAppSettings() {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", packageName, null)
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    startActivity(intent)
}

/** True when the activity is gone before a projection result arrives; kept here so callers do not need it. */
internal fun Int.isProjectionGranted(): Boolean = this == Activity.RESULT_OK
