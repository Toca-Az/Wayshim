package com.wayshim.consumer;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

public class MainActivity extends Activity
        implements SurfaceHolder.Callback, Native.ActivityCallbacks {
    private static final String TAG = "Wayshim";

    private SurfaceView surfaceView;
    private boolean displayFailed;
    private AppSettingsStore settingsStore;
    private DisplaySessionController sessionController;
    private final DisplayViewport viewport = new DisplayViewport();
    private final MainActivityMediaHelper mMediaHelper = new MainActivityMediaHelper();
    private final MainActivityOverlayHelper mOverlayHelper = new MainActivityOverlayHelper(
            new MainActivityOverlayHelper.Host() {
                @Override public Activity getActivity() { return MainActivity.this; }
                @Override public Native getNative() { return MainActivity.this.getNative(); }
                @Override public Clipboard getClipboard() { return MainActivity.this.getClipboard(); }
                @Override public AppSettingsStore getSettingsStore() { return settingsStore; }
                @Override public DisplaySessionController getSessionController() { return sessionController; }
                @Override public InputBridgeController getInputBridge() { return inputBridge; }
                @Override public CapturedPointerController getPointerController() { return pointerController; }
                @Override public KeyInputDispatcher getKeyDispatcher() { return keyDispatcher; }
                @Override public DisplayViewport getViewport() { return viewport; }
                @Override public void relayout() { MainActivity.this.relayout(); }
                @Override public boolean onActivityTouchEvent(MotionEvent event) {
                    return MainActivity.this.onTouchEvent(event);
                }
                @Override public boolean onActivityGenericMotionEvent(MotionEvent event) {
                    return MainActivity.this.onGenericMotionEvent(event);
                }
                @Override public void stopDisplaySession() { MainActivity.this.stopDisplaySession(); }
            });
    static final String EXTRA_SOCKET_PATH = "socket_path";
    static final String EXTRA_WINDOW_NAME = "window_name";
    static final String EXTRA_CONTAINER_ID = "container_id";

    private Native getNative() {
        return sessionController != null ? sessionController.getNative() : null;
    }

    private Clipboard getClipboard() {
        return sessionController != null ? sessionController.getClipboard() : null;
    }

    // Title shown in recents / freeform (setTaskDescription); default "wayshim".
    private String mWindowName = "wayshim";
    // Live windows keyed by their resolved socket path, so a launch that targets a
    // socket already on screen can focus that window instead of opening a duplicate.
    // Only touched on the main thread (onCreate / onResume / onDestroy).
    private static final java.util.Map<String, MainActivity> sWindowsBySocket =
            new java.util.HashMap<>();
    // The socket path this window is currently registered under in sWindowsBySocket.
    private String mRegisteredSocket = null;
    private FrameLayout mRoot;    // content root, host of the HUD overlay
    private CapturedPointerController pointerController;
    private InputBridgeController inputBridge;
    private KeyInputDispatcher keyDispatcher;

    // Immersive mode: Root Native Input Pipeline is the sole Path A implementation.
    private ImmersiveInputController immersive;
    private HudTouchEventAssembler hudTouchAssembler;
    private long hudLayoutVersion = 1L;
    private boolean immersiveActive = false;
    private boolean mResumed = false;
    // Cached display rotation. A grabbed touchscreen reports in the panel's own
    // fixed frame, so the rotation has to be undone before its coordinates mean
    // anything on screen; reading it per contact would be wasteful.
    private int displayRotation = Surface.ROTATION_0;

    static {
        // libwayshim_consumer.so is loaded by CameraServices (App) and WayshimRootHost (su).
    }
    // Forwards the current display refresh rate to the compositor
    // its RenderLoop. Re-fires on every onDisplayChanged (e.g. 60/90/120 switch).
    private final DisplayManager.DisplayListener displayListener =
        new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int displayId) {}
            @Override public void onDisplayRemoved(int displayId) {}
            @Override public void onDisplayChanged(int displayId) {
                Display d = getDisplay();
                if (d != null && d.getDisplayId() == displayId) {
                    if (sessionController != null) sessionController.pushRefreshRate();
                    updateDisplayRotation();
                }
            }
        };

    /** Keep the cached rotation current; see {@link #displayRotation}. */
    private void updateDisplayRotation() {
        Display d = getDisplay();
        if (d != null)
            displayRotation = d.getRotation();
    }

    // Called from native on_fallback (display transport dropped). Always
    // enqueue the UI work: this can be called inline from push_input_event while a
    // sender holds input_lock, and cancelAll sends back through that same lock.
    public void onFallback(){
        Log.w(TAG, "display transport fallback");
        lifecycleHandler.post(() -> {
            // The producer connection is gone: every consumer var regresses to 0.
            // The producer resends the current value once it reconnects.
            releaseAllForwardedKeys();
            inputBridge.releaseAllMouseButtons();
            inputBridge.releaseScreenTouches();
            inputBridge.tabletBridge.resetIdentitySession();
            pointerController.resetCaptureMouseForced();
            if (mRoot != null)
                mRoot.post(pointerController::syncPointerCapture);
        });
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            lifecycleHandler.removeCallbacks(delayedFocusStop);
            scheduleAutomaticImmersiveEntry();
            Native n = getNative();
            if (n != null) {
                n.setFocused(true);
                if (immersive != null && immersive.isNativePipelineActive()) {
                    n.setInputTarget(true);
                    syncNativeHudAndViewport();
                }
            }
            // Automatic immersive entry can happen from onResume() before the
            // window has received its first focus callback. Sync the policy
            // lease (and preferred display mode) whenever focus/resumed state settles.
            syncOplusRefreshRatePolicy();
        } else if (immersive != null && mResumed
                && !immersive.source().isLightweightDirect()) {
            // Focus can flicker during a SurfaceView/display transition. Give the
            // window a short chance to regain focus before releasing input; a real
            // pause still tears the session down in onPause().
            // Keyboard-only mode leaves the touchscreen free and stays active across
            // SystemUI brightness/volume overlays while the activity remains resumed.
            Log.i(TAG, "window focus lost; delaying immersive stop");
            lifecycleHandler.removeCallbacks(delayedFocusStop);
            lifecycleHandler.postDelayed(delayedFocusStop, FOCUS_STOP_DELAY_MS);
        }
        if (!hasFocus) {
            Native n = getNative();
            if (n != null) {
                if (immersive != null && immersive.isNativePipelineActive()) {
                    n.setInputTarget(false);
                }
                n.setFocused(false);
            }
            if (hudTouchAssembler != null) {
                hudTouchAssembler.cancelAllLocal();
            }
            inputBridge.tabletBridge.cancelAll(SystemClock.uptimeMillis());
            inputBridge.releaseAllMouseButtons();
        }
        Clipboard cb = getClipboard();
        if (hasFocus && cb != null) {
            cb.pushClipboard();
        }
        if (mRoot != null) {
            if (hasFocus)
                mRoot.post(pointerController::syncPointerCapture);
            else
                pointerController.releasePointerCapture(false);
        }
    }

    public void onDisplayError(int error) {
        lifecycleHandler.post(() -> {
            if (displayFailed || isFinishing() || isDestroyed())
                return;
            displayFailed = true;
            mOverlayHelper.showDisplayErrorDialog(error);
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (sessionController != null && sessionController.applyContainerIntent(intent)) {
            sessionController.switchSessionIfNeeded();
        }
    }

    private void detachNativeSurface() {
        inputBridge.tabletBridge.cancelAll(SystemClock.uptimeMillis());
        if (hudTouchAssembler != null) {
            hudTouchAssembler.cancelAllLocal();
        }
        if (sessionController != null) {
            sessionController.detachNativeSurface();
        }
        inputBridge.tabletBridge.resetIdentitySession();
    }

    private void stopDisplaySession() {
        inputBridge.tabletBridge.cancelAll(SystemClock.uptimeMillis());
        if (hudTouchAssembler != null) {
            hudTouchAssembler.cancelAllLocal();
        }
        if (sessionController != null) {
            sessionController.stopDisplaySession();
        }
        inputBridge.tabletBridge.resetIdentitySession();
    }

    private final Handler lifecycleHandler = new Handler(Looper.getMainLooper());
    private static final long FOCUS_STOP_DELAY_MS = 750L;
    private static final long SURFACE_STOP_DELAY_MS = 750L;
    private final AutomaticImmersiveEntry automaticImmersive = new AutomaticImmersiveEntry();
    private final Runnable automaticImmersiveEntry = this::tryAutomaticImmersiveEntry;

    private void armAutomaticImmersiveEntry() {
        automaticImmersive.arm(android.os.SystemClock.uptimeMillis());
        scheduleAutomaticImmersiveEntry();
    }

    private void scheduleAutomaticImmersiveEntry() {
        lifecycleHandler.removeCallbacks(automaticImmersiveEntry);
        if (automaticImmersive.canAttempt(mResumed, viewport.isSurfaceReady(), hasWindowFocus()))
            lifecycleHandler.post(automaticImmersiveEntry);
    }

    private void tryAutomaticImmersiveEntry() {
        if (!automaticImmersive.canAttempt(mResumed, viewport.isSurfaceReady(), hasWindowFocus())
                || immersive == null)
            return;
        boolean completed = immersive.enterAutomatically();
        if (automaticImmersive.retry(completed, android.os.SystemClock.uptimeMillis()))
            lifecycleHandler.postDelayed(automaticImmersiveEntry, 500L);
        else if (!completed)
            Log.w(TAG, "automatic immersive entry: input did not become ready");
    }

    private final Runnable delayedFocusStop = () -> {
        if (!hasWindowFocus() && mResumed && immersive != null) {
            Log.i(TAG, "focus remained lost; stopping immersive input");
            if (immersive.isActive())
                armAutomaticImmersiveEntry();
            stopImmersiveAndReleaseInput();
        }
    };
    private final Runnable delayedSurfaceStop = () -> {
        if (!viewport.isSurfaceReady() && mResumed && immersive != null) {
            Log.i(TAG, "surface remained unavailable; stopping immersive input");
            if (immersive.isActive())
                armAutomaticImmersiveEntry();
            stopImmersiveAndReleaseInput();
        }
    };

    // (Re)register this window under its current socket in sWindowsBySocket. A
    // window with no Intent override resolves its socket from the saved pref, which
    // the user can change in Settings, so re-key whenever it may have moved.
    private void registerWindow() {
        if (sessionController == null) return;
        String sock = sessionController.resolveSocketPath();
        if (sock.equals(mRegisteredSocket)) return;
        if (mRegisteredSocket != null)
            sWindowsBySocket.remove(mRegisteredSocket, this);
        sWindowsBySocket.put(sock, this);
        mRegisteredSocket = sock;
    }

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LocaleHelper.wrap(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        settingsStore = AppSettingsStore.from(this);
        sessionController = new DisplaySessionController(new DisplaySessionController.Host() {
            @Override public Activity getActivity() { return MainActivity.this; }
            @Override public boolean isSecondaryWindow() { return MainActivity.this instanceof SecondaryActivity; }
            @Override public boolean isDisplayFailed() { return displayFailed; }
            @Override public void onDisplayRotationNeeded() { updateDisplayRotation(); }
            @Override public void onBeforeReconnect() {
                pointerController.ensurePointerPosition();
                applyCameraState();
                releaseScreenTouches();
                inputBridge.tabletBridge.resetIdentitySession();
            }
            @Override public void onAfterReconnect() {
                applyMicState();
                applyAudioLatency();
                applyAudioKeepalive();
            }
            @Override public void onTouchpadBoundsUpdate() { inputBridge.updateTouchpadBounds(null); }
            @Override public void onWindowRegistrationNeeded() { registerWindow(); }
            @Override public void onNativeSessionStarted(Native n) {
                if (immersive != null) {
                    immersive.syncNativePipelineHandle(n);
                    if (immersive.isNativePipelineActive() && n != null) {
                        n.setPipelineTarget(pipelineCallbacks);
                        if (hasWindowFocus()) {
                            n.setInputTarget(true);
                            syncNativeHudAndViewport();
                            syncNativeInputPrefs();
                        }
                    } else if (n != null) {
                        scheduleAutomaticImmersiveEntry();
                    }
                }
            }
            @Override public void onNativeSessionStopped(Native n) {
                if (n != null && immersive != null && immersive.isNativePipelineActive()) {
                    n.setInputTarget(false);
                }
                if (hudTouchAssembler != null) {
                    hudTouchAssembler.cancelAllLocal();
                }
            }
        }, viewport, settingsStore, lifecycleHandler);

        pointerController = new CapturedPointerController(this, viewport, sessionController, lifecycleHandler);
        inputBridge = new InputBridgeController(viewport, sessionController, pointerController);
        keyDispatcher = new KeyInputDispatcher(
                this, viewport, sessionController, inputBridge, pointerController,
                mOverlayHelper, lifecycleHandler);
        keyDispatcher.setSettingsStore(settingsStore);
        pointerController.attachDependencies(inputBridge, null);

        setupMediaAudio();

        // Apply the launch parameters: socket path (overrides the saved pref) and
        // window name (task title). Read them before anything else so the dedup
        // check below sees this window's target socket.
        Intent launch = getIntent();
        if (launch != null) {
            String sock = launch.getStringExtra(EXTRA_SOCKET_PATH);
            if (sock != null && !sock.trim().isEmpty())
                sessionController.setSocketOverride(sock.trim());
            String name = launch.getStringExtra(EXTRA_WINDOW_NAME);
            if (name != null && !name.trim().isEmpty())
                mWindowName = name.trim();
            sessionController.applyContainerIntent(launch);
        }

        // Skip opening a duplicate: if another live window already targets this
        // socket, bring it to the front and drop this (freshly spawned) task.
        MainActivity existing = sWindowsBySocket.get(sessionController.resolveSocketPath());
        if (existing != null && existing != this && !existing.isFinishing()) {
            ActivityManager am = getSystemService(ActivityManager.class);
            if (am != null) am.moveTaskToFront(existing.getTaskId(), 0);
            finishAndRemoveTask();
            return;
        }

        sessionController.bind();
        setTaskDescription(new ActivityManager.TaskDescription(mWindowName));

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        // Take over inset handling: the IME insets are dispatched to our
        // OnApplyWindowInsetsListener (so we can resize the surface) instead of
        // the system auto-panning the fullscreen window.
        getWindow().setDecorFitsSystemWindows(false);

        mOverlayHelper.buildContentView();
        mRoot = mOverlayHelper.getRoot();
        surfaceView = mOverlayHelper.getSurfaceView();
        surfaceView.getHolder().addCallback(this);

        setupFullscreen();
        setupCursorHiding();

        // ===== 加载触摸板设置 =====
        sessionController.switchSessionIfNeeded();
        inputBridge.initTouchpads(this, settingsStore.raw());
        updateDisplayRotation();
        // Never starts a session by itself: the user has to enable it in Settings
        // and press the key they bound to it.
        immersive = new ImmersiveInputController(this, immersiveListener);
        hudTouchAssembler = new HudTouchEventAssembler(viewport);
        immersive.bindNativePipeline(pipelineCallbacks, () -> {
            syncNativeHudAndViewport();
            syncNativeInputPrefs();
        });
        immersive.syncNativePipelineHandle(getNative());
        settingsStore.registerListener(nativePrefsListener);
        pointerController.setImmersive(immersive);
        keyDispatcher.setImmersive(immersive);

        // Requesting capture before the window is attached is a no-op. The post
        // below covers the initial attach; onWindowFocusChanged() retries after a
        // focus transition (including returning from Settings).
        mRoot.post(pointerController::syncPointerCapture);

        registerWindow();
        mOverlayHelper.ensureBackgroundWhitelistAndGuide(lifecycleHandler);
    }

    private void setupFullscreen() {
        DisplayViewport.setupFullscreen(this);
    }

    private void setupCursorHiding() {
        DisplayViewport.setupCursorHiding(this, surfaceView);
    }

    /**
     * Everything a {@link Touchpad} produces, for either instance: both act on the
     * same cursor and the same remote.
     *
     * emitMotion is the one difference. A captured pad's cursor comes from its
     * relative axes (see processCapturedTouchpadMotionSample), which are reported in
     * screen pixels and do not depend on the pad's own coordinate range, so that
     * instance's recognized motion is dropped rather than applied twice.
     */
    /** Called from the native event thread when the producer sets a consumer var. */
    public void nativeSetConsumerVar(int var, int value) {
        pointerController.onConsumerVar(var, value);
    }

    private void setupMediaAudio() {
        mMediaHelper.setupMediaAudio(this);
    }

    private void requestMediaAudioFocus() {
        mMediaHelper.requestMediaAudioFocus();
    }

    private void abandonMediaAudioFocus() {
        mMediaHelper.abandonMediaAudioFocus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        mResumed = true;

        inputBridge.tabletBridge.registerDeviceListener(this, lifecycleHandler);

        requestMediaAudioFocus();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1003);
        }

        // If the user edited the layout JSON in Settings, rebuild the bar so the
        // change takes effect on return to the desktop.

        // Pick up a Keyboard-floating toggle made in Settings: update the bar's
        // backdrop and re-run the layout so the surface margin tracks the new mode.
        refreshHudOverlay();
        mOverlayHelper.onResumeVirtualKeyboard();
        sessionController.switchSessionIfNeeded();
        sessionController.syncDisplayPreferences();
        relayout();

        setupFullscreen();
        DisplayManager dm = getSystemService(DisplayManager.class);
        if (dm != null)
            dm.registerDisplayListener(displayListener, null);
        updateDisplayRotation();
        // Bring the camera service up (or confirm it disabled) BEFORE nativeStart, so
        // the render thread's do_connect() sees a settled camera_service_is_ready()
        // and registers SERVICE_TYPE_CAMERA on the very first connect rather than a
        // later reconnect. Idempotent, so safe to call on every resume.
        applyCameraState();
        if (viewport.isSurfaceReady()) {
            int width = surfaceView.getWidth();
            int height = surfaceView.getHeight();
            Native n = getNative();
            if (width > 0 && height > 0 && n != null) {
                viewport.setViewSize(width, height);
                n.setScreenSize(width, height);
            }
            if (sessionController.getConnectedWidth() != viewport.getViewWidth()
                    || sessionController.getConnectedHeight() != viewport.getViewHeight()) {
                sessionController.cancelPendingReconnect();
                sessionController.reconnectNow(surfaceView.getHolder().getSurface());
            }
            sessionController.pushRefreshRate();
            applyMicState();
            applyAudioLatency();
            applyAudioKeepalive();
        }

        // ===== 重新读取触摸板设置 =====
        inputBridge.setTouchpadMode(settingsStore.isTouchpadMode());
        inputBridge.applyTouchpadPrefs(settingsStore.raw());
        syncNativeInputPrefs();
        // A manual Back-key release lasts until the next click or lifecycle
        // transition. Returning from Settings starts a fresh capture session.
        pointerController.clearSuppressed();
        if (mRoot != null)
            mRoot.post(pointerController::syncPointerCapture);

        if (immersive != null) {
            armAutomaticImmersiveEntry();
        }

        // The socket pref may have been edited in Settings; keep our dedup key current.
        registerWindow();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
    }

    @Override
    protected void onPause() {
        super.onPause();
        Log.i(TAG, "onPause: releasing immersive input");
        mResumed = false;
        automaticImmersive.cancel();
        lifecycleHandler.removeCallbacks(automaticImmersiveEntry);
        inputBridge.tabletBridge.cancelAll(SystemClock.uptimeMillis());
        inputBridge.tabletBridge.unregisterDeviceListener();
        lifecycleHandler.removeCallbacks(delayedFocusStop);
        lifecycleHandler.removeCallbacks(delayedSurfaceStop);
        // A session must never outlive the foreground: leaving the input devices
        // grabbed for a window the user has left is how a tablet gets bricked.
        stopImmersiveAndReleaseInput();
        pointerController.releasePointerCapture(false);
    }

    @Override
    public void onTopResumedActivityChanged(boolean isTopResumedActivity) {
        super.onTopResumedActivityChanged(isTopResumedActivity);
        if (isTopResumedActivity) {
            if (immersive != null && !immersive.isActive()) {
                armAutomaticImmersiveEntry();
            }
            return;
        }
        Log.i(TAG, "lost top resumed activity; releasing immersive input");
        automaticImmersive.cancel();
        lifecycleHandler.removeCallbacks(automaticImmersiveEntry);
        lifecycleHandler.removeCallbacks(delayedFocusStop);
        stopImmersiveAndReleaseInput();
        pointerController.releasePointerCapture(false);
    }

    @Override
    protected void onStop() {
        super.onStop();
        // IMEs can pause the activity while remaining visible. Keep the display
        // pipeline alive until the whole window leaves the screen.
        DisplayManager dm = getSystemService(DisplayManager.class);
        if (dm != null)
            dm.unregisterDisplayListener(displayListener);
        detachNativeSurface();
        abandonMediaAudioFocus();
    }

    @Override
    protected void onDestroy() {
        Log.i(TAG, "onDestroy: releasing native and immersive input");
        if (settingsStore != null) settingsStore.unregisterListener(nativePrefsListener);
        if (sessionController != null) sessionController.cancelPendingReconnect();
        lifecycleHandler.removeCallbacks(delayedFocusStop);
        lifecycleHandler.removeCallbacks(delayedSurfaceStop);
        mResumed = false;
        automaticImmersive.cancel();
        lifecycleHandler.removeCallbacks(automaticImmersiveEntry);
        abandonMediaAudioFocus();
        inputBridge.tabletBridge.cancelAll(SystemClock.uptimeMillis());
        inputBridge.tabletBridge.unregisterDeviceListener();
        stopImmersiveAndReleaseInput();
        pointerController.releasePointerCapture(false);
        if (mRegisteredSocket != null) {
            sWindowsBySocket.remove(mRegisteredSocket, this);
            mRegisteredSocket = null;
        }
        // Detach only this Activity's callback reference; wc_core, audio, and camera
        // remain alive in DisplaySessionService for instant hot-restore.
        if (sessionController != null) {
            sessionController.unbind();
        }
        mMediaHelper.resetCameraFlag();
        super.onDestroy();
    }

    private void applyCameraState() {
        String wlSock = sessionController != null ? sessionController.resolveSocketPath() : null;
        mMediaHelper.applyCameraState(this, settingsStore, wlSock);
    }

    private void applyAudioLatency() {
        mMediaHelper.applyAudioLatency(settingsStore, getNative());
    }

    private void applyAudioKeepalive() {
        mMediaHelper.applyAudioKeepalive(settingsStore, getNative());
    }

    private void applyMicState() {
        mMediaHelper.applyMicState(this, settingsStore, getNative());
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        mMediaHelper.onRequestPermissionsResult(this, settingsStore, getNative(),
                requestCode, grantResults);
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        Log.i(TAG, "surfaceChanged: " + width + "x" + height);
        lifecycleHandler.removeCallbacks(delayedSurfaceStop);
        viewport.setViewSize(width, height);
        Native n = getNative();
        if (width > 0 && height > 0 && n != null)
            n.setScreenSize(width, height);
        updateDisplayRotation();
        pointerController.ensurePointerPosition();
        viewport.setSurfaceReady(true);
        if (sessionController != null) {
            sessionController.scheduleReconnect(holder);
        }
        scheduleAutomaticImmersiveEntry();

        // ===== 更新屏幕尺寸并重置平滑状态 =====
        inputBridge.updateTouchpadBounds(null);
        if (mRoot != null) {
            mRoot.post(pointerController::syncPointerCapture);
            if (sessionController != null) {
                mRoot.postDelayed(sessionController::syncScreenSizeToSurface, 500L);
            }
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        Log.i(TAG, "surfaceDestroyed: delaying immersive teardown");
        viewport.setSurfaceReady(false);
        if (mResumed && immersive != null) {
            lifecycleHandler.removeCallbacks(delayedSurfaceStop);
            lifecycleHandler.postDelayed(delayedSurfaceStop, SURFACE_STOP_DELAY_MS);
        } else {
            stopImmersiveAndReleaseInput();
        }
        pointerController.releasePointerCapture(false);
        detachNativeSurface();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        updateDisplayRotation();
        setupFullscreen();
        mOverlayHelper.handleConfigurationChanged();
    }

    @Override
    public void onMultiWindowModeChanged(boolean isInMultiWindowMode,
                                         android.content.res.Configuration newConfig) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig);
        if (!isInMultiWindowMode) {
            setupFullscreen();
        }
        mOverlayHelper.handleMultiWindowModeChanged();
    }

    private void refreshHudOverlay() {
        mOverlayHelper.refreshHudOverlay();
        syncNativeHudAndViewport();
    }

    private void applyHudVisibility() {
        mOverlayHelper.applyHudVisibility();
        syncNativeHudAndViewport();
    }

    private void relayout() {
        viewport.relayout();
        syncNativeHudAndViewport();
    }

    private final Native.PipelineCallbacks pipelineCallbacks = new Native.PipelineCallbacks() {
        @Override
        public void onHudTouch(int action, int pointerId, float x, float y,
                               int timeMsec, long layoutVersion,
                               int pointerSeq, long streamGeneration) {
            lifecycleHandler.post(() -> {
                if (hudTouchAssembler != null) {
                    hudTouchAssembler.onHudTouch(
                            action, pointerId, x, y, pointerSeq, streamGeneration);
                }
            });
        }

        @Override
        public void onHudCancelAll(long cancelGeneration) {
            lifecycleHandler.post(() -> {
                if (hudTouchAssembler != null) {
                    hudTouchAssembler.onHudCancelAll(cancelGeneration);
                }
            });
        }

        @Override
        public void onLocalShortcut(int keycode) {
            int action = LocalShortcuts.actionForEvdevCode(settingsStore.raw(), keycode);
            if (action != LocalShortcuts.ACTION_NONE) {
                keyDispatcher.onLocalShortcut(action);
            }
        }
    };

    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener nativePrefsListener =
            (prefs, key) -> {
                if (key == null) {
                    return;
                }
                if (AppSettingsStore.KEY_POINTER_ACCEL.equals(key)
                        || AppSettingsStore.KEY_IMMERSIVE_ENABLED.equals(key)
                        || AppSettingsStore.KEY_IMMERSIVE_KEYCODE.equals(key)
                        || AppSettingsStore.KEY_IMMERSIVE_SCANCODE.equals(key)
                        || LocalShortcuts.KEY_HUD_TOGGLE_KEYCODE.equals(key)
                        || LocalShortcuts.KEY_HUD_TOGGLE_SCANCODE.equals(key)
                        || LocalShortcuts.KEY_CLIP_UP_KEYCODE.equals(key)
                        || LocalShortcuts.KEY_CLIP_UP_SCANCODE.equals(key)
                        || LocalShortcuts.KEY_CLIP_DOWN_KEYCODE.equals(key)
                        || LocalShortcuts.KEY_CLIP_DOWN_SCANCODE.equals(key)) {
                    syncNativeInputPrefs();
                } else if (AppSettingsStore.KEY_IMMERSIVE_HUD_TOUCH.equals(key)) {
                    syncNativeHudAndViewport();
                }
            };

    private void syncNativeInputPrefs() {
        if (immersive == null || !immersive.isNativePipelineActive()) {
            return;
        }
        Native n = getNative();
        if (n == null) {
            return;
        }
        android.content.SharedPreferences prefs = settingsStore.raw();
        boolean emaEnabled = prefs.getBoolean(AppSettingsStore.KEY_POINTER_ACCEL, false);
        float emaAlpha = 0.5f;
        int[] shortcuts = LocalShortcuts.collectShortcutEvdevCodes(prefs);
        n.updateInputPrefs(emaEnabled, emaAlpha, shortcuts);
    }

    private void syncNativeHudAndViewport() {
        if (immersive == null || !immersive.isNativePipelineActive()) {
            return;
        }
        Native n = getNative();
        if (n == null) {
            return;
        }
        int rotDeg = 0;
        switch (displayRotation) {
            case Surface.ROTATION_90:  rotDeg = 90;  break;
            case Surface.ROTATION_180: rotDeg = 180; break;
            case Surface.ROTATION_270: rotDeg = 270; break;
            default:                   rotDeg = 0;   break;
        }
        float physW = viewport.pointerViewWidth();
        float physH = viewport.pointerViewHeight();
        float vpX = viewport.pointerOriginX();
        float vpY = viewport.pointerOriginY();
        float vpW = physW;
        float vpH = physH;
        if (!viewport.isAutoStretch() && viewport.getCustomWidth() > 0 && viewport.getSurfaceScale() > 0f) {
            vpW = viewport.getCustomWidth() * viewport.getSurfaceScale();
            vpH = viewport.getCustomHeight() * viewport.getSurfaceScale();
        }
        float coreW = viewport.getCustomWidth() > 0 ? viewport.getCustomWidth() : physW;
        float coreH = viewport.getCustomHeight() > 0 ? viewport.getCustomHeight() : physH;
        float[] rects = settingsStore.isImmersiveHudTouch()
                ? mOverlayHelper.exportHudRectsFlat()
                : new float[0];
        n.syncHudLayout(rotDeg, physW, physH, vpX, vpY, vpW, vpH,
                coreW, coreH, viewport.isAutoStretch(), ++hudLayoutVersion, rects);
    }

    private final ImmersiveInputController.Listener immersiveListener =
            new ImmersiveInputController.Listener() {
                @Override
                public void onImmersiveStateChanged(boolean active) {
                    inputBridge.tabletBridge.cancelAll(SystemClock.uptimeMillis());
                    immersiveActive = active;
                    if (active) {
                        automaticImmersive.cancel();
                        lifecycleHandler.removeCallbacks(automaticImmersiveEntry);
                        pointerController.releasePointerCapture(false);
                        syncOplusRefreshRatePolicy();
                    } else {
                        if (hudTouchAssembler != null) {
                            hudTouchAssembler.cancelAllLocal();
                        }
                        syncOplusRefreshRatePolicy();
                        if (mRoot != null) {
                            mRoot.post(pointerController::syncPointerCapture);
                        }
                    }
                }

                @Override
                public void onNativePipelineStartFailed(ImmersiveInputSource source) {
                    Log.e(TAG, "Native input pipeline failed to start for source=" + source);
                    android.widget.Toast.makeText(
                            MainActivity.this,
                            "Native input pipeline failed to start",
                            android.widget.Toast.LENGTH_SHORT).show();
                }
            };

    private void releaseScreenTouches() {
        if (hudTouchAssembler != null) {
            hudTouchAssembler.cancelAllLocal();
        }
        inputBridge.releaseScreenTouches();
    }

    private void stopImmersiveAndReleaseInput() {
        if (immersive != null) immersive.stop();
        // Before the pipeline stops: a key this window forwarded and never saw
        // released has to be lifted, or the desktop holds it until the user
        // presses that key again.
        releaseAllForwardedKeys();
        releaseScreenTouches();
        syncOplusRefreshRatePolicy();
    }

    private void syncOplusRefreshRatePolicy() {
        if (sessionController != null) {
            sessionController.syncOplusRefreshRatePolicy(
                    immersiveActive, mResumed, hasWindowFocus());
        } else {
            OplusRefreshRateLease.release(this);
        }
    }

    // ================================================================
    // Route touchscreen gestures and ordinary (non-captured) mouse events.
    // ================================================================
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        return inputBridge.handleTouchEventFromActivity(event);
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        if (inputBridge.handleGenericMotionEventFromActivity(event)) {
            return true;
        }
        return super.onGenericMotionEvent(event);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        return keyDispatcher.onKeyDown(keyCode, event) || super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        keyDispatcher.onBackPressed();
    }

    private void releaseAllForwardedKeys() {
        keyDispatcher.releaseAllForwardedKeys();
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        return keyDispatcher.onKeyUp(keyCode, event) || super.onKeyUp(keyCode, event);
    }

    public void releaseForwardedKeys() {
        releaseAllForwardedKeys();
    }
}
