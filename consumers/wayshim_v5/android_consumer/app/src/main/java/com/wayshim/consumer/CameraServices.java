package com.wayshim.consumer;

import android.content.Context;
import java.io.File;

/**
 * Thin JNI shell and process-wide lifecycle owner for the NDK camera service.
 */
public class CameraServices {
    static {
        System.loadLibrary("wayshim_consumer");
    }

    private static final Object LOCK = new Object();
    private static boolean sInitialized = false;

    static native void nativeSetCameraSocketPath(String path);
    static native void nativeInitCameraService();
    static native void nativeDestroyCameraService();

    static String computePrimaryCameraSocket(Context ctx, String waylandSocketPath) {
        String wl = (waylandSocketPath != null && !waylandSocketPath.trim().isEmpty())
                ? waylandSocketPath.trim()
                : new File(ctx.getCacheDir(), "wayland-0").getAbsolutePath();
        int slash = wl.lastIndexOf('/');
        String base = slash >= 0 ? wl.substring(slash + 1) : wl;
        if (base.startsWith("wayland-") && !"wayland-0".equals(base) && base.length() > 8) {
            return null;
        }
        String dir = slash > 0 ? wl.substring(0, slash) : "/data/local/tmp";
        return dir + "/wayshim-camera.sock";
    }

    static void syncEnabled(Context ctx, boolean enabled, String waylandSocketPath) {
        synchronized (LOCK) {
            if (!enabled) {
                if (sInitialized) {
                    nativeDestroyCameraService();
                    sInitialized = false;
                }
                return;
            }
            String camSock = computePrimaryCameraSocket(ctx, waylandSocketPath);
            if (camSock != null) {
                nativeSetCameraSocketPath(camSock);
            }
            if (!sInitialized) {
                nativeInitCameraService();
                sInitialized = true;
            }
        }
    }

    static void shutdown() {
        synchronized (LOCK) {
            if (sInitialized) {
                nativeDestroyCameraService();
                sInitialized = false;
            }
        }
    }
}
