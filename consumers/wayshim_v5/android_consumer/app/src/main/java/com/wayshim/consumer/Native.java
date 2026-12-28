package com.wayshim.consumer;

import android.content.Context;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceControl;

/**
 * Binder client for the display consumer running in {@link WayshimRootHost}, plus
 * package-private JNI entry points invoked directly by {@link WayshimRootHost}.
 */
public final class Native {
    private static final String TAG = "WayshimNative";
    private static volatile Context appContext;

    public interface ActivityCallbacks {
        void onFallback();
        void onDisplayError(int error);
        void nativeSetConsumerVar(int var, int value);
    }

    public interface ClipboardCallbacks {
        void nativeClipListening(boolean enable);
        void nativeSetClipboardUtf8(byte[] utf8);
    }

    public interface PipelineCallbacks {
        void onHudTouch(int action, int pointerId, float x, float y,
                        int timeMsec, long layoutVersion,
                        int pointerSeq, long streamGeneration);
        void onHudCancelAll(long cancelGeneration);
        void onLocalShortcut(int keycode);
        default void onNativeInputState(int state, long targetId,
                                        long surfaceEpoch, long layoutVersion) {}
    }

    private interface ParcelWriter {
        void write(Parcel p);
    }

    private static final java.util.concurrent.atomic.AtomicLong nextTransferId =
            new java.util.concurrent.atomic.AtomicLong(1L);

    private final Object stateLock = new Object();
    private final long hostGeneration;
    private IBinder hostBinder;
    private long sessionId;

    static void initHostContext(Context context) {
        initHostContext(context, null);
    }

    static void initHostContext(Context context, Runnable onHostReady) {
        Context app = context != null ? context.getApplicationContext() : null;
        appContext = app;
        if (app != null) {
            WayshimHostClient.prewarmAsync(app, onHostReady);
        } else if (onHostReady != null) {
            onHostReady.run();
        }
    }

    public Native() {
        WayshimHostClient.HostConnection conn = appContext != null
                ? WayshimHostClient.getOrStartConnection(appContext)
                : null;
        long id = conn != null ? remoteCreate(conn.binder) : 0L;
        if (conn == null || id <= 0L) {
            Log.e(TAG, "WayshimRootHost unavailable; creating inert Native handle");
            this.hostBinder = null;
            this.hostGeneration = 0L;
            this.sessionId = 0L;
        } else {
            this.hostBinder = conn.binder;
            this.hostGeneration = conn.generation;
            this.sessionId = id;
        }
    }

    private long snapshotSessionId() {
        synchronized (stateLock) {
            return (hostBinder != null && sessionId != 0) ? sessionId : 0;
        }
    }

    private void clearIfMatches(IBinder expectedBinder, long expectedId) {
        boolean cleared = false;
        synchronized (stateLock) {
            if (hostBinder == expectedBinder && sessionId == expectedId && expectedId != 0) {
                hostBinder = null;
                sessionId = 0;
                cleared = true;
            }
        }
        if (cleared) {
            WayshimHostClient.removeTargets(hostGeneration, expectedId);
        }
    }

    private static long remoteCreate(IBinder binder) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(WayshimHostBridge.HOST_DESCRIPTOR);
            binder.transact(WayshimHostBridge.TX_CREATE, data, reply, 0);
            reply.readException();
            return reply.readLong();
        } catch (RemoteException e) {
            Log.w(TAG, "remoteCreate failed", e);
            return 0;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private boolean transactVoid(int code, boolean oneway, ParcelWriter writer) {
        final IBinder binder;
        final long id;
        synchronized (stateLock) {
            binder = hostBinder;
            id = sessionId;
        }
        if (binder == null || id == 0) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = oneway ? null : Parcel.obtain();
        try {
            data.writeInterfaceToken(WayshimHostBridge.HOST_DESCRIPTOR);
            data.writeLong(id);
            if (writer != null) writer.write(data);
            binder.transact(code, data, reply, oneway ? IBinder.FLAG_ONEWAY : 0);
            if (reply != null) reply.readException();
            return true;
        } catch (android.os.DeadObjectException e) {
            Log.w(TAG, "Remote host dead during code=" + code, e);
            clearIfMatches(binder, id);
            return false;
        } catch (RemoteException e) {
            Log.w(TAG, "Remote call failed code=" + code, e);
            return false;
        } finally {
            data.recycle();
            if (reply != null) reply.recycle();
        }
    }

    private int transactInt(int code, int fallback) {
        final IBinder binder;
        final long id;
        synchronized (stateLock) {
            binder = hostBinder;
            id = sessionId;
        }
        if (binder == null || id == 0) return fallback;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(WayshimHostBridge.HOST_DESCRIPTOR);
            data.writeLong(id);
            binder.transact(code, data, reply, 0);
            reply.readException();
            return reply.readInt();
        } catch (android.os.DeadObjectException e) {
            Log.w(TAG, "Remote host dead during int code=" + code, e);
            clearIfMatches(binder, id);
            return fallback;
        } catch (RemoteException e) {
            Log.w(TAG, "Remote int call failed code=" + code, e);
            return fallback;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public void destroy() {
        final IBinder binder;
        final long id;
        synchronized (stateLock) {
            binder = hostBinder;
            id = sessionId;
            hostBinder = null;
            sessionId = 0;
        }
        if (id != 0) {
            if (binder != null && binder.isBinderAlive()) {
                Parcel data = Parcel.obtain();
                Parcel reply = Parcel.obtain();
                try {
                    data.writeInterfaceToken(WayshimHostBridge.HOST_DESCRIPTOR);
                    data.writeLong(id);
                    binder.transact(WayshimHostBridge.TX_DESTROY, data, reply, 0);
                    reply.readException();
                } catch (RemoteException ignored) {
                } finally {
                    data.recycle();
                    reply.recycle();
                }
            }
            WayshimHostClient.removeTargets(hostGeneration, id);
        }
    }

    public void configure(String socketPath, boolean useRoot, String helperPath, String bridgePath,
                          boolean topAppEnable, String topAppPath, String topAppStops,
                          boolean hdrEnabled, boolean hdr10Supported) {
        transactVoid(WayshimHostBridge.TX_CONFIGURE, false, p -> {
            p.writeString(socketPath);
            p.writeInt(useRoot ? 1 : 0);
            p.writeString(helperPath);
            p.writeString(bridgePath);
            p.writeInt(topAppEnable ? 1 : 0);
            p.writeString(topAppPath);
            p.writeString(topAppStops);
            p.writeInt(hdrEnabled ? 1 : 0);
            p.writeInt(hdr10Supported ? 1 : 0);
        });
    }

    public void start(Surface surface, SurfaceControl surfaceControl,
                      Object clipboardTarget, Object activityTarget) {
        long id = snapshotSessionId();
        if (id == 0) return;
        WayshimHostClient.CallbackTargets targets = WayshimHostClient.getTargets(hostGeneration, id);
        targets.clipboardTarget = clipboardTarget instanceof ClipboardCallbacks
                ? (ClipboardCallbacks) clipboardTarget : null;
        targets.activityTarget = activityTarget instanceof ActivityCallbacks
                ? (ActivityCallbacks) activityTarget : null;
        transactVoid(WayshimHostBridge.TX_START, false, p -> {
            WayshimHostBridge.writeSurface(p, surface);
            WayshimHostBridge.writeSurfaceControl(p, surfaceControl);
            p.writeInt(targets.clipboardTarget != null ? 1 : 0);
            p.writeInt(targets.activityTarget != null ? 1 : 0);
        });
    }

    public void stop() { transactVoid(WayshimHostBridge.TX_STOP, false, null); }
    public void detachSurface() { transactVoid(WayshimHostBridge.TX_DETACH_SURFACE, false, null); }

    public void setActivityTarget(Object activityTarget) {
        long id = snapshotSessionId();
        if (id == 0) return;
        ActivityCallbacks cb = activityTarget instanceof ActivityCallbacks
                ? (ActivityCallbacks) activityTarget : null;
        WayshimHostClient.getTargets(hostGeneration, id).activityTarget = cb;
        transactVoid(WayshimHostBridge.TX_HAS_ACTIVITY_TARGET, false, p -> p.writeInt(cb != null ? 1 : 0));
    }

    public void setStateTarget(Runnable stateTarget) {
        long id = snapshotSessionId();
        if (id == 0) return;
        WayshimHostClient.getTargets(hostGeneration, id).stateTarget = stateTarget;
    }

    public void setPipelineTarget(PipelineCallbacks pipelineTarget) {
        long id = snapshotSessionId();
        if (id == 0) return;
        WayshimHostClient.getTargets(hostGeneration, id).pipelineTarget = pipelineTarget;
    }

    public boolean setInputTarget(boolean bind) {
        return transactVoid(WayshimHostBridge.TX_SET_INPUT_TARGET, false,
                p -> p.writeInt(bind ? 1 : 0));
    }

    public void syncHudLayout(int rotation, float physW, float physH,
                              float vpX, float vpY, float vpW, float vpH,
                              float coreW, float coreH, boolean autoStretch,
                              long layoutVersion, float[] hudRectsFlat) {
        transactVoid(WayshimHostBridge.TX_SYNC_HUD_LAYOUT, true, p -> {
            p.writeInt(rotation);
            p.writeFloat(physW);
            p.writeFloat(physH);
            p.writeFloat(vpX);
            p.writeFloat(vpY);
            p.writeFloat(vpW);
            p.writeFloat(vpH);
            p.writeFloat(coreW);
            p.writeFloat(coreH);
            p.writeInt(autoStretch ? 1 : 0);
            p.writeLong(layoutVersion);
            p.writeFloatArray(hudRectsFlat);
        });
    }

    public void updateInputPrefs(boolean emaEnabled, float emaAlpha, int[] shortcutKeycodes) {
        transactVoid(WayshimHostBridge.TX_UPDATE_INPUT_PREFS, true, p -> {
            p.writeInt(emaEnabled ? 1 : 0);
            p.writeFloat(emaAlpha);
            p.writeIntArray(shortcutKeycodes);
        });
    }

    public boolean startNativeInputPipeline(boolean grabTouch, boolean grabPointer,
                                            boolean grabKeyboard,
                                            boolean emaEnabled, float emaAlpha) {
        return transactVoid(WayshimHostBridge.TX_PIPELINE_START, false, p -> {
            p.writeInt(grabTouch ? 1 : 0);
            p.writeInt(grabPointer ? 1 : 0);
            p.writeInt(grabKeyboard ? 1 : 0);
            p.writeInt(emaEnabled ? 1 : 0);
            p.writeFloat(emaAlpha);
        });
    }

    public void stopNativeInputPipeline() {
        transactVoid(WayshimHostBridge.TX_PIPELINE_STOP, false, null);
    }

    public void disconnectClient() { transactVoid(WayshimHostBridge.TX_DISCONNECT_CLIENT, false, null); }
    public int getClientPid() { return transactInt(WayshimHostBridge.TX_GET_CLIENT_PID, 0); }
    public void setFocused(boolean focused) { transactVoid(WayshimHostBridge.TX_SET_FOCUSED, false, p -> p.writeInt(focused ? 1 : 0)); }
    public void resetInputState() { transactVoid(WayshimHostBridge.TX_RESET_INPUT_STATE, false, null); }
    public void setCustomResolution(int width, int height) { transactVoid(WayshimHostBridge.TX_SET_CUSTOM_RES, false, p -> { p.writeInt(width); p.writeInt(height); }); }
    public void setDisplayScale(int scale120) { transactVoid(WayshimHostBridge.TX_SET_DISPLAY_SCALE, false, p -> p.writeInt(scale120)); }
    public void setScreenSize(int width, int height) { transactVoid(WayshimHostBridge.TX_SET_SCREEN_SIZE, false, p -> { p.writeInt(width); p.writeInt(height); }); }
    public void sendTouch(int action, float x, float y, int pointerId) { transactVoid(WayshimHostBridge.TX_SEND_TOUCH, true, p -> { p.writeInt(action); p.writeFloat(x); p.writeFloat(y); p.writeInt(pointerId); }); }
    public void sendTouchFrame() { transactVoid(WayshimHostBridge.TX_SEND_TOUCH_FRAME, true, null); }

    public void sendTouchBatch(int[] actions, float[] xs, float[] ys, int[] pointerIds,
                               int count, boolean withFrame) {
        int safeCount = (actions == null || xs == null || ys == null || pointerIds == null)
                ? 0
                : Math.min(count, Math.min(actions.length,
                        Math.min(xs.length, Math.min(ys.length, pointerIds.length))));
        if (safeCount <= 0) {
            if (withFrame) sendTouchFrame();
            return;
        }
        WayshimHostBridge.forEachTouchBatchChunk(safeCount, withFrame, (offset, chunkLen, chunkWithFrame) ->
                transactVoid(WayshimHostBridge.TX_SEND_TOUCH_BATCH, true, p -> {
                    p.writeInt(chunkLen);
                    p.writeInt(chunkWithFrame ? 1 : 0);
                    for (int i = 0; i < chunkLen; i++) {
                        int idx = offset + i;
                        p.writeInt(actions[idx]);
                        p.writeFloat(xs[idx]);
                        p.writeFloat(ys[idx]);
                        p.writeInt(pointerIds[idx]);
                    }
                }));
    }

    public void sendKey(int action, int keycode) { transactVoid(WayshimHostBridge.TX_SEND_KEY, true, p -> { p.writeInt(action); p.writeInt(keycode); }); }
    public void sendMouseMotion(float x, float y, float dx, float dy) { transactVoid(WayshimHostBridge.TX_SEND_MOUSE_MOTION, true, p -> { p.writeFloat(x); p.writeFloat(y); p.writeFloat(dx); p.writeFloat(dy); }); }
    public void sendMouseButton(int button, boolean pressed) { transactVoid(WayshimHostBridge.TX_SEND_MOUSE_BUTTON, true, p -> { p.writeInt(button); p.writeInt(pressed ? 1 : 0); }); }
    public void sendMouseScroll(int axis, float value) { transactVoid(WayshimHostBridge.TX_SEND_MOUSE_SCROLL, true, p -> { p.writeInt(axis); p.writeFloat(value); }); }

    public void sendTabletSample(int toolId, int toolType, int capabilities, int deviceId,
                                 float x, float y, float pressure, float tiltX, float tiltY,
                                 float distance, int flags, int buttons, long timeMsec) {
        transactVoid(WayshimHostBridge.TX_SEND_TABLET_SAMPLE, true, p -> {
            p.writeInt(toolId); p.writeInt(toolType); p.writeInt(capabilities); p.writeInt(deviceId);
            p.writeFloat(x); p.writeFloat(y); p.writeFloat(pressure);
            p.writeFloat(tiltX); p.writeFloat(tiltY); p.writeFloat(distance);
            p.writeInt(flags); p.writeInt(buttons); p.writeLong(timeMsec);
        });
    }

    public void setRefreshRate(float hz) { transactVoid(WayshimHostBridge.TX_SET_REFRESH_RATE, false, p -> p.writeFloat(hz)); }

    public void sendClipboard(byte[] data) {
        if (data == null || data.length <= WayshimHostBridge.CLIP_CHUNK_THRESHOLD) {
            transactVoid(WayshimHostBridge.TX_SEND_CLIPBOARD, false, p -> p.writeByteArray(data));
            return;
        }
        if (data.length > WayshimHostBridge.MAX_CLIPBOARD_BYTES) {
            Log.w(TAG, "Clipboard payload exceeds max size: " + data.length);
            return;
        }
        long transferId = nextTransferId.getAndIncrement();
        int totalLen = data.length;
        for (int offset = 0; offset < totalLen; offset += WayshimHostBridge.CLIP_CHUNK_THRESHOLD) {
            int len = Math.min(WayshimHostBridge.CLIP_CHUNK_THRESHOLD, totalLen - offset);
            final int chunkOffset = offset;
            if (!transactVoid(WayshimHostBridge.TX_SEND_CLIPBOARD_CHUNK, false, p -> {
                p.writeLong(transferId);
                p.writeInt(totalLen);
                p.writeInt(chunkOffset);
                p.writeByteArray(data, chunkOffset, len);
            })) {
                break;
            }
        }
    }

    public void sendTextInput(byte[] data) { transactVoid(WayshimHostBridge.TX_SEND_TEXT_INPUT, false, p -> p.writeByteArray(data)); }
    public void setMicEnabled(boolean enabled) { transactVoid(WayshimHostBridge.TX_SET_MIC_ENABLED, false, p -> p.writeInt(enabled ? 1 : 0)); }
    public void setAudioLatency(int speakerMs, int micMs) { transactVoid(WayshimHostBridge.TX_SET_AUDIO_LATENCY, false, p -> { p.writeInt(speakerMs); p.writeInt(micMs); }); }
    public void setAudioKeepalive(boolean enabled) { transactVoid(WayshimHostBridge.TX_SET_AUDIO_KEEPALIVE, false, p -> p.writeInt(enabled ? 1 : 0)); }

    // ---- Package-private JNI entry points (invoked directly by WayshimRootHost) ----

    static native long nativeCreate();
    static native void nativeDestroy(long handle);
    static native void nativeSetFocused(long handle, boolean focused);
    static native void nativeResetInputState(long handle);
    static native void nativeConfigure(long handle, String socketPath, boolean useRoot,
                                       String helperPath, String bridgePath,
                                       boolean topAppEnable, String topAppPath,
                                       String topAppStops,
                                       boolean hdrEnabled, boolean hdr10Supported);
    static native void nativeStart(long handle, Surface surface,
                                   SurfaceControl surfaceControl,
                                   Object clipboardTarget,
                                   Object activityTarget);
    static native void nativeStop(long handle);
    static native void nativeDetachSurface(long handle);
    static native void nativeSetActivityTarget(long handle, Object activityTarget);
    static native void nativeSetStateTarget(long handle, Runnable stateTarget);
    static native void nativeDisconnectClient(long handle);
    static native int nativeGetClientPid(long handle);
    static native void nativeSetCustomResolution(long handle, int width, int height);
    static native void nativeSetDisplayScale(long handle, int scale120);
    static native void nativeSetScreenSize(long handle, int width, int height);
    static native void nativeSendTouch(long handle, int action, float x, float y, int pointerId);
    static native void nativeSendTouchFrame(long handle);
    static native void nativeSendKey(long handle, int action, int keycode);
    static native void nativeSendMouseMotion(long handle, float x, float y, float dx, float dy);
    static native void nativeSendMouseButton(long handle, int button, boolean pressed);
    static native void nativeSendMouseScroll(long handle, int axis, float value);
    static native void nativeSendTabletSample(long handle, int toolId, int toolType,
                                              int capabilities, int deviceId,
                                              float x, float y, float pressure,
                                              float tiltX, float tiltY, float distance,
                                              int flags, int buttons, long timeMsec);
    static native void nativeSetRefreshRate(long handle, float hz);
    static native void nativeSendClipboard(long handle, byte[] data);
    static native void nativeSendTextInput(long handle, byte[] data);
    static native void nativeSetMicEnabled(long handle, boolean enabled);
    static native void nativeSetAudioLatency(long handle, int speakerMs, int micMs);
    static native void nativeSetAudioKeepalive(long handle, boolean enabled);
    static native boolean nativePipelineStart(Object cbTarget,
                                              boolean grabTouch,
                                              boolean grabPointer,
                                              boolean grabKeyboard,
                                              boolean emaEnabled,
                                              float emaAlpha);
    static native void nativePipelineStop();
    static native boolean nativePipelineSetTarget(long handle, long sessionId);
    static native void nativePipelineUpdateViewport(int rotation, float physW, float physH,
                                                    float vpX, float vpY, float vpW, float vpH,
                                                    float coreW, float coreH,
                                                    boolean autoStretch, long layoutVersion,
                                                    float[] hudRectsFlat);
    static native void nativePipelineUpdatePrefs(boolean emaEnabled, float emaAlpha,
                                                 int[] shortcutKeycodes);
}
