package com.wayshim.consumer

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.view.InputDevice
import android.view.KeyEvent

/**
 * Handles keyboard forwarding, per-key Android passthrough policies,
 * local shortcut matching/execution, and Back-key pointer-capture release.
 */
internal class KeyInputDispatcher(
    private val context: Context,
    private val viewport: DisplayViewport,
    private val sessionController: DisplaySessionController,
    private val inputBridge: InputBridgeController,
    private val pointerController: CapturedPointerController,
    private val overlayHelper: MainActivityOverlayHelper,
    private val uiHandler: Handler
) {
    private var settingsStore: AppSettingsStore? = null
    private var immersive: ImmersiveInputController? = null
    private val consumedShortcutKeys = HashSet<Int>()
    private var fnKeyHeld = false

    /** evdev codes this window forwarded through the ordinary path and has not released. */
    private val forwardedKeys = LinkedHashSet<Int>()

    fun setSettingsStore(store: AppSettingsStore?) {
        settingsStore = store
    }

    fun setImmersive(immersive: ImmersiveInputController?) {
        this.immersive = immersive
    }

    private fun prefs(): SharedPreferences =
        settingsStore?.raw() ?: AppSettingsStore.prefs(context)

    fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (handleSourceAwareKey(event)) return true
        if (handleLocalShortcutKey(event)) return true
        if (event.repeatCount > 0) return !shouldPassThroughToAndroid(event)
        if (shouldPassThroughToAndroid(event)) return false
        forwardKeyToLinux(event)
        return true
    }

    fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (handleSourceAwareKey(event)) return true
        if (handleLocalShortcutKey(event)) return true
        if (shouldPassThroughToAndroid(event)) return false
        forwardKeyToLinux(event)
        return true
    }

    fun onBackPressed() {
        val hud = overlayHelper.hudOverlay
        if (hud != null && hud.isEditMode()) {
            hud.requestExit()
            return
        }
        val root = viewport.root
        if (root != null && root.hasPointerCapture()) {
            pointerController.releasePointerCaptureFromBack()
        }
    }

    fun onLocalShortcut(action: Int) {
        uiHandler.post { executeLocalShortcut(action) }
    }

    /**
     * Releases every key this window forwarded and never saw released, in
     * reverse press order so a modifier is lifted after the key it modified.
     */
    fun releaseAllForwardedKeys() {
        if (forwardedKeys.isEmpty()) return
        sessionController.native?.let { nativeHandle ->
            val held = forwardedKeys.toList()
            for (index in held.size - 1 downTo 0) {
                nativeHandle.sendKey(1, held[index])
            }
        }
        forwardedKeys.clear()
        consumedShortcutKeys.clear()
        fnKeyHeld = false
    }

    private fun handleSourceAwareKey(event: KeyEvent): Boolean {
        if (immersive?.handleKey(event) == true) return true
        val controller = event.device
        if (controller != null &&
            (controller.supportsSource(InputDevice.SOURCE_GAMEPAD) ||
                controller.supportsSource(InputDevice.SOURCE_JOYSTICK))
        ) {
            return true
        }
        if (pointerController.handlePointerCaptureBackKey(event)) return true
        return event.keyCode == KeyEvent.KEYCODE_BACK && inputBridge.isMouseKeyEvent(event)
    }

    fun pushClipboardToRemote() = Clipboard.pushWithFeedback(context, sessionController.clipboard)

    fun pullClipboardFromRemote() = Clipboard.pullWithFeedback(context, sessionController.clipboard)

    private fun toggleHudOverlay() {
        val p = prefs()
        val next = !p.getBoolean(KEY_USE_HUD_OVERLAY, true)
        p.edit().putBoolean(KEY_USE_HUD_OVERLAY, next).apply()
        val hud = overlayHelper.hudOverlay
        if (!next && hud != null && hud.isEditMode()) {
            hud.requestExit()
        }
        overlayHelper.applyHudVisibility()
        EditorialUi.showToast(context, if (next) R.string.hud_toggled_on else R.string.hud_toggled_off)
    }

    private fun executeLocalShortcut(action: Int) {
        when (action) {
            LocalShortcuts.ACTION_TOGGLE_HUD -> toggleHudOverlay()
            LocalShortcuts.ACTION_CLIP_UP -> pushClipboardToRemote()
            LocalShortcuts.ACTION_CLIP_DOWN -> pullClipboardFromRemote()
            LocalShortcuts.ACTION_TOGGLE_IMMERSIVE -> {
                immersive?.let { imm ->
                    if (imm.isActive()) {
                        imm.suppressToggleTail(imm.boundScanCode())
                        imm.stopNativePipeline()
                    }
                }
            }
        }
    }

    private fun handleLocalShortcutKey(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        if (LocalShortcuts.isFnKey(keyCode, event.scanCode)) {
            fnKeyHeld = event.action == KeyEvent.ACTION_DOWN
            return false
        }
        if (event.action == KeyEvent.ACTION_UP) {
            if (consumedShortcutKeys.remove(keyCode)) return true
            return LocalShortcuts.matchKeyEvent(prefs(), event, fnKeyHeld) != LocalShortcuts.ACTION_NONE
        }
        val action = LocalShortcuts.matchKeyEvent(prefs(), event, fnKeyHeld)
        if (action == LocalShortcuts.ACTION_NONE) return false
        if (event.repeatCount == 0) {
            consumedShortcutKeys.add(keyCode)
            executeLocalShortcut(action)
        }
        return true
    }

    private fun shouldPassThroughToAndroid(event: KeyEvent): Boolean {
        val evdev = KeyResolver.resolveEvdevCode(event.keyCode, event.scanCode, false)
        return evdev > 0 && KeyboardKeyPolicy.MODE_ANDROID == KeyboardKeyPolicy.getPolicy(prefs(), evdev)
    }

    private fun forwardKeyToLinux(event: KeyEvent): Boolean {
        var evdev = KeyResolver.resolveEvdevCode(event.keyCode, event.scanCode, false)
        if (evdev < 0) return false
        val policy = KeyboardKeyPolicy.getPolicy(prefs(), evdev)
        if (KeyboardKeyPolicy.MODE_ANDROID == policy) return false
        val target = KeyboardKeyPolicy.parseBindTarget(policy)
        if (target > 0) evdev = target
        if (event.action == KeyEvent.ACTION_DOWN) forwardedKeys.add(evdev) else forwardedKeys.remove(evdev)
        sessionController.native?.sendKey(if (event.action == KeyEvent.ACTION_DOWN) 0 else 1, evdev)
        return true
    }

    companion object {
        private const val KEY_USE_HUD_OVERLAY = "use_hud_overlay"
    }
}
