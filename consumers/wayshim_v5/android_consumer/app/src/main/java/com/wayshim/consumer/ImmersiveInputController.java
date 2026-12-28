package com.wayshim.consumer;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.widget.Toast;

/**
 * Owns immersive input: which source is configured, which one is running, and
 * driving the Root Native Input Pipeline as the sole Path A implementation.
 */
final class ImmersiveInputController {
    interface Listener {
        void onImmersiveStateChanged(boolean active);
        void onNativePipelineStartFailed(ImmersiveInputSource source);
    }

    interface Clock {
        long uptimeMillis();
    }

    /** Whether the app enters immersive mode on its own when it comes back up. */
    static final String KEY_AUTO_ENTER = AppSettingsStore.KEY_IMMERSIVE_AUTO_ENTER;
    private static final int KEY_CODE_LIMIT = 0x300;
    private static final long TOGGLE_SUPPRESS_MS = 2000L;

    private final Context ctx;
    private final Listener listener;
    private final Clock clock;
    private final SharedPreferences testPrefs;
    private final java.util.function.BooleanSupplier testNativeStarter;

    private ImmersiveInputSource runningSource = ImmersiveInputSource.DIRECT_EVENT_NODES;
    private boolean nativePipelineActive = false;
    private boolean pendingNativeStart = false;
    private boolean testNativeBound = false;
    private Native boundNative;
    private Native.PipelineCallbacks pipelineCallbacks;
    private Runnable onNativePipelineSynced;

    private int suppressedEvdevCode = -1;
    private long suppressedDeadlineMs = 0L;

    ImmersiveInputController(Context context, Listener listener) {
        this.ctx = context;
        this.listener = listener;
        this.clock = SystemClock::uptimeMillis;
        this.testPrefs = null;
        this.testNativeStarter = null;
    }

    ImmersiveInputController(SharedPreferences testPrefs,
                             java.util.function.BooleanSupplier testNativeStarter) {
        this(testPrefs, testNativeStarter, null, SystemClock::uptimeMillis);
    }

    ImmersiveInputController(SharedPreferences testPrefs,
                             java.util.function.BooleanSupplier testNativeStarter,
                             Listener listener,
                             Clock clock) {
        this.ctx = null;
        this.listener = listener;
        this.clock = clock != null ? clock : SystemClock::uptimeMillis;
        this.testPrefs = testPrefs;
        this.testNativeStarter = testNativeStarter;
    }

    void bindNativePipeline(Native.PipelineCallbacks callbacks, Runnable onSynced) {
        this.pipelineCallbacks = callbacks;
        this.onNativePipelineSynced = onSynced;
    }

    boolean isNativePipelineActive() {
        return nativePipelineActive;
    }

    void syncNativePipelineHandle(Native n) {
        this.boundNative = n;
        if (n != null && pendingNativeStart && !nativePipelineActive) {
            pendingNativeStart = false;
            startNativePipeline(source());
        }
    }

    void syncNativeBoundForTest(boolean bound) {
        this.testNativeBound = bound;
        if (bound && pendingNativeStart && !nativePipelineActive) {
            pendingNativeStart = false;
            startNativePipeline(source());
        }
    }

    private boolean isNativeHandleReady() {
        return boundNative != null || (ctx == null && testNativeBound);
    }

    boolean isPendingNativeStart() {
        return pendingNativeStart;
    }

    /**
     * Attempts one automatic entry after the host has focus and a surface.
     * Returns false if the native handle is not yet bound so the host can retry
     * once {@link #syncNativePipelineHandle(Native)} arrives.
     */
    boolean enterAutomatically() {
        SharedPreferences prefs = prefs();
        ImmersiveInputSource current = ImmersiveInputSource.read(prefs);
        boolean autoDefault = current.isLightweightDirect();
        if (!AutomaticImmersiveEntry.enabledFor(
                prefs.getBoolean(AppSettingsStore.KEY_IMMERSIVE_ENABLED, false),
                prefs.getBoolean(KEY_AUTO_ENTER, autoDefault), current)) {
            return true;
        }
        if (!isNativeHandleReady()) {
            pendingNativeStart = true;
            return false;
        }
        pendingNativeStart = false;
        if (nativePipelineActive) {
            return true;
        }
        startNativePipeline(current);
        return true;
    }

    ImmersiveInputSource source() {
        return ImmersiveInputSource.read(prefs());
    }

    boolean isActive() {
        return nativePipelineActive;
    }

    /** Controllers in physical modes are already visible through desktop evdev. */
    boolean usesDirectControllers() {
        return isActive() && runningSource.takesDevices();
    }

    /** Pointers in physical or keyboard+pointer modes are grabbed at evdev level. */
    boolean usesDirectPointers() {
        return isActive() && runningSource.takesPointers();
    }

    // ---- toggle key recognition & tail suppression -----------------------

    String boundKeyName() {
        SharedPreferences p = prefs();
        return KeyCodeMapper.keyName(ctx,
                p.getInt(AppSettingsStore.KEY_IMMERSIVE_KEYCODE, -1),
                boundScanCode());
    }

    int boundScanCode() {
        return LocalShortcuts.resolveImmersiveToggleEvdevCode(prefs());
    }

    static int resolveEventEvdevCode(int keyCode, int scanCode) {
        if (keyCode > 0 && KeyResolver.shouldPreferMappedKey(keyCode)) {
            int mapped = KeyCodeMapper.getScanCode(keyCode);
            if (mapped > 0) {
                return mapped;
            }
        }
        if (scanCode > 0 && scanCode < KEY_CODE_LIMIT) {
            return scanCode;
        }
        return keyCode > 0 ? KeyCodeMapper.getScanCode(keyCode) : -1;
    }

    boolean isBoundToggle(KeyEvent event) {
        if (event == null) {
            return false;
        }
        SharedPreferences p = prefs();
        if (!p.getBoolean(AppSettingsStore.KEY_IMMERSIVE_ENABLED, false)
                && !ImmersiveInputSource.read(p).isLightweightDirect()) {
            return false;
        }
        int boundEvdev = boundScanCode();
        if (boundEvdev <= 0) {
            return false;
        }
        int scan = p.getInt(AppSettingsStore.KEY_IMMERSIVE_SCANCODE, -1);
        int keycode = p.getInt(AppSettingsStore.KEY_IMMERSIVE_KEYCODE, -1);
        if (scan > 0 && event.getScanCode() == scan) {
            return true;
        }
        if (keycode > 0 && event.getKeyCode() == keycode) {
            return true;
        }
        return resolveEventEvdevCode(event.getKeyCode(), event.getScanCode()) == boundEvdev;
    }

    void suppressToggleTail(int evdevCode) {
        if (evdevCode <= 0) {
            suppressedEvdevCode = -1;
            suppressedDeadlineMs = 0L;
            return;
        }
        suppressedEvdevCode = evdevCode;
        suppressedDeadlineMs = clock.uptimeMillis() + TOGGLE_SUPPRESS_MS;
    }

    boolean consumeSuppressedToggle(KeyEvent event) {
        if (event == null) {
            return false;
        }
        return consumeSuppressedToggle(event.getAction(), event.getKeyCode(),
                event.getScanCode(), event.getRepeatCount());
    }

    boolean consumeSuppressedToggle(int action, int keyCode, int scanCode, int repeatCount) {
        if (suppressedEvdevCode <= 0) {
            return false;
        }
        if (clock.uptimeMillis() > suppressedDeadlineMs) {
            suppressedEvdevCode = -1;
            suppressedDeadlineMs = 0L;
            return false;
        }
        int eventEvdev = resolveEventEvdevCode(keyCode, scanCode);
        if (eventEvdev != suppressedEvdevCode) {
            return false;
        }
        if (action == KeyEvent.ACTION_UP) {
            suppressedEvdevCode = -1;
            suppressedDeadlineMs = 0L;
            return true;
        }
        if (action == KeyEvent.ACTION_DOWN) {
            if (repeatCount > 0) {
                return true;
            }
            // Fresh ACTION_DOWN means the previous UP was lost; do not swallow this new press.
            suppressedEvdevCode = -1;
            suppressedDeadlineMs = 0L;
            return false;
        }
        return false;
    }

    // ---- key routing -------------------------------------------------------

    boolean handleKey(KeyEvent event) {
        ImmersiveInputSource current = source();
        if (current != runningSource) {
            stop();
            runningSource = current;
        }

        if (!isBoundToggle(event)) {
            return false;
        }
        if (consumeSuppressedToggle(event)) {
            return true;
        }

        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            if (isActive()) {
                int evdev = resolveEventEvdevCode(event.getKeyCode(), event.getScanCode());
                suppressToggleTail(evdev > 0 ? evdev : boundScanCode());
                stopNativePipeline();
            } else {
                startSession(current);
            }
        }
        return true;
    }

    private void startSession(ImmersiveInputSource source) {
        if (!isNativeHandleReady()) {
            pendingNativeStart = true;
            return;
        }
        pendingNativeStart = false;
        if (startNativePipeline(source) && ctx != null) {
            Toast.makeText(ctx,
                    ctx.getString(R.string.immersive_entering_mode, sourceLabel(source)),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private boolean startNativePipeline(ImmersiveInputSource source) {
        if (nativePipelineActive) {
            return true;
        }
        Native n = boundNative;
        if (n == null && !(ctx == null && testNativeBound)) {
            if (listener != null) {
                listener.onNativePipelineStartFailed(source);
            }
            return false;
        }
        boolean grabTouch = source.takesDevices();
        boolean grabPointer = source.takesPointers();
        boolean grabKeyboard = source.takesPointers();
        SharedPreferences p = prefs();
        boolean emaEnabled = p.getBoolean(AppSettingsStore.KEY_POINTER_ACCEL, false);
        float emaAlpha = 0.5f;

        if (n != null && pipelineCallbacks != null) {
            n.setPipelineTarget(pipelineCallbacks);
        }
        boolean started = (testNativeStarter != null)
                ? testNativeStarter.getAsBoolean()
                : n.startNativeInputPipeline(grabTouch, grabPointer, grabKeyboard, emaEnabled, emaAlpha);
        if (!started) {
            pendingNativeStart = false;
            nativePipelineActive = false;
            if (n != null) {
                n.setPipelineTarget(null);
            }
            if (listener != null) {
                listener.onNativePipelineStartFailed(source);
            }
            return false;
        }
        runningSource = source;
        nativePipelineActive = true;
        if (n != null) {
            n.setInputTarget(true);
        }
        if (onNativePipelineSynced != null) {
            onNativePipelineSynced.run();
        }
        if (listener != null) {
            listener.onImmersiveStateChanged(true);
        }
        return true;
    }

    void stopNativePipeline() {
        pendingNativeStart = false;
        if (!nativePipelineActive) {
            return;
        }
        nativePipelineActive = false;
        Native n = boundNative;
        if (n != null) {
            n.setInputTarget(false);
            n.stopNativeInputPipeline();
            n.setPipelineTarget(null);
        }
        if (listener != null) {
            listener.onImmersiveStateChanged(false);
        }
    }

    private String sourceLabel(ImmersiveInputSource source) {
        String[] names = ctx.getResources().getStringArray(R.array.immersive_source_options);
        int index = source.menuIndex();
        return index < names.length ? names[index] : source.preferenceValue;
    }

    void stop() {
        stopNativePipeline();
    }

    private SharedPreferences prefs() {
        return testPrefs != null ? testPrefs : AppSettingsStore.prefs(ctx);
    }
}
