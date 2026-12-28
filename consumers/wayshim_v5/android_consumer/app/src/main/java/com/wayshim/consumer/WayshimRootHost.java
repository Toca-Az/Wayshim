package com.wayshim.consumer;

import android.app.ActivityManager;
import android.content.AttributionSource;
import android.content.Context;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceControl;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;

/**
 * Root-privileged display host launched via {@code su} + {@code app_process}.
 *
 * <p>Runs in the {@code su}/{@code ksu} SELinux domain so {@code libwayland_core.so}
 * can receive {@code SCM_RIGHTS} FDs ({@code wl_shm} and {@code DMA-BUF}) directly
 * from container processes without any Magisk/KernelSU SELinux module, while
 * rendering directly to the {@link Surface} handed over Binder from the app UI.
 */
public final class WayshimRootHost {
    private static final String TAG = "WayshimRootHost";

    /** Guards native handle lifetime against concurrent Binder RPCs and TX_DESTROY. */
    private static final class SessionEntry {
        final long nativeHandle;
        final WayshimHostBridge.ChunkAssembler clipAssembler = new WayshimHostBridge.ChunkAssembler();
        int inFlight = 0;
        boolean closing = false;

        SessionEntry(long nativeHandle) {
            this.nativeHandle = nativeHandle;
        }
    }

    interface SessionOps {
        long create();
        void setStateTarget(long handle, Runnable target);
        void destroy(long handle);
    }

    private static final SessionOps NATIVE_OPS = new SessionOps() {
        @Override
        public long create() {
            return Native.nativeCreate();
        }

        @Override
        public void setStateTarget(long handle, Runnable target) {
            Native.nativeSetStateTarget(handle, target);
        }

        @Override
        public void destroy(long handle) {
            Native.nativeDestroy(handle);
        }
    };

    private final Map<Long, SessionEntry> sessions = new HashMap<>();
    private long nextSessionId = 1L;
    private boolean hostShuttingDown = false;
    private volatile IBinder clientBinder;
    private final int expectedClientUid;
    private final SessionOps sessionOps;
    private final AtomicLong nextTransferId = new AtomicLong(1L);
    private final ExecutorService clipCallbackExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "WayshimHostClipCb");
        t.setDaemon(true);
        return t;
    });
    private final Object gamepadLeaseLock = new Object();
    private final ArrayList<Process> gamepadLeaseProcesses = new ArrayList<>();
    private final ArrayList<java.io.OutputStream> gamepadLeaseStreams = new ArrayList<>();
    private Thread gamepadHeartbeatThread;
    private volatile boolean gamepadLeasesRunning = false;

    private WayshimRootHost(int expectedClientUid) {
        this(expectedClientUid, NATIVE_OPS);
    }

    WayshimRootHost(int expectedClientUid, SessionOps sessionOps) {
        this.expectedClientUid = expectedClientUid;
        this.sessionOps = sessionOps;
    }

    public static void main(String[] args) {
        if (args.length < 4) {
            Log.e(TAG, "Usage: WayshimRootHost <authority> <token> <nativeLibDir> <clientUid>");
            System.exit(2);
            return;
        }
        String authority = args[0];
        String token = args[1];
        String libDir = args[2];
        int clientUid = Integer.parseInt(args[3]);

        Looper.prepareMainLooper();
        try {
            System.load(libDir + "/libwayshim_consumer.so");
            WayshimRootHost host = new WayshimRootHost(clientUid);
            host.run(authority, token);
        } catch (Throwable t) {
            Log.e(TAG, "Fatal error in WayshimRootHost", t);
            System.exit(1);
        }
    }

    private void run(String authority, String token) throws Exception {
        HostBinder hostBinder = new HostBinder();
        Bundle extras = new Bundle();
        extras.putBinder(WayshimHostProvider.KEY_HOST_BINDER, hostBinder);

        Bundle reply = callHostProvider(authority, token, extras);
        if (reply == null) {
            throw new IllegalStateException("Null reply from WayshimHostProvider");
        }
        IBinder client = reply.getBinder(WayshimHostProvider.KEY_CLIENT_BINDER);
        if (client == null) {
            throw new IllegalStateException("Missing client binder in provider reply");
        }
        this.clientBinder = client;
        client.linkToDeath(() -> {
            Log.i(TAG, "App client died; shutting down WayshimRootHost");
            handleClientDeath(() -> System.exit(0));
        }, 0);

        Log.i(TAG, "WayshimRootHost ready (pid=" + android.os.Process.myPid() + ")");
        Looper.loop();
    }

    private static Bundle callHostProvider(String authority, String token, Bundle extras) throws Exception {
        try {
            return callHostProviderDirect(authority, token, extras);
        } catch (NoSuchMethodException | NoSuchFieldException | IllegalAccessException e) {
            Log.w(TAG, "Direct ContentProvider reflection failed; falling back to ContentResolver.call", e);
            return callHostProviderViaResolver(authority, token, extras);
        }
    }

    private static Bundle callHostProviderViaResolver(String authority, String token, Bundle extras) throws Exception {
        Class<?> at = Class.forName("android.app.ActivityThread");
        Object thread = at.getMethod("systemMain").invoke(null);
        Context sysCtx = (Context) at.getMethod("getSystemContext").invoke(thread);
        return sysCtx.getContentResolver().call(
                Uri.parse("content://" + authority),
                WayshimHostProvider.METHOD_REGISTER_HOST,
                token,
                extras);
    }

    private static Bundle callHostProviderDirect(String authority, String token, Bundle extras) throws Exception {
        Method getService = ActivityManager.class.getMethod("getService");
        Object am = getService.invoke(null);
        IBinder amToken = new Binder();
        Method getCp = am.getClass().getMethod(
                "getContentProviderExternal",
                String.class, int.class, IBinder.class, String.class);
        Object holder = getCp.invoke(am, authority, 0, amToken, TAG);
        if (holder == null) {
            throw new IllegalStateException("getContentProviderExternal returned null for " + authority);
        }
        Field providerField = holder.getClass().getField("provider");
        Object provider = providerField.get(holder);
        if (provider == null) {
            throw new IllegalStateException("ContentProviderHolder.provider is null");
        }
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                AttributionSource attr = new AttributionSource.Builder(0)
                        .setPackageName("android")
                        .build();
                Method call = provider.getClass().getMethod(
                        "call", AttributionSource.class, String.class, String.class, String.class, Bundle.class);
                return (Bundle) call.invoke(
                        provider, attr, authority, WayshimHostProvider.METHOD_REGISTER_HOST, token, extras);
            } else {
                Method call = provider.getClass().getMethod(
                        "call", String.class, String.class, String.class, String.class, Bundle.class);
                return (Bundle) call.invoke(
                        provider, "android", authority, WayshimHostProvider.METHOD_REGISTER_HOST, token, extras);
            }
        } finally {
            try {
                Method removeCp = am.getClass().getMethod(
                        "removeContentProviderExternal", String.class, IBinder.class);
                removeCp.invoke(am, authority, amToken);
            } catch (Throwable ignored) {
            }
        }
    }

    private SessionEntry acquireSession(long id) {
        SessionEntry entry;
        synchronized (this) {
            entry = sessions.get(id);
        }
        if (entry == null) {
            return null;
        }
        synchronized (entry) {
            if (entry.closing) {
                return null;
            }
            entry.inFlight++;
            return entry;
        }
    }

    private static void releaseSession(SessionEntry entry) {
        if (entry == null) {
            return;
        }
        synchronized (entry) {
            entry.inFlight--;
            if (entry.inFlight <= 0) {
                entry.notifyAll();
            }
        }
    }

    private void destroySessionEntry(SessionEntry entry) {
        if (entry == null) {
            return;
        }
        boolean interrupted = false;
        synchronized (entry) {
            entry.closing = true;
            while (entry.inFlight > 0) {
                try {
                    entry.wait();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        entry.clipAssembler.clear();
        if (entry.nativeHandle != 0L) {
            sessionOps.destroy(entry.nativeHandle);
        }
    }

    long createSession() {
        final long id;
        synchronized (this) {
            if (hostShuttingDown) {
                return 0L;
            }
            id = nextSessionId++;
        }
        long handle = sessionOps.create();
        if (handle == 0L) {
            return 0L;
        }
        boolean published = false;
        try {
            sessionOps.setStateTarget(handle,
                    () -> sendCallback(id, WayshimHostBridge.CB_STATE_RUN, null));
            synchronized (this) {
                if (!hostShuttingDown) {
                    sessions.put(id, new SessionEntry(handle));
                    published = true;
                }
            }
        } finally {
            if (!published) {
                sessionOps.destroy(handle);
            }
        }
        return published ? id : 0L;
    }

    void destroySession(long id) {
        SessionEntry removed;
        boolean emptyAfter;
        synchronized (this) {
            removed = sessions.remove(id);
            emptyAfter = sessions.isEmpty();
        }
        destroySessionEntry(removed);
        if (emptyAfter && sessionOps == NATIVE_OPS) {
            stopGamepadLeases();
        }
    }

    boolean runWithSession(long id, LongConsumer action) {
        SessionEntry entry = acquireSession(id);
        if (entry == null || entry.nativeHandle == 0L) {
            releaseSession(entry);
            return false;
        }
        try {
            action.accept(entry.nativeHandle);
            return true;
        } finally {
            releaseSession(entry);
        }
    }

    synchronized int sessionCount() {
        return sessions.size();
    }

    void handleClientDeath(Runnable exitAction) {
        shutdownAll();
        if (exitAction != null) {
            exitAction.run();
        }
    }

    void shutdownAll() {
        stopGamepadLeases();
        if (sessionOps == NATIVE_OPS) {
            try {
                Native.nativePipelineStop();
            } catch (Throwable ignored) {
            }
        }
        clipCallbackExecutor.shutdownNow();
        ArrayList<SessionEntry> snapshot = new ArrayList<>();
        synchronized (this) {
            hostShuttingDown = true;
            for (SessionEntry e : sessions.values()) {
                if (e != null) {
                    snapshot.add(e);
                }
            }
            sessions.clear();
        }
        for (SessionEntry entry : snapshot) {
            try {
                destroySessionEntry(entry);
            } catch (Throwable ignored) {
            }
        }
    }

    private void sendCallback(long sessionId, int code,
                              java.util.function.Consumer<Parcel> writer) {
        IBinder cb = clientBinder;
        if (cb == null) return;
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(WayshimHostBridge.CLIENT_DESCRIPTOR);
            data.writeLong(sessionId);
            if (writer != null) {
                writer.accept(data);
            }
            cb.transact(code, data, null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException ignored) {
        } finally {
            data.recycle();
        }
    }

    private void sendCallbackBytes(long sessionId, int code, byte[] bytes) {
        if (bytes == null || bytes.length <= WayshimHostBridge.CLIP_CHUNK_THRESHOLD) {
            sendCallback(sessionId, code, data -> data.writeByteArray(bytes));
            return;
        }
        if (bytes.length > WayshimHostBridge.MAX_CLIPBOARD_BYTES) {
            Log.w(TAG, "Clipboard callback exceeds max size: " + bytes.length);
            return;
        }
        final long transferId = nextTransferId.getAndIncrement();
        final int totalLen = bytes.length;
        try {
            clipCallbackExecutor.execute(() -> {
                IBinder activeCb = clientBinder;
                if (activeCb == null || !activeCb.isBinderAlive()) {
                    return;
                }
                for (int offset = 0; offset < totalLen; offset += WayshimHostBridge.CLIP_CHUNK_THRESHOLD) {
                    int len = Math.min(WayshimHostBridge.CLIP_CHUNK_THRESHOLD, totalLen - offset);
                    Parcel data = Parcel.obtain();
                    try {
                        data.writeInterfaceToken(WayshimHostBridge.CLIENT_DESCRIPTOR);
                        data.writeLong(sessionId);
                        data.writeLong(transferId);
                        data.writeInt(totalLen);
                        data.writeInt(offset);
                        data.writeByteArray(bytes, offset, len);
                        activeCb.transact(WayshimHostBridge.CB_CLIP_UTF8_CHUNK, data, null, 0);
                    } catch (RemoteException ignored) {
                        break;
                    } finally {
                        data.recycle();
                    }
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
        }
    }

    /** Callback proxy passed to {@code nativeStart} for clipboard events. */
    private final class RemoteClipboardTarget {
        private final long sessionId;

        RemoteClipboardTarget(long sessionId) {
            this.sessionId = sessionId;
        }

        @SuppressWarnings("unused")
        public void nativeClipListening(boolean enable) {
            sendCallback(sessionId, WayshimHostBridge.CB_CLIP_LISTENING,
                    p -> p.writeInt(enable ? 1 : 0));
        }

        @SuppressWarnings("unused")
        public void nativeSetClipboardUtf8(byte[] utf8) {
            sendCallbackBytes(sessionId, WayshimHostBridge.CB_CLIP_UTF8, utf8);
        }
    }

    /** Callback proxy passed to {@code nativeStart} / {@code nativeSetActivityTarget}. */
    private final class RemoteActivityTarget {
        private final long sessionId;

        RemoteActivityTarget(long sessionId) {
            this.sessionId = sessionId;
        }

        @SuppressWarnings("unused")
        public void onFallback() {
            sendCallback(sessionId, WayshimHostBridge.CB_ON_FALLBACK, null);
        }

        @SuppressWarnings("unused")
        public void onDisplayError(int error) {
            sendCallback(sessionId, WayshimHostBridge.CB_ON_DISPLAY_ERROR,
                    p -> p.writeInt(error));
        }

        @SuppressWarnings("unused")
        public void nativeSetConsumerVar(int var, int value) {
            sendCallback(sessionId, WayshimHostBridge.CB_SET_CONSUMER_VAR, p -> {
                p.writeInt(var);
                p.writeInt(value);
            });
        }
    }

    /** Callback sink invoked by {@code input_pipeline_coord.c} on {@code binder_cb_thread}. */
    private final class InputPipelineCallbackTarget {
        @SuppressWarnings("unused")
        public void onHudTouch(long sessionId, int action, int pointerId, float x, float y,
                               int timeMsec, long layoutVersion,
                               int pointerSeq, long streamGeneration) {
            sendCallback(sessionId, WayshimHostBridge.CB_HUD_TOUCH, p -> {
                p.writeInt(action);
                p.writeInt(pointerId);
                p.writeFloat(x);
                p.writeFloat(y);
                p.writeInt(timeMsec);
                p.writeLong(layoutVersion);
                p.writeInt(pointerSeq);
                p.writeLong(streamGeneration);
            });
        }

        @SuppressWarnings("unused")
        public void onHudCancelAll(long sessionId, long cancelGeneration) {
            sendCallback(sessionId, WayshimHostBridge.CB_HUD_TOUCH_CANCEL,
                    p -> p.writeLong(cancelGeneration));
        }

        @SuppressWarnings("unused")
        public void onLocalShortcut(long sessionId, int keycode) {
            sendCallback(sessionId, WayshimHostBridge.CB_LOCAL_SHORTCUT,
                    p -> p.writeInt(keycode));
        }

        @SuppressWarnings("unused")
        public void onNativeInputState(long sessionId, int state, long targetId,
                                       long surfaceEpoch, long layoutVersion) {
            sendCallback(sessionId, WayshimHostBridge.CB_NATIVE_INPUT_STATE, p -> {
                p.writeInt(state);
                p.writeLong(targetId);
                p.writeLong(surfaceEpoch);
                p.writeLong(layoutVersion);
            });
        }
    }

    private final class HostBinder extends Binder {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == INTERFACE_TRANSACTION) {
                reply.writeString(WayshimHostBridge.HOST_DESCRIPTOR);
                return true;
            }
            int callingUid = Binder.getCallingUid();
            if (callingUid != expectedClientUid && callingUid != 0) {
                Log.w(TAG, "Rejected unauthorized caller uid=" + callingUid);
                throw new SecurityException("Unauthorized caller uid=" + callingUid);
            }
            data.enforceInterface(WayshimHostBridge.HOST_DESCRIPTOR);
            if (code == WayshimHostBridge.TX_PING) {
                reply.writeNoException();
                return true;
            }
            if (code == WayshimHostBridge.TX_CREATE) {
                long id = createSession();
                reply.writeNoException();
                reply.writeLong(id);
                return true;
            }
            if (code == WayshimHostBridge.TX_DESTROY) {
                long id = data.readLong();
                destroySession(id);
                reply.writeNoException();
                return true;
            }

            long id = data.readLong();
            SessionEntry entry = acquireSession(id);
            try {
                long h = entry != null ? entry.nativeHandle : 0L;
                switch (code) {
                    case WayshimHostBridge.TX_CONFIGURE: {
                        String socketPath = data.readString();
                        boolean useRoot = data.readInt() != 0;
                        String helperPath = data.readString();
                        String bridgePath = data.readString();
                        boolean topAppEnable = data.readInt() != 0;
                        String topAppPath = data.readString();
                        String topAppStops = data.readString();
                        boolean hdrEnabled = data.readInt() != 0;
                        boolean hdr10Supported = data.readInt() != 0;
                        if (h != 0L) {
                            Native.nativeConfigure(h, socketPath, useRoot, helperPath, bridgePath,
                                    topAppEnable, topAppPath, topAppStops, hdrEnabled, hdr10Supported);
                        }
                        reply.writeNoException();
                        return true;
                    }
                    case WayshimHostBridge.TX_START: {
                        Surface surface = WayshimHostBridge.readSurface(data);
                        SurfaceControl sc = WayshimHostBridge.readSurfaceControl(data);
                        try {
                            boolean hasClip = data.readInt() != 0;
                            boolean hasAct = data.readInt() != 0;
                            if (h != 0L) {
                                Object clipTarget = hasClip ? new RemoteClipboardTarget(id) : null;
                                Object actTarget = hasAct ? new RemoteActivityTarget(id) : null;
                                Native.nativeStart(h, surface, sc, clipTarget, actTarget);
                            }
                        } finally {
                            if (surface != null) surface.release();
                            if (sc != null) sc.release();
                        }
                        reply.writeNoException();
                        return true;
                    }
                    case WayshimHostBridge.TX_STOP: {
                        if (h != 0L) Native.nativeStop(h);
                        reply.writeNoException();
                        return true;
                    }
                    case WayshimHostBridge.TX_DETACH_SURFACE: {
                        if (h != 0L) Native.nativeDetachSurface(h);
                        reply.writeNoException();
                        return true;
                    }
                    case WayshimHostBridge.TX_HAS_ACTIVITY_TARGET: {
                        boolean hasAct = data.readInt() != 0;
                        if (h != 0L) {
                            Native.nativeSetActivityTarget(h, hasAct ? new RemoteActivityTarget(id) : null);
                        }
                        reply.writeNoException();
                        return true;
                    }
                    case WayshimHostBridge.TX_DISCONNECT_CLIENT: {
                        if (h != 0L) Native.nativeDisconnectClient(h);
                        reply.writeNoException();
                        return true;
                    }
                    case WayshimHostBridge.TX_GET_CLIENT_PID: {
                        int pid = h != 0L ? Native.nativeGetClientPid(h) : 0;
                        reply.writeNoException();
                        reply.writeInt(pid);
                        return true;
                    }
                    case WayshimHostBridge.TX_SET_FOCUSED: {
                        boolean focused = data.readInt() != 0;
                        if (h != 0L) Native.nativeSetFocused(h, focused);
                        reply.writeNoException();
                        return true;
                    }
                    case WayshimHostBridge.TX_RESET_INPUT_STATE: {
                        if (h != 0L) Native.nativeResetInputState(h);
                        reply.writeNoException();
                        return true;
                    }
                    case WayshimHostBridge.TX_SET_CUSTOM_RES: {
                        int w = data.readInt();
                        int hRes = data.readInt();
                        if (h != 0L) Native.nativeSetCustomResolution(h, w, hRes);
                        reply.writeNoException();
                        return true;
                    }
                    case WayshimHostBridge.TX_SET_DISPLAY_SCALE: {
                        int scale = data.readInt();
                        if (h != 0L) Native.nativeSetDisplayScale(h, scale);
                        reply.writeNoException();
                        return true;
                    }
                    case WayshimHostBridge.TX_SET_SCREEN_SIZE: {
                        int w = data.readInt();
                        int hScreen = data.readInt();
                        if (h != 0L) Native.nativeSetScreenSize(h, w, hScreen);
                        reply.writeNoException();
                        return true;
                    }
                    case WayshimHostBridge.TX_SEND_TOUCH: {
                        int action = data.readInt();
                        float x = data.readFloat();
                        float y = data.readFloat();
                        int pointerId = data.readInt();
                        if (h != 0L) Native.nativeSendTouch(h, action, x, y, pointerId);
                        return true;
                    }
                    case WayshimHostBridge.TX_SEND_TOUCH_FRAME: {
                        if (h != 0L) Native.nativeSendTouchFrame(h);
                        return true;
                    }
                    case WayshimHostBridge.TX_SEND_TOUCH_BATCH: {
                        int count = data.readInt();
                        boolean withFrame = data.readInt() != 0;
                        if (count > 0 && count <= WayshimHostBridge.MAX_TOUCH_BATCH) {
                            for (int i = 0; i < count; i++) {
                                int action = data.readInt();
                                float x = data.readFloat();
                                float y = data.readFloat();
                                int pointerId = data.readInt();
                                if (h != 0L) Native.nativeSendTouch(h, action, x, y, pointerId);
                            }
                            if (withFrame && h != 0L) {
                                Native.nativeSendTouchFrame(h);
                            }
                        } else if (withFrame && h != 0L) {
                            Native.nativeSendTouchFrame(h);
                        }
                        return true;
                    }
                    case WayshimHostBridge.TX_SEND_KEY: {
                        int action = data.readInt();
                        int keycode = data.readInt();
                        if (h != 0L) Native.nativeSendKey(h, action, keycode);
                        return true;
                    }
                    case WayshimHostBridge.TX_SEND_MOUSE_MOTION: {
                        float x = data.readFloat();
                        float y = data.readFloat();
                        float dx = data.readFloat();
                        float dy = data.readFloat();
                        if (h != 0L) Native.nativeSendMouseMotion(h, x, y, dx, dy);
                        return true;
                    }
                    case WayshimHostBridge.TX_SEND_MOUSE_BUTTON: {
                        int button = data.readInt();
                        boolean pressed = data.readInt() != 0;
                        if (h != 0L) Native.nativeSendMouseButton(h, button, pressed);
                        return true;
                    }
                    case WayshimHostBridge.TX_SEND_MOUSE_SCROLL: {
                        int axis = data.readInt();
                        float value = data.readFloat();
                        if (h != 0L) Native.nativeSendMouseScroll(h, axis, value);
                        return true;
                    }
                    case WayshimHostBridge.TX_SEND_TABLET_SAMPLE: {
                        int toolId = data.readInt();
                        int toolType = data.readInt();
                        int capabilities = data.readInt();
                        int deviceId = data.readInt();
                        float x = data.readFloat();
                        float y = data.readFloat();
                        float pressure = data.readFloat();
                        float tiltX = data.readFloat();
                        float tiltY = data.readFloat();
                        float distance = data.readFloat();
                        int tflags = data.readInt();
                        int buttons = data.readInt();
                        long timeMsec = data.readLong();
                        if (h != 0L) {
                            Native.nativeSendTabletSample(h, toolId, toolType, capabilities, deviceId,
                                    x, y, pressure, tiltX, tiltY, distance, tflags, buttons, timeMsec);
                        }
                        return true;
                    }
                    case WayshimHostBridge.TX_SET_REFRESH_RATE: {
                        float hz = data.readFloat();
                        if (h != 0L) Native.nativeSetRefreshRate(h, hz);
                        reply.writeNoException();
                        return true;
                    }
                    case WayshimHostBridge.TX_SEND_CLIPBOARD: {
                        byte[] bytes = data.createByteArray();
                        if (h != 0L) Native.nativeSendClipboard(h, bytes);
                        reply.writeNoException();
                        return true;
                    }
                    case WayshimHostBridge.TX_SEND_CLIPBOARD_CHUNK: {
                        long transferId = data.readLong();
                        int totalLen = data.readInt();
                        int offset = data.readInt();
                        byte[] chunk = data.createByteArray();
                        if (entry != null && h != 0L) {
                            byte[] full = entry.clipAssembler.accept(transferId, totalLen, offset, chunk);
                            if (full != null) {
                                Native.nativeSendClipboard(h, full);
                            }
                        }
                        reply.writeNoException();
                        return true;
                    }
                    case WayshimHostBridge.TX_SEND_TEXT_INPUT: {
                        byte[] bytes = data.createByteArray();
                        if (h != 0L) Native.nativeSendTextInput(h, bytes);
                        reply.writeNoException();
                        return true;
                    }
                    case WayshimHostBridge.TX_SET_MIC_ENABLED: {
                        boolean enabled = data.readInt() != 0;
                        if (h != 0L) Native.nativeSetMicEnabled(h, enabled);
                        reply.writeNoException();
                        return true;
                    }
                    case WayshimHostBridge.TX_SET_AUDIO_LATENCY: {
                        int spk = data.readInt();
                        int mic = data.readInt();
                        if (h != 0L) Native.nativeSetAudioLatency(h, spk, mic);
                        reply.writeNoException();
                        return true;
                    }
                    case WayshimHostBridge.TX_SET_AUDIO_KEEPALIVE: {
                        boolean enabled = data.readInt() != 0;
                        if (h != 0L) Native.nativeSetAudioKeepalive(h, enabled);
                        reply.writeNoException();
                        return true;
                    }
                    case WayshimHostBridge.TX_SET_INPUT_TARGET: {
                        boolean bind = data.readInt() != 0;
                        if (bind && h != 0L) {
                            Native.nativePipelineSetTarget(h, id);
                        } else {
                            Native.nativePipelineSetTarget(0L, 0L);
                        }
                        reply.writeNoException();
                        return true;
                    }
                    case WayshimHostBridge.TX_SYNC_HUD_LAYOUT: {
                        int rotation = data.readInt();
                        float physW = data.readFloat();
                        float physH = data.readFloat();
                        float vpX = data.readFloat();
                        float vpY = data.readFloat();
                        float vpW = data.readFloat();
                        float vpH = data.readFloat();
                        float coreW = data.readFloat();
                        float coreH = data.readFloat();
                        boolean autoStretch = data.readInt() != 0;
                        long layoutVersion = data.readLong();
                        float[] hudRectsFlat = data.createFloatArray();
                        Native.nativePipelineUpdateViewport(
                                rotation, physW, physH,
                                vpX, vpY, vpW, vpH,
                                coreW, coreH, autoStretch,
                                layoutVersion, hudRectsFlat);
                        return true;
                    }
                    case WayshimHostBridge.TX_UPDATE_INPUT_PREFS: {
                        boolean emaEnabled = data.readInt() != 0;
                        float emaAlpha = data.readFloat();
                        int[] shortcuts = data.createIntArray();
                        Native.nativePipelineUpdatePrefs(emaEnabled, emaAlpha, shortcuts);
                        return true;
                    }
                    case WayshimHostBridge.TX_PIPELINE_START: {
                        boolean grabTouch = data.readInt() != 0;
                        boolean grabPointer = data.readInt() != 0;
                        boolean grabKeyboard = data.readInt() != 0;
                        boolean emaEnabled = data.readInt() != 0;
                        float emaAlpha = data.readFloat();
                        boolean started = Native.nativePipelineStart(new InputPipelineCallbackTarget(),
                                grabTouch, grabPointer, grabKeyboard,
                                emaEnabled, emaAlpha);
                        if (started && grabTouch) {
                            startGamepadLeases();
                        }
                        reply.writeNoException();
                        return true;
                    }
                    case WayshimHostBridge.TX_PIPELINE_STOP: {
                        stopGamepadLeases();
                        Native.nativePipelineStop();
                        reply.writeNoException();
                        return true;
                    }
                    default:
                        return super.onTransact(code, data, reply, flags);
                }
            } finally {
                releaseSession(entry);
            }
        }
    }

    private void startGamepadLeases() {
        if (sessionOps != NATIVE_OPS) {
            return;
        }
        stopGamepadLeases();
        String classpath = System.getenv("CLASSPATH");
        if (classpath == null || classpath.isEmpty()) {
            Log.e(TAG, "Cannot start GamepadInputLease: CLASSPATH is unset");
            return;
        }
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder inputBinder = (IBinder) sm.getDeclaredMethod("getService", String.class)
                    .invoke(null, "input");
            if (inputBinder == null) {
                Log.e(TAG, "Cannot start GamepadInputLease: input service unavailable");
                return;
            }
            Class<?> stub = Class.forName("android.hardware.input.IInputManager$Stub");
            Object im = stub.getDeclaredMethod("asInterface", IBinder.class).invoke(null, inputBinder);
            Class<?> api = Class.forName("android.hardware.input.IInputManager");
            int[] ids = (int[]) api.getMethod("getInputDeviceIds").invoke(im);
            if (ids == null || ids.length == 0) {
                return;
            }
            Method getDevice = api.getMethod("getInputDevice", int.class);
            ArrayList<Process> startedProcs = new ArrayList<>();
            ArrayList<java.io.OutputStream> startedStreams = new ArrayList<>();
            for (int devId : ids) {
                android.view.InputDevice dev = (android.view.InputDevice) getDevice.invoke(im, devId);
                if (dev == null || dev.isVirtual()) {
                    continue;
                }
                String name = dev.getName();
                int vid = dev.getVendorId();
                int pid = dev.getProductId();
                if (!GamepadDeviceIdentity.matches(name, vid, pid, dev)) {
                    continue;
                }
                String vidHex = String.format(java.util.Locale.US, "%04x", vid & 0xffff);
                String pidHex = String.format(java.util.Locale.US, "%04x", pid & 0xffff);
                ProcessBuilder pb = new ProcessBuilder(
                        "/system/bin/app_process", "/system/bin",
                        GamepadInputLease.class.getName(),
                        "--device-id", String.valueOf(devId),
                        name, vidHex, pidHex);
                pb.environment().put("CLASSPATH", classpath);
                Process proc = pb.start();
                boolean acked = awaitLeaseAck(proc, devId);
                if (acked) {
                    startedProcs.add(proc);
                    startedStreams.add(proc.getOutputStream());
                    Log.i(TAG, "Started GamepadInputLease for deviceId=" + devId + " name=" + name);
                } else {
                    Log.e(TAG, "GamepadInputLease failed to ack for deviceId=" + devId + " name=" + name);
                    proc.destroyForcibly();
                }
            }
            if (!startedProcs.isEmpty()) {
                synchronized (gamepadLeaseLock) {
                    gamepadLeaseProcesses.addAll(startedProcs);
                    gamepadLeaseStreams.addAll(startedStreams);
                    gamepadLeasesRunning = true;
                    gamepadHeartbeatThread = new Thread(this::runGamepadLeaseHeartbeat, "WayshimGamepadBeat");
                    gamepadHeartbeatThread.setDaemon(true);
                    gamepadHeartbeatThread.start();
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "Failed to enumerate/start GamepadInputLease", t);
        }
    }

    private static boolean awaitLeaseAck(Process proc, int devId) {
        java.util.concurrent.CompletableFuture<Integer> ack =
                java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    try {
                        return proc.getInputStream().read();
                    } catch (Throwable t) {
                        return -1;
                    }
                });
        try {
            Integer b = ack.get(3000L, java.util.concurrent.TimeUnit.MILLISECONDS);
            return b != null && b == 1;
        } catch (Throwable t) {
            Log.e(TAG, "Timed out waiting for GamepadInputLease ack deviceId=" + devId, t);
            return false;
        }
    }

    private void runGamepadLeaseHeartbeat() {
        while (gamepadLeasesRunning) {
            try {
                Thread.sleep(1500L);
            } catch (InterruptedException e) {
                if (!gamepadLeasesRunning) {
                    break;
                }
            }
            if (!gamepadLeasesRunning) {
                break;
            }
            synchronized (gamepadLeaseLock) {
                for (int i = gamepadLeaseStreams.size() - 1; i >= 0; i--) {
                    java.io.OutputStream out = gamepadLeaseStreams.get(i);
                    try {
                        out.write('H');
                        out.flush();
                    } catch (Throwable t) {
                        Log.w(TAG, "GamepadInputLease heartbeat failed; dropping stream", t);
                        gamepadLeaseStreams.remove(i);
                        Process p = gamepadLeaseProcesses.remove(i);
                        p.destroyForcibly();
                    }
                }
                if (gamepadLeaseStreams.isEmpty()) {
                    gamepadLeasesRunning = false;
                }
            }
        }
    }

    private void stopGamepadLeases() {
        ArrayList<Process> procs;
        ArrayList<java.io.OutputStream> streams;
        Thread beat;
        synchronized (gamepadLeaseLock) {
            gamepadLeasesRunning = false;
            beat = gamepadHeartbeatThread;
            gamepadHeartbeatThread = null;
            procs = new ArrayList<>(gamepadLeaseProcesses);
            streams = new ArrayList<>(gamepadLeaseStreams);
            gamepadLeaseProcesses.clear();
            gamepadLeaseStreams.clear();
        }
        if (beat != null) {
            beat.interrupt();
        }
        for (int i = 0; i < streams.size(); i++) {
            try {
                java.io.OutputStream out = streams.get(i);
                out.write('R');
                out.flush();
                out.close();
            } catch (Throwable ignored) {
            }
        }
        for (int i = 0; i < procs.size(); i++) {
            Process p = procs.get(i);
            try {
                if (!p.waitFor(500L, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    p.destroyForcibly();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                p.destroyForcibly();
            }
        }
    }
}
