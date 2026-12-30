package com.wayshim.consumer

import android.content.Context
import android.view.KeyEvent

object KeyCodeMapper {
    private const val SCAN_TABLE_SIZE = 320
    private val SCAN_TABLE = IntArray(SCAN_TABLE_SIZE) { -1 }.apply {
        fun map(keyCode: Int, evdev: Int) {
            if (keyCode in indices) this[keyCode] = evdev
        }
        // A-Z
        map(KeyEvent.KEYCODE_A, 30)
        map(KeyEvent.KEYCODE_B, 48)
        map(KeyEvent.KEYCODE_C, 46)
        map(KeyEvent.KEYCODE_D, 32)
        map(KeyEvent.KEYCODE_E, 18)
        map(KeyEvent.KEYCODE_F, 33)
        map(KeyEvent.KEYCODE_G, 34)
        map(KeyEvent.KEYCODE_H, 35)
        map(KeyEvent.KEYCODE_I, 23)
        map(KeyEvent.KEYCODE_J, 36)
        map(KeyEvent.KEYCODE_K, 37)
        map(KeyEvent.KEYCODE_L, 38)
        map(KeyEvent.KEYCODE_M, 50)
        map(KeyEvent.KEYCODE_N, 49)
        map(KeyEvent.KEYCODE_O, 24)
        map(KeyEvent.KEYCODE_P, 25)
        map(KeyEvent.KEYCODE_Q, 16)
        map(KeyEvent.KEYCODE_R, 19)
        map(KeyEvent.KEYCODE_S, 31)
        map(KeyEvent.KEYCODE_T, 20)
        map(KeyEvent.KEYCODE_U, 22)
        map(KeyEvent.KEYCODE_V, 47)
        map(KeyEvent.KEYCODE_W, 17)
        map(KeyEvent.KEYCODE_X, 45)
        map(KeyEvent.KEYCODE_Y, 21)
        map(KeyEvent.KEYCODE_Z, 44)
        // 0-9
        map(KeyEvent.KEYCODE_0, 11)
        map(KeyEvent.KEYCODE_1, 2)
        map(KeyEvent.KEYCODE_2, 3)
        map(KeyEvent.KEYCODE_3, 4)
        map(KeyEvent.KEYCODE_4, 5)
        map(KeyEvent.KEYCODE_5, 6)
        map(KeyEvent.KEYCODE_6, 7)
        map(KeyEvent.KEYCODE_7, 8)
        map(KeyEvent.KEYCODE_8, 9)
        map(KeyEvent.KEYCODE_9, 10)
        // Symbols
        map(KeyEvent.KEYCODE_MINUS, 12)
        map(KeyEvent.KEYCODE_EQUALS, 13)
        map(KeyEvent.KEYCODE_LEFT_BRACKET, 26)
        map(KeyEvent.KEYCODE_RIGHT_BRACKET, 27)
        map(KeyEvent.KEYCODE_BACKSLASH, 43)
        map(KeyEvent.KEYCODE_SEMICOLON, 39)
        map(KeyEvent.KEYCODE_APOSTROPHE, 40)
        map(KeyEvent.KEYCODE_COMMA, 51)
        map(KeyEvent.KEYCODE_PERIOD, 52)
        map(KeyEvent.KEYCODE_SLASH, 53)
        map(KeyEvent.KEYCODE_GRAVE, 41)
        // Function / Modifiers
        map(KeyEvent.KEYCODE_SPACE, 57)
        map(KeyEvent.KEYCODE_ENTER, 28)
        map(KeyEvent.KEYCODE_DEL, 14)
        map(KeyEvent.KEYCODE_FORWARD_DEL, 111)
        map(KeyEvent.KEYCODE_TAB, 15)
        map(KeyEvent.KEYCODE_ESCAPE, 1)
        map(KeyEvent.KEYCODE_SHIFT_LEFT, 42)
        map(KeyEvent.KEYCODE_SHIFT_RIGHT, 54)
        map(KeyEvent.KEYCODE_CTRL_LEFT, 29)
        map(KeyEvent.KEYCODE_CTRL_RIGHT, 97)
        map(KeyEvent.KEYCODE_ALT_LEFT, 56)
        map(KeyEvent.KEYCODE_ALT_RIGHT, 100)
        map(KeyEvent.KEYCODE_META_LEFT, 125)
        map(KeyEvent.KEYCODE_META_RIGHT, 126)
        map(KeyEvent.KEYCODE_SEARCH, 125)
        map(KeyEvent.KEYCODE_ASSIST, 125)
        map(KeyEvent.KEYCODE_CAPS_LOCK, 58)
        // D-pad
        map(KeyEvent.KEYCODE_DPAD_UP, 103)
        map(KeyEvent.KEYCODE_DPAD_DOWN, 108)
        map(KeyEvent.KEYCODE_DPAD_LEFT, 105)
        map(KeyEvent.KEYCODE_DPAD_RIGHT, 106)
        // F1-F24
        map(KeyEvent.KEYCODE_F1, 59)
        map(KeyEvent.KEYCODE_F2, 60)
        map(KeyEvent.KEYCODE_F3, 61)
        map(KeyEvent.KEYCODE_F4, 62)
        map(KeyEvent.KEYCODE_F5, 63)
        map(KeyEvent.KEYCODE_F6, 64)
        map(KeyEvent.KEYCODE_F7, 65)
        map(KeyEvent.KEYCODE_F8, 66)
        map(KeyEvent.KEYCODE_F9, 67)
        map(KeyEvent.KEYCODE_F10, 68)
        map(KeyEvent.KEYCODE_F11, 87)
        map(KeyEvent.KEYCODE_F12, 88)
        map(KeyEvent.KEYCODE_F13, 183)
        map(KeyEvent.KEYCODE_F14, 184)
        map(KeyEvent.KEYCODE_F15, 185)
        map(KeyEvent.KEYCODE_F16, 186)
        map(KeyEvent.KEYCODE_F17, 187)
        map(KeyEvent.KEYCODE_F18, 188)
        map(KeyEvent.KEYCODE_F19, 189)
        map(KeyEvent.KEYCODE_F20, 190)
        map(KeyEvent.KEYCODE_F21, 191)
        map(KeyEvent.KEYCODE_F22, 192)
        map(KeyEvent.KEYCODE_F23, 193)
        map(KeyEvent.KEYCODE_F24, 194)
        // Nav / System
        map(KeyEvent.KEYCODE_MOVE_HOME, 102)
        map(KeyEvent.KEYCODE_MOVE_END, 107)
        map(KeyEvent.KEYCODE_PAGE_UP, 104)
        map(KeyEvent.KEYCODE_PAGE_DOWN, 109)
        map(KeyEvent.KEYCODE_INSERT, 110)
        map(KeyEvent.KEYCODE_SYSRQ, 99)
        map(KeyEvent.KEYCODE_SCROLL_LOCK, 70)
        map(KeyEvent.KEYCODE_BREAK, 119)
        map(KeyEvent.KEYCODE_MENU, 139)
        map(KeyEvent.KEYCODE_FUNCTION, 464)
        // Media / Brightness fallback
        map(KeyEvent.KEYCODE_VOLUME_MUTE, 113)
        map(KeyEvent.KEYCODE_VOLUME_DOWN, 114)
        map(KeyEvent.KEYCODE_VOLUME_UP, 115)
        map(KeyEvent.KEYCODE_MEDIA_NEXT, 163)
        map(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 164)
        map(KeyEvent.KEYCODE_MEDIA_PREVIOUS, 165)
        map(KeyEvent.KEYCODE_MEDIA_STOP, 166)
        map(KeyEvent.KEYCODE_BRIGHTNESS_DOWN, 224)
        map(KeyEvent.KEYCODE_BRIGHTNESS_UP, 225)
    }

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

    fun keyName(ctx: Context, keyCode: Int, scanCode: Int): String {
        val nameRes = NAME_RES[keyCode] ?: 0
        if (nameRes != 0) return ctx.getString(nameRes)
        if (keyCode != -1 && keyCode != KeyEvent.KEYCODE_UNKNOWN) {
            return ctx.getString(R.string.keycode_unknown, keyCode)
        }
        if (scanCode > 0) return ctx.getString(R.string.scancode_unknown, scanCode)
        return ctx.getString(R.string.status_current_none)
    }

    fun getScanCode(keyCode: Int): Int =
        if (keyCode in SCAN_TABLE.indices) SCAN_TABLE[keyCode] else -1
}
