package com.kiku.app.platform.shizuku

/** A binder event; the setup controller only needs to re-read facts when one arrives. */
fun interface ShizukuBinderListener {
    fun onBinderEvent()
}

/** The platform's permission result callback, reduced to the two values the setup state needs. */
fun interface ShizukuPermissionListener {
    fun onPermissionResult(requestCode: Int, grantResult: Int)
}

/**
 * The injectable seam around Shizuku. It keeps [ShizukuSetup] free of Android and allows the permission/result
 * lifecycle to be tested without a Shizuku server or a device.
 */
interface ShizukuGateway {
    fun facts(): ShizukuFacts
    fun requestPermission(requestCode: Int)
    fun addBinderReceivedListener(listener: ShizukuBinderListener): Boolean
    fun addBinderDeadListener(listener: ShizukuBinderListener): Boolean
    fun addPermissionResultListener(listener: ShizukuPermissionListener): Boolean
    fun removeBinderReceivedListener(listener: ShizukuBinderListener): Boolean
    fun removeBinderDeadListener(listener: ShizukuBinderListener): Boolean
    fun removePermissionResultListener(listener: ShizukuPermissionListener): Boolean
}
