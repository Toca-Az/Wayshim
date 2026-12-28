package com.wayshim.consumer

import android.view.KeyEvent

/**
 * Turns an Android key into the evdev code the desktop expects.
 *
 * Pure: it reads only the two numbers a key event carries, so the whole
 * resolution order can be unit tested on the JVM.
 */
internal object KeyResolver {
    /** linux/input-event-codes.h: KEY_BACK, the browser-back key. */
    const val EVDEV_BROWSER_BACK = 158

    /**
     * @param convertBackToEscape tablet keyboards that report their physical Esc
     *                            as Android Back; only the accessibility path
     *                            asks for this, so plain Android Back elsewhere
     *                            keeps its own meaning
     * @return the evdev code, or -1 when this key has none
     */
    @JvmStatic
    fun resolveEvdevCode(keyCode: Int, scanCode: Int, convertBackToEscape: Boolean): Int {
        if (convertBackToEscape && (keyCode == KeyEvent.KEYCODE_BACK || scanCode == EVDEV_BROWSER_BACK)) {
            val esc = KeyCodeMapper.getScanCode(KeyEvent.KEYCODE_ESCAPE)
            if (esc != -1) return esc
        }
        // Reserved Android keys may carry vendor scan codes that Linux does not
        // recognize, so prefer their explicit evdev mapping.
        if (shouldPreferMappedKey(keyCode)) {
            val mapped = KeyCodeMapper.getScanCode(keyCode)
            if (mapped != -1) return mapped
        }
        if (scanCode != 0) return scanCode
        return KeyCodeMapper.getScanCode(keyCode)
    }

    /** Keys whose vendor scan code is less trustworthy than their mapping. */
    @JvmStatic
    fun shouldPreferMappedKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_META_LEFT ||
            keyCode == KeyEvent.KEYCODE_META_RIGHT ||
            keyCode == KeyEvent.KEYCODE_SEARCH ||
            keyCode == KeyEvent.KEYCODE_ASSIST ||
            (keyCode in KeyEvent.KEYCODE_F13..KeyEvent.KEYCODE_F24)
}
