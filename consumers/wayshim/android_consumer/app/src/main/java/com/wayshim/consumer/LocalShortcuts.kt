package com.wayshim.consumer

import android.content.SharedPreferences
import android.view.KeyEvent

/**
 * User-configurable shortcuts (single key or modifier + key) handled locally
 * by the Android consumer (floating HUD toggle, clipboard push/pull) instead of
 * being forwarded to the Wayland desktop.
 */
internal object LocalShortcuts {
    const val ACTION_NONE = 0
    const val ACTION_TOGGLE_HUD = 1
    const val ACTION_CLIP_UP = 2
    const val ACTION_CLIP_DOWN = 3
    const val ACTION_TOGGLE_IMMERSIVE = 4

    const val MOD_CTRL = 1 shl 0
    const val MOD_ALT = 1 shl 1
    const val MOD_SHIFT = 1 shl 2
    const val MOD_META = 1 shl 3
    const val MOD_FN = 1 shl 4

    const val KEY_HUD_TOGGLE_KEYCODE = "hud_toggle_keycode"
    const val KEY_HUD_TOGGLE_SCANCODE = "hud_toggle_scancode"
    const val KEY_HUD_TOGGLE_MODS = "hud_toggle_mods"
    const val KEY_CLIP_UP_KEYCODE = "clip_up_keycode"
    const val KEY_CLIP_UP_SCANCODE = "clip_up_scancode"
    const val KEY_CLIP_UP_MODS = "clip_up_mods"
    const val KEY_CLIP_DOWN_KEYCODE = "clip_down_keycode"
    const val KEY_CLIP_DOWN_SCANCODE = "clip_down_scancode"
    const val KEY_CLIP_DOWN_MODS = "clip_down_mods"

    @JvmStatic
    fun isFnKey(keyCode: Int, scanCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_FUNCTION ||
            keyCode == KeyEvent.KEYCODE_F23 ||
            scanCode == 464 ||
            scanCode == 193

    @JvmStatic
    fun modsFromKeyEvent(event: KeyEvent?, fnHeld: Boolean): Int {
        if (event == null) return if (fnHeld) MOD_FN else 0
        var mods = 0
        if (event.isCtrlPressed) mods = mods or MOD_CTRL
        if (event.isAltPressed) mods = mods or MOD_ALT
        if (event.isShiftPressed) mods = mods or MOD_SHIFT
        if (event.isMetaPressed) mods = mods or MOD_META
        if (fnHeld || event.isFunctionPressed) mods = mods or MOD_FN
        return mods
    }

    @JvmStatic
    fun formatCombo(mods: Int, keyName: String): String {
        if (mods == 0) return keyName
        return buildString {
            if ((mods and MOD_CTRL) != 0) append("Ctrl + ")
            if ((mods and MOD_ALT) != 0) append("Alt + ")
            if ((mods and MOD_SHIFT) != 0) append("Shift + ")
            if ((mods and MOD_META) != 0) append("Super + ")
            if ((mods and MOD_FN) != 0) append("Fn + ")
            append(keyName)
        }
    }

    @JvmStatic
    fun resolveEvdevCode(prefs: SharedPreferences?, keyPref: String, scanPref: String): Int {
        if (prefs == null) return -1
        val scan = prefs.getInt(scanPref, -1)
        if (scan > 0) return scan
        val keycode = prefs.getInt(keyPref, -1)
        if (keycode > 0) {
            val mapped = KeyCodeMapper.getScanCode(keycode)
            if (mapped > 0) return mapped
        }
        return -1
    }

    @JvmStatic
    fun resolveMods(prefs: SharedPreferences?, modsPref: String): Int =
        prefs?.getInt(modsPref, 0) ?: 0

    @JvmStatic
    fun resolveImmersiveToggleEvdevCode(prefs: SharedPreferences?): Int {
        if (prefs == null) return -1
        val enabled = prefs.getBoolean(AppSettingsStore.KEY_IMMERSIVE_ENABLED, false) ||
            ImmersiveInputSource.read(prefs).isLightweightDirect()
        if (!enabled) return -1
        val keycode = prefs.getInt(AppSettingsStore.KEY_IMMERSIVE_KEYCODE, -1)
        val scan = prefs.getInt(AppSettingsStore.KEY_IMMERSIVE_SCANCODE, -1)
        if (keycode > 0 && KeyResolver.shouldPreferMappedKey(keycode)) {
            val mapped = KeyCodeMapper.getScanCode(keycode)
            if (mapped > 0) return mapped
        }
        if (scan > 0) return scan
        return if (keycode > 0) KeyCodeMapper.getScanCode(keycode) else -1
    }

    @JvmStatic
    fun collectShortcutEvdevCodes(prefs: SharedPreferences?): IntArray {
        if (prefs == null) return IntArray(0)
        return intArrayOf(
            resolveImmersiveToggleEvdevCode(prefs),
            resolveEvdevCode(prefs, KEY_HUD_TOGGLE_KEYCODE, KEY_HUD_TOGGLE_SCANCODE),
            resolveEvdevCode(prefs, KEY_CLIP_UP_KEYCODE, KEY_CLIP_UP_SCANCODE),
            resolveEvdevCode(prefs, KEY_CLIP_DOWN_KEYCODE, KEY_CLIP_DOWN_SCANCODE)
        ).filter { it > 0 }.distinct().toIntArray()
    }

    @JvmStatic
    fun actionForEvdevCode(prefs: SharedPreferences?, evdevCode: Int): Int {
        if (prefs == null || evdevCode <= 0) return ACTION_NONE
        return when (evdevCode) {
            resolveImmersiveToggleEvdevCode(prefs) -> ACTION_TOGGLE_IMMERSIVE
            resolveEvdevCode(prefs, KEY_HUD_TOGGLE_KEYCODE, KEY_HUD_TOGGLE_SCANCODE) -> ACTION_TOGGLE_HUD
            resolveEvdevCode(prefs, KEY_CLIP_UP_KEYCODE, KEY_CLIP_UP_SCANCODE) -> ACTION_CLIP_UP
            resolveEvdevCode(prefs, KEY_CLIP_DOWN_KEYCODE, KEY_CLIP_DOWN_SCANCODE) -> ACTION_CLIP_DOWN
            else -> ACTION_NONE
        }
    }

    @JvmStatic
    fun matchKeyEvent(prefs: SharedPreferences?, event: KeyEvent?, fnHeld: Boolean): Int {
        if (prefs == null || event == null) return ACTION_NONE
        return when {
            matchesBinding(prefs, KEY_HUD_TOGGLE_KEYCODE, KEY_HUD_TOGGLE_SCANCODE, KEY_HUD_TOGGLE_MODS, event, fnHeld) ->
                ACTION_TOGGLE_HUD
            matchesBinding(prefs, KEY_CLIP_UP_KEYCODE, KEY_CLIP_UP_SCANCODE, KEY_CLIP_UP_MODS, event, fnHeld) ->
                ACTION_CLIP_UP
            matchesBinding(prefs, KEY_CLIP_DOWN_KEYCODE, KEY_CLIP_DOWN_SCANCODE, KEY_CLIP_DOWN_MODS, event, fnHeld) ->
                ACTION_CLIP_DOWN
            else -> ACTION_NONE
        }
    }

    private fun matchesBinding(
        prefs: SharedPreferences,
        keyPref: String,
        scanPref: String,
        modsPref: String,
        event: KeyEvent,
        fnHeld: Boolean
    ): Boolean {
        val boundKey = prefs.getInt(keyPref, -1)
        val boundScan = prefs.getInt(scanPref, -1)
        if (boundKey <= 0 && boundScan <= 0) return false
        val boundMods = resolveMods(prefs, modsPref)
        val eventMods = modsFromKeyEvent(event, fnHeld)
        if (boundMods == 0 && (KeyEvent.isModifierKey(boundKey) || isFnKey(boundKey, boundScan))) {
            val selfBit = ownModifierBit(event)
            if ((eventMods and selfBit.inv()) != 0) return false
        } else if (eventMods != boundMods) {
            return false
        }
        val eventScan = event.scanCode
        if (boundScan > 0 && eventScan > 0) return boundScan == eventScan
        val eventKey = event.keyCode
        if (boundKey > 0 && eventKey > 0 && boundKey == eventKey) return true
        val resolvedBound = resolveEvdevCode(prefs, keyPref, scanPref)
        val resolvedEvent = if (eventScan > 0) eventScan else KeyCodeMapper.getScanCode(eventKey)
        return resolvedBound > 0 && resolvedEvent > 0 && resolvedBound == resolvedEvent
    }

    private fun ownModifierBit(event: KeyEvent): Int {
        val keyCode = event.keyCode
        if (isFnKey(keyCode, event.scanCode)) return MOD_FN
        return when (keyCode) {
            KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT -> MOD_CTRL
            KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT -> MOD_ALT
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> MOD_SHIFT
            KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT -> MOD_META
            else -> 0
        }
    }
}
