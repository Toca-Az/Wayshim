package com.wayshim.consumer;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.View;

import com.wayshim.consumer.hud.HudOverlayView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Handles keyboard forwarding, per-key Android passthrough policies,
 * local shortcut matching/execution, and Back-key pointer-capture release.
 */
final class KeyInputDispatcher {
    private static final String KEY_USE_HUD_OVERLAY = "use_hud_overlay";

    private final Context context;
    private final DisplayViewport viewport;
    private final DisplaySessionController sessionController;
    private final InputBridgeController inputBridge;
    private final CapturedPointerController pointerController;
    private final MainActivityOverlayHelper overlayHelper;
    private final Handler uiHandler;
    private AppSettingsStore settingsStore;
    private ImmersiveInputController immersive;
    private final HashSet<Integer> consumedShortcutKeys = new HashSet<>();
    private boolean fnKeyHeld = false;

    /**
     * evdev codes this window forwarded through the ordinary path and has not
     * released.
     */
    private final LinkedHashSet<Integer> forwardedKeys = new LinkedHashSet<>();

    KeyInputDispatcher(Context context, DisplayViewport viewport,
                       DisplaySessionController sessionController,
                       InputBridgeController inputBridge,
                       CapturedPointerController pointerController,
                       MainActivityOverlayHelper overlayHelper,
                       Handler uiHandler) {
        this.context = context;
        this.viewport = viewport;
        this.sessionController = sessionController;
        this.inputBridge = inputBridge;
        this.pointerController = pointerController;
        this.overlayHelper = overlayHelper;
        this.uiHandler = uiHandler;
    }

    void setSettingsStore(AppSettingsStore store) {
        this.settingsStore = store;
    }

    void setImmersive(ImmersiveInputController immersive) {
        this.immersive = immersive;
    }

    private SharedPreferences prefs() {
        return settingsStore != null ? settingsStore.raw() : AppSettingsStore.prefs(context);
    }

    boolean onKeyDown(int keyCode, KeyEvent event) {
        if (handleSourceAwareKey(event))
            return true;
        if (handleLocalShortcutKey(event))
            return true;
        if (event.getRepeatCount() > 0)
            return !shouldPassThroughToAndroid(event);

        if (shouldPassThroughToAndroid(event))
            return false;

        forwardKeyToLinux(event);
        return true;
    }

    boolean onKeyUp(int keyCode, KeyEvent event) {
        if (handleSourceAwareKey(event))
            return true;
        if (handleLocalShortcutKey(event))
            return true;
        if (shouldPassThroughToAndroid(event))
            return false;
        forwardKeyToLinux(event);
        return true;
    }

    void onBackPressed() {
        HudOverlayView hud = overlayHelper.getHudOverlay();
        if (hud != null && hud.isEditMode()) {
            hud.requestExit();
            return;
        }
        View root = viewport.getRoot();
        if (root != null && root.hasPointerCapture()) {
            pointerController.releasePointerCaptureFromBack();
        }
    }

    void onLocalShortcut(int action) {
        uiHandler.post(() -> executeLocalShortcut(action));
    }

    /**
     * Releases every key this window forwarded and never saw released, in
     * reverse press order so a modifier is lifted after the key it modified.
     */
    void releaseAllForwardedKeys() {
        if (forwardedKeys.isEmpty())
            return;
        Native nativeHandle = sessionController.getNative();
        if (nativeHandle != null) {
            List<Integer> held = new ArrayList<>(forwardedKeys);
            for (int index = held.size() - 1; index >= 0; index--)
                nativeHandle.sendKey(1, held.get(index));
        }
        forwardedKeys.clear();
        consumedShortcutKeys.clear();
        fnKeyHeld = false;
    }

    private boolean handleSourceAwareKey(KeyEvent event) {
        // First: the immersive toggle is the way out of a session that has taken
        // every input device, so nothing else may consume it.
        if (immersive != null && immersive.handleKey(event))
            return true;
        InputDevice controller = event.getDevice();
        if (controller != null
                && (controller.supportsSource(InputDevice.SOURCE_GAMEPAD)
                    || controller.supportsSource(InputDevice.SOURCE_JOYSTICK)))
            return true; // Desktop reads /dev/input evdev directly; controller buttons/dpad must not become Wayland keys.
        if (pointerController.handlePointerCaptureBackKey(event))
            return true;
        // Mouse Back is already forwarded as BTN_SIDE from the MotionEvent path.
        // Swallow Android's duplicate KEYCODE_BACK so it does not release capture.
        return event.getKeyCode() == KeyEvent.KEYCODE_BACK && inputBridge.isMouseKeyEvent(event);
    }

    void pushClipboardToRemote() {
        Clipboard.pushWithFeedback(context, sessionController.getClipboard());
    }

    void pullClipboardFromRemote() {
        Clipboard.pullWithFeedback(context, sessionController.getClipboard());
    }

    private void toggleHudOverlay() {
        SharedPreferences p = prefs();
        boolean next = !p.getBoolean(KEY_USE_HUD_OVERLAY, true);
        p.edit().putBoolean(KEY_USE_HUD_OVERLAY, next).apply();
        HudOverlayView hud = overlayHelper.getHudOverlay();
        if (!next && hud != null && hud.isEditMode()) {
            hud.requestExit();
        }
        overlayHelper.applyHudVisibility();
        EditorialUi.showToast(context,
                next ? R.string.hud_toggled_on : R.string.hud_toggled_off);
    }

    private void executeLocalShortcut(int action) {
        switch (action) {
            case LocalShortcuts.ACTION_TOGGLE_HUD:
                toggleHudOverlay();
                break;
            case LocalShortcuts.ACTION_CLIP_UP:
                pushClipboardToRemote();
                break;
            case LocalShortcuts.ACTION_CLIP_DOWN:
                pullClipboardFromRemote();
                break;
            case LocalShortcuts.ACTION_TOGGLE_IMMERSIVE:
                if (immersive != null && immersive.isActive()) {
                    immersive.suppressToggleTail(immersive.boundScanCode());
                    immersive.stopNativePipeline();
                }
                break;
            default:
                break;
        }
    }

    private boolean handleLocalShortcutKey(KeyEvent event) {
        int keyCode = event.getKeyCode();
        if (LocalShortcuts.isFnKey(keyCode, event.getScanCode())) {
            fnKeyHeld = event.getAction() == KeyEvent.ACTION_DOWN;
            return false;
        }
        if (event.getAction() == KeyEvent.ACTION_UP) {
            if (consumedShortcutKeys.remove(keyCode))
                return true;
            return LocalShortcuts.matchKeyEvent(
                    prefs(), event, fnKeyHeld)
                    != LocalShortcuts.ACTION_NONE;
        }
        int action = LocalShortcuts.matchKeyEvent(prefs(), event, fnKeyHeld);
        if (action == LocalShortcuts.ACTION_NONE)
            return false;
        if (event.getRepeatCount() == 0) {
            consumedShortcutKeys.add(keyCode);
            executeLocalShortcut(action);
        }
        return true;
    }

    private boolean shouldPassThroughToAndroid(KeyEvent event) {
        int evdev = KeyResolver.resolveEvdevCode(event.getKeyCode(), event.getScanCode(), false);
        if (evdev <= 0)
            return false;
        return KeyboardKeyPolicy.MODE_ANDROID.equals(
                KeyboardKeyPolicy.getPolicy(prefs(), evdev));
    }

    private boolean forwardKeyToLinux(KeyEvent event) {
        int evdev = KeyResolver.resolveEvdevCode(event.getKeyCode(), event.getScanCode(), false);
        if (evdev < 0)
            return false;
        String policy = KeyboardKeyPolicy.getPolicy(prefs(), evdev);
        if (KeyboardKeyPolicy.MODE_ANDROID.equals(policy))
            return false;
        int target = KeyboardKeyPolicy.parseBindTarget(policy);
        if (target > 0)
            evdev = target;
        if (event.getAction() == KeyEvent.ACTION_DOWN)
            forwardedKeys.add(evdev);
        else
            forwardedKeys.remove(evdev);
        Native nativeHandle = sessionController.getNative();
        if (nativeHandle != null) {
            nativeHandle.sendKey(event.getAction() == KeyEvent.ACTION_DOWN ? 0 : 1, evdev);
        }
        return true;
    }
}
