// Platform boundaries catch OEM-thrown runtime exceptions and map them to a named status; Error is not caught.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.platform.shizuku

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import rikka.shizuku.Shizuku

/** The next reader action for a setup state; the controller decides when to launch the corresponding intent. */
enum class ShizukuSetupAction {
    NONE,
    INSTALL_MANAGER,
    OPEN_MANAGER,
    UPDATE_MANAGER,
    GRANT_ACCESS,
    FIX_SERVER_PERMISSION
}

/** Why a Privileged tier cannot be offered; distinct from the sentence shown to the reader. */
enum class ShizukuUnavailableReason {
    NOT_CHECKED,
    UNSUPPORTED_ANDROID,
    MANAGER_MISSING,
    SERVER_NOT_RUNNING,
    SERVER_TOO_OLD,
    SERVER_PERMISSION_MISSING,
    SERVER_NOT_SHELL,
    CHECK_FAILED
}

/**
 * Whether the Privileged tier can honestly be offered on this device (ADR-0003, ADR-0030).
 *
 * Every check is a fact, not an optimistic guess: Android 14+, Shizuku running, this app granted, the server
 * holding `CAPTURE_AUDIO_OUTPUT`, and the server running with a supported shell/root UID. Anything else returns a
 * reason and a next action — the UI must show that reason rather than silently downgrade to the microphone tier.
 *
 * [Ready] deliberately says telephony downlink only. VoIP playback needs hidden `AudioPolicy` APIs and uplink
 * capture is not implemented; neither is advertised.
 */
sealed interface ShizukuStatus {
    data class Ready(
        val shizukuVersion: Int,
        val shellUid: Int,
        /** Telephony downlink is captured by a shell-UID AudioRecord. */
        val capturesTelephonyDownlink: Boolean = true,
        /** VoIP playback capture needs hidden AudioPolicy APIs; not implemented, never advertised. */
        val capturesVoipPlayback: Boolean = false,
        /** Telephony uplink is not captured; the microphone is the only Me stream. */
        val capturesUplink: Boolean = false
    ) : ShizukuStatus {
        /** Compatibility alias for the older name; same fact as [capturesTelephonyDownlink]. */
        val capturesDownlink: Boolean get() = capturesTelephonyDownlink

        val capturesBothSidesOfCalls: Boolean get() = false
    }

    data class PermissionRequired(
        val reason: String,
        val action: ShizukuSetupAction = ShizukuSetupAction.GRANT_ACCESS,
        val requestable: Boolean = true
    ) : ShizukuStatus

    data class Unavailable(
        val reason: String,
        val action: ShizukuSetupAction = ShizukuSetupAction.NONE,
        val detail: ShizukuUnavailableReason = ShizukuUnavailableReason.CHECK_FAILED
    ) : ShizukuStatus
}

/** Everything [ShizukuStatusEvaluator] needs; collected by the Android gateway or supplied by a test fake. */
data class ShizukuFacts(
    val sdkInt: Int,
    val binderAlive: Boolean,
    val managerInstalled: Boolean?,
    val version: Int,
    val selfPermissionGranted: Boolean,
    val captureAudioPermissionGranted: Boolean,
    val serverUid: Int,
    /** True for the shell UID or the legacy root UID; a non-shell, non-root server is rejected. */
    val serverIsShell: Boolean,
    val failure: String? = null
)

/** Pure mapping from platform facts to the setup state; the ordering matches the reader's next action. */
object ShizukuStatusEvaluator {

    const val MIN_SHIZUKU_VERSION = 11

    @Suppress("ReturnCount")
    fun evaluate(facts: ShizukuFacts): ShizukuStatus {
        if (facts.sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return ShizukuStatus.Unavailable(
                "Privileged capture needs Android 14 or newer (ADR-0003)",
                ShizukuSetupAction.NONE,
                ShizukuUnavailableReason.UNSUPPORTED_ANDROID
            )
        }
        if (facts.failure != null) {
            return ShizukuStatus.Unavailable(
                "Shizuku check failed: ${facts.failure}",
                ShizukuSetupAction.NONE,
                ShizukuUnavailableReason.CHECK_FAILED
            )
        }
        if (!facts.binderAlive) {
            return if (facts.managerInstalled == false) {
                ShizukuStatus.Unavailable(
                    "Shizuku is not installed",
                    ShizukuSetupAction.INSTALL_MANAGER,
                    ShizukuUnavailableReason.MANAGER_MISSING
                )
            } else {
                ShizukuStatus.Unavailable(
                    "Shizuku is not running",
                    ShizukuSetupAction.OPEN_MANAGER,
                    ShizukuUnavailableReason.SERVER_NOT_RUNNING
                )
            }
        }
        if (facts.version < MIN_SHIZUKU_VERSION) {
            return ShizukuStatus.Unavailable(
                "Shizuku ${facts.version} is older than $MIN_SHIZUKU_VERSION",
                ShizukuSetupAction.UPDATE_MANAGER,
                ShizukuUnavailableReason.SERVER_TOO_OLD
            )
        }
        if (!facts.selfPermissionGranted) {
            return ShizukuStatus.PermissionRequired("Kiku has not been granted Shizuku access")
        }
        if (!facts.captureAudioPermissionGranted) {
            return ShizukuStatus.Unavailable(
                "the shell server does not hold CAPTURE_AUDIO_OUTPUT",
                ShizukuSetupAction.FIX_SERVER_PERMISSION,
                ShizukuUnavailableReason.SERVER_PERMISSION_MISSING
            )
        }
        if (!facts.serverIsShell) {
            return ShizukuStatus.Unavailable(
                "the Shizuku server is uid ${facts.serverUid}, not the shell",
                ShizukuSetupAction.NONE,
                ShizukuUnavailableReason.SERVER_NOT_SHELL
            )
        }
        return ShizukuStatus.Ready(shizukuVersion = facts.version, shellUid = facts.serverUid)
    }
}

object ShizukuCaptureSupport {

    const val MIN_SHIZUKU_VERSION = ShizukuStatusEvaluator.MIN_SHIZUKU_VERSION
    const val CAPTURE_AUDIO_OUTPUT = Manifest.permission.CAPTURE_AUDIO_OUTPUT

    fun status(): ShizukuStatus = try {
        ShizukuStatusEvaluator.evaluate(readFacts())
    } catch (failure: Exception) {
        ShizukuStatus.Unavailable(
            "Shizuku check failed: ${failure.message ?: failure.javaClass.simpleName}",
            ShizukuSetupAction.NONE,
            ShizukuUnavailableReason.CHECK_FAILED
        )
    }

    /** The listener-owning setup controller the parent wires to the Privileged setup surface. */
    fun setup(context: Context): ShizukuSetup = ShizukuSetup(AndroidShizukuGateway(context))

    /** Legacy one-shot request; new code uses [ShizukuSetup.requestAccess] so the result is observed. */
    fun requestPermission(requestCode: Int) {
        runCatching {
            if (status() is ShizukuStatus.PermissionRequired) Shizuku.requestPermission(requestCode)
        }
    }

    fun userServiceArgs(context: Context): Shizuku.UserServiceArgs {
        val component = android.content.ComponentName(context.packageName, RemoteAudioCaptureService::class.java.name)
        val versionCode = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()
        }.getOrDefault(1)
        return Shizuku.UserServiceArgs(component)
            .daemon(false)
            .processNameSuffix("KikuCaptureShell")
            .version(versionCode)
            .debuggable(false)
    }

    /**
     * Shell is the tested server identity; legacy root is accepted because the binder UID is what matters.
     * A non-shell, non-root server is rejected rather than described as a shell.
     */
    fun isShellUid(uid: Int): Boolean = uid == Process.SHELL_UID || uid == Process.ROOT_UID

    private fun readFacts(): ShizukuFacts {
        val sdkInt = Build.VERSION.SDK_INT
        if (!Shizuku.pingBinder()) {
            return ShizukuFacts(sdkInt, false, null, 0, false, false, 0, false)
        }
        val version = Shizuku.getVersion()
        val self = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        val remote = self &&
            Shizuku.checkRemotePermission(CAPTURE_AUDIO_OUTPUT) == PackageManager.PERMISSION_GRANTED
        val uid = if (self) Shizuku.getUid() else 0
        return ShizukuFacts(sdkInt, true, null, version, self, remote, uid, isShellUid(uid))
    }
}
