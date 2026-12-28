package com.wayshim.consumer;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.Window;
import android.view.WindowManager;

/**
 * Non-UI controller owning {@link DisplaySessionService} binding, {@link Native}
 * transport lifecycle, {@link SurfaceHolder}/{@link SurfaceControl} attachment,
 * and resolution/DPI/refresh-rate synchronization.
 */
public final class DisplaySessionController {
    private static final String TAG = "WayshimSessionCtrl";
    private static final long RECONNECT_DEBOUNCE_MS = 350L;
    private static final long RECONNECT_COOLDOWN_MS = 1200L;

    public interface Host {
        Activity getActivity();
        boolean isSecondaryWindow();
        boolean isDisplayFailed();
        void onDisplayRotationNeeded();
        void onBeforeReconnect();
        void onAfterReconnect();
        void onTouchpadBoundsUpdate();
        void onWindowRegistrationNeeded();
        default void onNativeSessionStarted(Native nativeHandle) {}
        default void onNativeSessionStopped(Native nativeHandle) {}
    }

    private final Host host;
    private final DisplayViewport viewport;
    private final AppSettingsStore store;
    private final Handler handler;

    private DisplaySessionService sessionService;
    private boolean sessionBound = false;
    private Native nativeHandle;
    private Clipboard clipboard;
    private String boundSocketPath;
    private String socketOverride;

    private Runnable pendingReconnect;
    private long lastReconnectTimeMs;
    private int connectedW;
    private int connectedH;

    private int customScreenWidth;
    private int customScreenHeight;
    private int displayScale120 = 120;
    private boolean autoStretch = true;

    private final Runnable sessionStateListener;

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            Activity act = host.getActivity();
            if (act.isFinishing() || act.isDestroyed()) {
                return;
            }
            sessionService = ((DisplaySessionService.LocalBinder) service).getService();
            sessionService.addSessionStateListener(sessionStateListener);
            if (sessionService.isHostRecoveryPending()) {
                return;
            }
            switchSessionIfNeeded();
            SurfaceView sv = viewport.getSurfaceView();
            if (viewport.isSurfaceReady() && sv != null) {
                scheduleReconnect(sv.getHolder());
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            if (sessionService != null) {
                sessionService.removeSessionStateListener(sessionStateListener);
            }
            sessionService = null;
        }
    };

    public DisplaySessionController(Host host, DisplayViewport viewport,
                                    AppSettingsStore store, Handler handler) {
        this.host = host;
        this.viewport = viewport;
        this.store = store;
        this.handler = handler;
        this.sessionStateListener = () -> {
            if (sessionService == null) {
                return;
            }
            if (sessionService.isHostRecoveryPending()) {
                cancelPendingReconnect();
                clearBoundSession();
                return;
            }
            if (!this.host.isSecondaryWindow()
                    || nativeHandle == null
                    || !sessionService.isSessionCurrent(boundSocketPath, nativeHandle)) {
                switchSessionIfNeeded();
            }
        };
    }

    public Native getNative() {
        return nativeHandle;
    }

    public Clipboard getClipboard() {
        return clipboard;
    }

    public String getSocketOverride() {
        return socketOverride;
    }

    public void setSocketOverride(String socketOverride) {
        this.socketOverride = socketOverride;
    }

    public int getCustomScreenWidth() {
        return customScreenWidth;
    }

    public int getCustomScreenHeight() {
        return customScreenHeight;
    }

    public boolean isAutoStretch() {
        return autoStretch;
    }

    public int getConnectedWidth() {
        return connectedW;
    }

    public int getConnectedHeight() {
        return connectedH;
    }

    public void bind() {
        Activity act = host.getActivity();
        Intent sessionIntent = new Intent(act, DisplaySessionService.class);
        act.startForegroundService(sessionIntent);
        sessionBound = act.bindService(sessionIntent, serviceConnection, Context.BIND_AUTO_CREATE);
    }

    private void clearBoundSession() {
        nativeHandle = null;
        clipboard = null;
        boundSocketPath = null;
        connectedW = 0;
        connectedH = 0;
    }

    public void unbind() {
        cancelPendingReconnect();
        if (nativeHandle != null) {
            nativeHandle.setActivityTarget(null);
        }
        clearBoundSession();
        if (sessionService != null) {
            sessionService.removeSessionStateListener(sessionStateListener);
        }
        if (sessionBound) {
            host.getActivity().unbindService(serviceConnection);
            sessionBound = false;
        }
        sessionService = null;
    }

    public void applyConnectionConfig() {
        if (nativeHandle == null) {
            return;
        }
        Activity act = host.getActivity();
        String sock = resolveSocketPath();
        DisplaySessionService.applySessionConfig(act, store, nativeHandle, sock);

        customScreenWidth = store.getCustomWidth();
        customScreenHeight = store.getCustomHeight();
        autoStretch = store.isAutoStretch();
        displayScale120 = store.getDisplayScale120();
        viewport.updateDisplayConfig(customScreenWidth, customScreenHeight, autoStretch);
    }

    public void syncDisplayPreferences() {
        autoStretch = store.isAutoStretch();
        int newCustomW = store.getCustomWidth();
        int newCustomH = store.getCustomHeight();
        int newScale120 = store.getDisplayScale120();
        if (nativeHandle != null) {
            if (newCustomW != customScreenWidth || newCustomH != customScreenHeight) {
                customScreenWidth = newCustomW;
                customScreenHeight = newCustomH;
                nativeHandle.setCustomResolution(customScreenWidth, customScreenHeight);
            }
            if (newScale120 != displayScale120) {
                displayScale120 = newScale120;
                nativeHandle.setDisplayScale(displayScale120);
            }
        } else {
            customScreenWidth = newCustomW;
            customScreenHeight = newCustomH;
            displayScale120 = newScale120;
        }
        viewport.updateDisplayConfig(customScreenWidth, customScreenHeight, autoStretch);
    }

    public String resolveSocketPath() {
        String sock = socketOverride;
        if (sock != null && !sock.trim().isEmpty()) {
            return sock.trim();
        }
        Activity act = host.getActivity();
        if (host.isSecondaryWindow()) {
            return new java.io.File(act.getCacheDir(), "wayland-wayshim-1").getAbsolutePath();
        }
        if (sessionService != null) {
            String latest = sessionService.getLatestConnectedSocketPath();
            if (latest != null) {
                return latest;
            }
        }
        return ContainerSessionStore.resolveSocketPath(
                act, ContainerSessionStore.getActiveContainerId(act));
    }

    public boolean applyContainerIntent(Intent intent) {
        if (intent == null || host.isSecondaryWindow()) {
            return false;
        }
        String sock = intent.getStringExtra(MainActivity.EXTRA_SOCKET_PATH);
        if (sock != null && !sock.trim().isEmpty()) {
            return false;
        }
        String cid = intent.getStringExtra(MainActivity.EXTRA_CONTAINER_ID);
        if (cid == null || cid.trim().isEmpty()) {
            return false;
        }
        socketOverride = null;
        Activity act = host.getActivity();
        ContainerSessionStore.setActiveContainerId(act, cid);
        if (sessionService != null) {
            sessionService.promoteSession(ContainerSessionStore.resolveSocketPath(act, cid));
        }
        return true;
    }

    public void switchSessionIfNeeded() {
        if (sessionService == null || sessionService.isHostRecoveryPending()) {
            return;
        }
        boolean staleHandle = (nativeHandle == null || boundSocketPath == null
                || !sessionService.isSessionCurrent(boundSocketPath, nativeHandle));
        if (!staleHandle && host.isSecondaryWindow()) {
            return;
        }
        if (!staleHandle && socketOverride != null && !socketOverride.trim().isEmpty()) {
            return;
        }
        String desiredSocket = resolveSocketPath();
        if (!staleHandle && boundSocketPath != null && boundSocketPath.equals(desiredSocket)) {
            return;
        }
        cancelPendingReconnect();
        if (!staleHandle) {
            if (nativeHandle != null) {
                nativeHandle.setFocused(false);
            }
            if (boundSocketPath != null) {
                sessionService.detachSurface(boundSocketPath);
                sessionService.unbindActivity(boundSocketPath);
            }
        } else {
            connectedW = 0;
            connectedH = 0;
            boundSocketPath = null;
        }
        DisplaySessionService.SessionEntry newEntry = sessionService.acquireSession(desiredSocket);
        boundSocketPath = newEntry.socketPath;
        nativeHandle = newEntry.nativeHandle;
        clipboard = newEntry.clipboard;
        applyConnectionConfig();
        sessionService.syncConfiguredSessions();

        SurfaceView sv = viewport.getSurfaceView();
        if (viewport.isSurfaceReady() && sv != null
                && sv.getHolder().getSurface() != null
                && sv.getHolder().getSurface().isValid()) {
            int vw = viewport.getViewWidth();
            int vh = viewport.getViewHeight();
            if (vw > 0 && vh > 0) {
                nativeHandle.setScreenSize(vw, vh);
            }
            startNative(sv.getHolder().getSurface());
            if (host.getActivity().hasWindowFocus()) {
                nativeHandle.setFocused(true);
                if (clipboard != null) {
                    clipboard.pushClipboard();
                }
            }
        }
        host.onWindowRegistrationNeeded();
    }

    public void startNative(Surface surface) {
        if (host.isDisplayFailed() || nativeHandle == null) {
            return;
        }
        int vw = viewport.getViewWidth();
        int vh = viewport.getViewHeight();
        if (vw > 0 && vh > 0) {
            nativeHandle.setScreenSize(vw, vh);
        }
        SurfaceView sv = viewport.getSurfaceView();
        SurfaceControl sc = (sv != null) ? sv.getSurfaceControl() : null;
        if (sc != null && !sc.isValid()) {
            sc = null;
        }
        Activity act = host.getActivity();
        final Native boundNative = nativeHandle;
        Object activityTarget = null;
        if (act instanceof Native.ActivityCallbacks) {
            final Native.ActivityCallbacks target = (Native.ActivityCallbacks) act;
            activityTarget = new Native.ActivityCallbacks() {
                @Override
                public void onClientDisconnected() {
                    handler.post(() -> {
                        if (nativeHandle == boundNative && boundNative.isSessionAlive()) {
                            target.onClientDisconnected();
                        }
                    });
                }

                @Override
                public void onDisplayError(int error) {
                    target.onDisplayError(error);
                }

                @Override
                public void onPointerConstraintChanged(boolean active) {
                    handler.post(() -> {
                        if (nativeHandle == boundNative && boundNative.isSessionAlive()) {
                            target.onPointerConstraintChanged(active);
                        }
                    });
                }
            };
        }
        nativeHandle.start(surface, sc, clipboard, activityTarget);
        if (sessionService != null && boundSocketPath != null) {
            sessionService.markSessionStarted(boundSocketPath);
        }
        if (act.hasWindowFocus()) {
            nativeHandle.setFocused(true);
        }
        connectedW = vw;
        connectedH = vh;
        lastReconnectTimeMs = SystemClock.uptimeMillis();
        host.onNativeSessionStarted(nativeHandle);
    }

    public void cancelPendingReconnect() {
        if (pendingReconnect != null) {
            handler.removeCallbacks(pendingReconnect);
            pendingReconnect = null;
        }
    }

    public void detachNativeSurface() {
        cancelPendingReconnect();
        if (nativeHandle != null) {
            nativeHandle.detachSurface();
        }
        connectedW = 0;
        connectedH = 0;
    }

    public void stopDisplaySession() {
        cancelPendingReconnect();
        if (nativeHandle != null) {
            host.onNativeSessionStopped(nativeHandle);
            nativeHandle.stop();
        }
        connectedW = 0;
        connectedH = 0;
    }

    public void scheduleReconnect(SurfaceHolder holder) {
        if (host.isDisplayFailed() || nativeHandle == null) {
            return;
        }
        final Surface surface = holder.getSurface();
        if (surface == null || !surface.isValid()) {
            return;
        }
        cancelPendingReconnect();
        pendingReconnect = () -> {
            pendingReconnect = null;
            reconnectNow(surface);
        };
        if (connectedW == 0 && connectedH == 0) {
            handler.post(pendingReconnect);
        } else {
            handler.postDelayed(pendingReconnect, RECONNECT_DEBOUNCE_MS);
        }
    }

    public void reconnectNow(Surface surface) {
        if (host.isDisplayFailed() || !viewport.isSurfaceReady()
                || nativeHandle == null || surface == null || !surface.isValid()) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (viewport.getViewWidth() == connectedW && viewport.getViewHeight() == connectedH
                && now - lastReconnectTimeMs < RECONNECT_COOLDOWN_MS) {
            return;
        }

        host.onDisplayRotationNeeded();
        host.onBeforeReconnect();
        connectedW = 0;
        connectedH = 0;
        applyConnectionConfig();
        startNative(surface);
        pushRefreshRate();
        host.onAfterReconnect();
    }

    public void syncScreenSizeToSurface() {
        SurfaceView sv = viewport.getSurfaceView();
        if (!viewport.isSurfaceReady() || nativeHandle == null || sv == null) {
            return;
        }
        int width = sv.getWidth();
        int height = sv.getHeight();
        if (width <= 0 || height <= 0
                || (width == viewport.getViewWidth() && height == viewport.getViewHeight())) {
            return;
        }
        viewport.setViewSize(width, height);
        nativeHandle.setScreenSize(width, height);
        host.onDisplayRotationNeeded();
        host.onTouchpadBoundsUpdate();
        scheduleReconnect(sv.getHolder());
    }

    public void pushRefreshRate() {
        Display d = host.getActivity().getDisplay();
        if (d != null && nativeHandle != null) {
            nativeHandle.setRefreshRate(d.getRefreshRate());
        }
    }

    public void syncOplusRefreshRatePolicy(boolean immersiveActive, boolean resumed, boolean hasFocus) {
        Activity act = host.getActivity();
        boolean want = immersiveActive && resumed && hasFocus
                && store.isOplusRefreshRateLockEnabled();
        if (want) {
            OplusRefreshRateLease.acquire(act);
            setPreferredMaxRefreshRate(true);
        } else {
            OplusRefreshRateLease.release(act);
            setPreferredMaxRefreshRate(false);
        }
    }

    private void setPreferredMaxRefreshRate(boolean enable) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return;
        }
        Activity act = host.getActivity();
        Window window = act.getWindow();
        if (window == null) {
            return;
        }
        WindowManager.LayoutParams lp = window.getAttributes();
        int targetModeId = 0;
        if (enable) {
            Display display = act.getWindowManager().getDefaultDisplay();
            if (display != null) {
                Display.Mode current = display.getMode();
                float bestRate = current != null ? current.getRefreshRate() : 0f;
                int bestId = 0;
                for (Display.Mode m : display.getSupportedModes()) {
                    if (current != null
                            && (m.getPhysicalWidth() != current.getPhysicalWidth()
                                || m.getPhysicalHeight() != current.getPhysicalHeight())) {
                        continue;
                    }
                    if (m.getRefreshRate() > bestRate) {
                        bestRate = m.getRefreshRate();
                        bestId = m.getModeId();
                    }
                }
                if (bestId != 0) {
                    targetModeId = bestId;
                } else if (current != null) {
                    targetModeId = current.getModeId();
                }
            }
        }
        if (lp.preferredDisplayModeId != targetModeId) {
            lp.preferredDisplayModeId = targetModeId;
            window.setAttributes(lp);
        }
    }
}
