package com.wayshim.consumer

import android.content.Context
import android.view.KeyEvent

object KeyCodeMapper {
    private val MAP = hashMapOf(
        // A-Z
        KeyEvent.KEYCODE_A to 30,
        KeyEvent.KEYCODE_B to 48,
        KeyEvent.KEYCODE_C to 46,
        KeyEvent.KEYCODE_D to 32,
        KeyEvent.KEYCODE_E to 18,
        KeyEvent.KEYCODE_F to 33,
        KeyEvent.KEYCODE_G to 34,
        KeyEvent.KEYCODE_H to 35,
        KeyEvent.KEYCODE_I to 23,
        KeyEvent.KEYCODE_J to 36,
        KeyEvent.KEYCODE_K to 37,
        KeyEvent.KEYCODE_L to 38,
        KeyEvent.KEYCODE_M to 50,
        KeyEvent.KEYCODE_N to 49,
        KeyEvent.KEYCODE_O to 24,
        KeyEvent.KEYCODE_P to 25,
        KeyEvent.KEYCODE_Q to 16,
        KeyEvent.KEYCODE_R to 19,
        KeyEvent.KEYCODE_S to 31,
        KeyEvent.KEYCODE_T to 20,
        KeyEvent.KEYCODE_U to 22,
        KeyEvent.KEYCODE_V to 47,
        KeyEvent.KEYCODE_W to 17,
        KeyEvent.KEYCODE_X to 45,
        KeyEvent.KEYCODE_Y to 21,
        KeyEvent.KEYCODE_Z to 44,
        // 0-9
        KeyEvent.KEYCODE_0 to 11,
        KeyEvent.KEYCODE_1 to 2,
        KeyEvent.KEYCODE_2 to 3,
        KeyEvent.KEYCODE_3 to 4,
        KeyEvent.KEYCODE_4 to 5,
        KeyEvent.KEYCODE_5 to 6,
        KeyEvent.KEYCODE_6 to 7,
        KeyEvent.KEYCODE_7 to 8,
        KeyEvent.KEYCODE_8 to 9,
        KeyEvent.KEYCODE_9 to 10,
        // Symbols
        KeyEvent.KEYCODE_MINUS to 12,
        KeyEvent.KEYCODE_EQUALS to 13,
        KeyEvent.KEYCODE_LEFT_BRACKET to 26,
        KeyEvent.KEYCODE_RIGHT_BRACKET to 27,
        KeyEvent.KEYCODE_BACKSLASH to 43,
        KeyEvent.KEYCODE_SEMICOLON to 39,
        KeyEvent.KEYCODE_APOSTROPHE to 40,
        KeyEvent.KEYCODE_COMMA to 51,
        KeyEvent.KEYCODE_PERIOD to 52,
        KeyEvent.KEYCODE_SLASH to 53,
        KeyEvent.KEYCODE_GRAVE to 41,
        // Function / Modifiers
        KeyEvent.KEYCODE_SPACE to 57,
        KeyEvent.KEYCODE_ENTER to 28,
        KeyEvent.KEYCODE_DEL to 14,
        KeyEvent.KEYCODE_FORWARD_DEL to 111,
        KeyEvent.KEYCODE_TAB to 15,
        KeyEvent.KEYCODE_ESCAPE to 1,
        KeyEvent.KEYCODE_SHIFT_LEFT to 42,
        KeyEvent.KEYCODE_SHIFT_RIGHT to 54,
        KeyEvent.KEYCODE_CTRL_LEFT to 29,
        KeyEvent.KEYCODE_CTRL_RIGHT to 97,
        KeyEvent.KEYCODE_ALT_LEFT to 56,
        KeyEvent.KEYCODE_ALT_RIGHT to 100,
        KeyEvent.KEYCODE_META_LEFT to 125,
        KeyEvent.KEYCODE_META_RIGHT to 126,
        KeyEvent.KEYCODE_SEARCH to 125,
        KeyEvent.KEYCODE_ASSIST to 125,
        KeyEvent.KEYCODE_CAPS_LOCK to 58,
        // D-pad
        KeyEvent.KEYCODE_DPAD_UP to 103,
        KeyEvent.KEYCODE_DPAD_DOWN to 108,
        KeyEvent.KEYCODE_DPAD_LEFT to 105,
        KeyEvent.KEYCODE_DPAD_RIGHT to 106,
        // F1-F24
        KeyEvent.KEYCODE_F1 to 59,
        KeyEvent.KEYCODE_F2 to 60,
        KeyEvent.KEYCODE_F3 to 61,
        KeyEvent.KEYCODE_F4 to 62,
        KeyEvent.KEYCODE_F5 to 63,
        KeyEvent.KEYCODE_F6 to 64,
        KeyEvent.KEYCODE_F7 to 65,
        KeyEvent.KEYCODE_F8 to 66,
        KeyEvent.KEYCODE_F9 to 67,
        KeyEvent.KEYCODE_F10 to 68,
        KeyEvent.KEYCODE_F11 to 87,
        KeyEvent.KEYCODE_F12 to 88,
        KeyEvent.KEYCODE_F13 to 183,
        KeyEvent.KEYCODE_F14 to 184,
        KeyEvent.KEYCODE_F15 to 185,
        KeyEvent.KEYCODE_F16 to 186,
        KeyEvent.KEYCODE_F17 to 187,
        KeyEvent.KEYCODE_F18 to 188,
        KeyEvent.KEYCODE_F19 to 189,
        KeyEvent.KEYCODE_F20 to 190,
        KeyEvent.KEYCODE_F21 to 191,
        KeyEvent.KEYCODE_F22 to 192,
        KeyEvent.KEYCODE_F23 to 193,
        KeyEvent.KEYCODE_F24 to 194,
        // Nav / System
        KeyEvent.KEYCODE_MOVE_HOME to 102,
        KeyEvent.KEYCODE_MOVE_END to 107,
        KeyEvent.KEYCODE_PAGE_UP to 104,
        KeyEvent.KEYCODE_PAGE_DOWN to 109,
        KeyEvent.KEYCODE_INSERT to 110,
        KeyEvent.KEYCODE_SYSRQ to 99,
        KeyEvent.KEYCODE_SCROLL_LOCK to 70,
        KeyEvent.KEYCODE_BREAK to 119,
        KeyEvent.KEYCODE_MENU to 139,
        KeyEvent.KEYCODE_FUNCTION to 464,
        // Media / Brightness fallback
        KeyEvent.KEYCODE_VOLUME_MUTE to 113,
        KeyEvent.KEYCODE_VOLUME_DOWN to 114,
        KeyEvent.KEYCODE_VOLUME_UP to 115,
        KeyEvent.KEYCODE_MEDIA_NEXT to 163,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE to 164,
        KeyEvent.KEYCODE_MEDIA_PREVIOUS to 165,
        KeyEvent.KEYCODE_MEDIA_STOP to 166,
        KeyEvent.KEYCODE_BRIGHTNESS_DOWN to 224,
        KeyEvent.KEYCODE_BRIGHTNESS_UP to 225
    )

    private val NAME_RES = hashMapOf(
        KeyEvent.KEYCODE_VOLUME_UP to R.string.key_volume_up,
        KeyEvent.KEYCODE_VOLUME_DOWN to R.string.key_volume_down,
        KeyEvent.KEYCODE_VOLUME_MUTE to R.string.key_volume_mute,
        KeyEvent.KEYCODE_POWER to R.string.key_power,
        KeyEvent.KEYCODE_CAMERA to R.string.key_camera,
        KeyEvent.KEYCODE_HEADSETHOOK to R.string.key_headset_hook,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE to R.string.key_media_play_pause,
        KeyEvent.KEYCODE_MEDIA_NEXT to R.string.key_media_next,
        KeyEvent.KEYCODE_MEDIA_PREVIOUS to R.string.key_media_previous,
        KeyEvent.KEYCODE_BRIGHTNESS_UP to R.string.key_brightness_up,
        KeyEvent.KEYCODE_BRIGHTNESS_DOWN to R.string.key_brightness_down,
        KeyEvent.KEYCODE_HOME to R.string.key_home,
        KeyEvent.KEYCODE_BACK to R.string.key_back
    )

    @JvmStatic
    fun keyName(ctx: Context, keyCode: Int, scanCode: Int): String {
        val nameRes = NAME_RES[keyCode] ?: 0
        if (nameRes != 0) return ctx.getString(nameRes)
        if (keyCode != -1 && keyCode != KeyEvent.KEYCODE_UNKNOWN) {
            return ctx.getString(R.string.keycode_unknown, keyCode)
        }
        if (scanCode > 0) return ctx.getString(R.string.scancode_unknown, scanCode)
        return ctx.getString(R.string.status_current_none)
    }

    @JvmStatic
    fun getScanCode(keyCode: Int): Int = MAP[keyCode] ?: -1
}
