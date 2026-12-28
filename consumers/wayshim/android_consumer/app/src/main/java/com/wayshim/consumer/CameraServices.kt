package com.wayshim.consumer

import android.content.Context
import java.io.File

/**
 * Thin JNI shell and process-wide lifecycle owner for the NDK camera service.
 */
object CameraServices {
    init {
        System.loadLibrary("wayshim_consumer")
    }

    private val LOCK = Any()
    private var sInitialized = false

    @JvmStatic external fun nativeSetCameraSocketPath(path: String?)
    @JvmStatic external fun nativeInitCameraService()
    @JvmStatic external fun nativeDestroyCameraService()

    @JvmStatic
    fun computePrimaryCameraSocket(ctx: Context, waylandSocketPath: String?): String? {
        val trimmed = waylandSocketPath?.trim().orEmpty()
        val wl = trimmed.ifEmpty { File(ctx.cacheDir, "wayland-0").absolutePath }
        val slash = wl.lastIndexOf('/')
        val base = if (slash >= 0) wl.substring(slash + 1) else wl
        if (base.startsWith("wayland-") && base != "wayland-0" && base.length > 8) {
            return null
        }
        val dir = if (slash > 0) wl.substring(0, slash) else "/data/local/tmp"
        return "$dir/wayshim-camera.sock"
    }

    @JvmStatic
    fun syncEnabled(ctx: Context, enabled: Boolean, waylandSocketPath: String?) {
        synchronized(LOCK) {
            if (!enabled) {
                if (sInitialized) {
                    nativeDestroyCameraService()
                    sInitialized = false
                }
                return
            }
            computePrimaryCameraSocket(ctx, waylandSocketPath)?.let { nativeSetCameraSocketPath(it) }
            if (!sInitialized) {
                nativeInitCameraService()
                sInitialized = true
            }
        }
    }

    @JvmStatic
    fun shutdown() {
        synchronized(LOCK) {
            if (sInitialized) {
                nativeDestroyCameraService()
                sInitialized = false
            }
        }
    }
}
