// Platform boundaries catch OEM-thrown runtime exceptions and map them to facts/status; Error is not caught.
@file:Suppress("TooGenericExceptionCaught", "SwallowedException")

package com.kiku.app.platform.shizuku

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import rikka.shizuku.Shizuku
import java.util.concurrent.ConcurrentHashMap

/**
 * The real Shizuku binder, wrapped so [ShizukuSetup] owns listener lifetime and cleanup. No permission is
 * granted and no server is started here: [requestPermission] only forwards the user-driven request, and the
 * manager/settings intents live in [ShizukuIntents].
 */
class AndroidShizukuGateway(private val context: Context?) : ShizukuGateway {

    private val received = ConcurrentHashMap<ShizukuBinderListener, Shizuku.OnBinderReceivedListener>()
    private val dead = ConcurrentHashMap<ShizukuBinderListener, Shizuku.OnBinderDeadListener>()
    private val results =
        ConcurrentHashMap<ShizukuPermissionListener, Shizuku.OnRequestPermissionResultListener>()

    override fun facts(): ShizukuFacts {
        val sdkInt = Build.VERSION.SDK_INT
        return try {
            if (!Shizuku.pingBinder()) {
                return ShizukuFacts(sdkInt, false, managerInstalled(), 0, false, false, 0, false)
            }
            val version = Shizuku.getVersion()
            val self = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            val remote = self &&
                Shizuku.checkRemotePermission(ShizukuCaptureSupport.CAPTURE_AUDIO_OUTPUT) ==
                PackageManager.PERMISSION_GRANTED
            val uid = if (self) Shizuku.getUid() else 0
            ShizukuFacts(
                sdkInt = sdkInt,
                binderAlive = true,
                managerInstalled = managerInstalled(),
                version = version,
                selfPermissionGranted = self,
                captureAudioPermissionGranted = remote,
                serverUid = uid,
                serverIsShell = ShizukuCaptureSupport.isShellUid(uid)
            )
        } catch (failure: Exception) {
            ShizukuFacts(
                sdkInt, false, managerInstalled(), 0, false, false, 0, false,
                failure.message ?: failure.javaClass.simpleName
            )
        }
    }

    override fun requestPermission(requestCode: Int) = Shizuku.requestPermission(requestCode)

    override fun addBinderReceivedListener(listener: ShizukuBinderListener): Boolean = try {
        val wrapped = Shizuku.OnBinderReceivedListener { listener.onBinderEvent() }
        received[listener] = wrapped
        Shizuku.addBinderReceivedListener(wrapped)
        true
    } catch (failure: Exception) {
        received.remove(listener)
        false
    }

    override fun addBinderDeadListener(listener: ShizukuBinderListener): Boolean = try {
        val wrapped = Shizuku.OnBinderDeadListener { listener.onBinderEvent() }
        dead[listener] = wrapped
        Shizuku.addBinderDeadListener(wrapped)
        true
    } catch (failure: Exception) {
        dead.remove(listener)
        false
    }

    override fun addPermissionResultListener(listener: ShizukuPermissionListener): Boolean = try {
        val wrapped = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            listener.onPermissionResult(requestCode, grantResult)
        }
        results[listener] = wrapped
        Shizuku.addRequestPermissionResultListener(wrapped)
        true
    } catch (failure: Exception) {
        results.remove(listener)
        false
    }

    override fun removeBinderReceivedListener(listener: ShizukuBinderListener): Boolean {
        val wrapped = received.remove(listener) ?: return false
        return runCatching { Shizuku.removeBinderReceivedListener(wrapped) }.getOrDefault(false)
    }

    override fun removeBinderDeadListener(listener: ShizukuBinderListener): Boolean {
        val wrapped = dead.remove(listener) ?: return false
        return runCatching { Shizuku.removeBinderDeadListener(wrapped) }.getOrDefault(false)
    }

    override fun removePermissionResultListener(listener: ShizukuPermissionListener): Boolean {
        val wrapped = results.remove(listener) ?: return false
        return runCatching { Shizuku.removeRequestPermissionResultListener(wrapped) }.getOrDefault(false)
    }

    private fun managerInstalled(): Boolean? = context?.let(ShizukuIntents::isManagerInstalled)
}
