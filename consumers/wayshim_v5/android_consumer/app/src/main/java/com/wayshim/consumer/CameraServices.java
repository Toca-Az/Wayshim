package com.wayshim.consumer;

/**
 * Thin JNI shell for the camera service.
 *
 * All camera work — discovery, opening devices, capture sessions, and per-frame
 * YUV delivery into the shared-memory slots — now lives in camera_service.c using
 * the Camera2 NDK (libcamera2ndk / libmediandk).  The previous Camera2 Java
 * implementation and its per-frame JNI round-trips (nativeAwaitSlotFree /
 * nativePackFrame / nativeFrameReady) are gone.
 *
 * This class exists only to expose the lifecycle entry points so the native
 * service can be created/destroyed from {@code MainActivity}.
 */
public class CameraServices {
    static {
        System.loadLibrary("wayshim_consumer");
    }

    static native void nativeSetCameraSocketPath(String path);
    static native void nativeInitCameraService();
    static native void nativeDestroyCameraService();
}
