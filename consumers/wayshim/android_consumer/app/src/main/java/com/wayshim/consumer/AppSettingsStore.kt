package com.wayshim.consumer

import android.content.Context
import android.content.SharedPreferences

/**
 * Centralized, typed access to `wayshim_settings` [SharedPreferences].
 * Eliminates scattered raw preference reads/writes across Activities and Services.
 */
class AppSettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun raw(): SharedPreferences = prefs

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    fun getBoolean(key: String, defValue: Boolean): Boolean = prefs.getBoolean(key, defValue)
    fun putBoolean(key: String, value: Boolean) = prefs.edit().putBoolean(key, value).apply()

    fun getInt(key: String, defValue: Int): Int = prefs.getInt(key, defValue)
    fun putInt(key: String, value: Int) = prefs.edit().putInt(key, value).apply()

    fun getFloat(key: String, defValue: Float): Float = prefs.getFloat(key, defValue)
    fun putFloat(key: String, value: Float) = prefs.edit().putFloat(key, value).apply()

    fun getString(key: String, defValue: String?): String? = prefs.getString(key, defValue)
    fun putString(key: String, value: String?) = prefs.edit().putString(key, value).apply()

    // ---- Domain accessors ----

    fun getCustomWidth(): Int = prefs.getInt(KEY_CUSTOM_WIDTH, 0)
    fun getCustomHeight(): Int = prefs.getInt(KEY_CUSTOM_HEIGHT, 0)

    fun setCustomResolution(width: Int, height: Int) {
        prefs.edit()
            .putInt(KEY_CUSTOM_WIDTH, maxOf(0, width))
            .putInt(KEY_CUSTOM_HEIGHT, maxOf(0, height))
            .apply()
    }

    fun isAutoStretch(): Boolean = prefs.getBoolean(KEY_AUTO_STRETCH, true)
    fun setAutoStretch(enabled: Boolean) = putBoolean(KEY_AUTO_STRETCH, enabled)

    fun getDisplayScale120(): Int = prefs.getInt(KEY_DISPLAY_SCALE_120, 120)
    fun setDisplayScale120(scale120: Int) = putInt(KEY_DISPLAY_SCALE_120, scale120)

    fun isHdrEnabled(): Boolean = prefs.getBoolean(KEY_HDR_ENABLED, false)

    fun isOplusRefreshRateLockEnabled(): Boolean =
        prefs.getBoolean(KEY_OPLUS_REFRESH_RATE_LOCK, OplusRefreshRateLease.DEFAULT_ENABLED)

    fun getSecondWindowSocket(): String? = prefs.getString(KEY_SECOND_WINDOW_SOCKET, "")
    fun setSecondWindowSocket(socketPath: String?) = putString(KEY_SECOND_WINDOW_SOCKET, socketPath ?: "")

    fun isMicEnabled(): Boolean = prefs.getBoolean(KEY_MIC_ENABLED, false)
    fun isCameraEnabled(): Boolean = prefs.getBoolean(KEY_CAMERA_ENABLED, false)
    fun isAudioKeepalive(): Boolean = prefs.getBoolean(KEY_AUDIO_KEEPALIVE, false)
    fun getSpeakerLatencyMs(): Int = prefs.getInt(KEY_SPEAKER_LATENCY_MS, 0)
    fun getMicLatencyMs(): Int = prefs.getInt(KEY_MIC_LATENCY_MS, 0)

    fun isTopAppScheduling(): Boolean {
        if (!prefs.contains(KEY_TOPAPP_SCHEDULING) && prefs.contains("topapp")) {
            val legacy = prefs.getBoolean("topapp", false)
            prefs.edit().putBoolean(KEY_TOPAPP_SCHEDULING, legacy).remove("topapp").apply()
            return legacy
        }
        return prefs.getBoolean(KEY_TOPAPP_SCHEDULING, false)
    }

    fun getTopAppStops(): String = prefs.getString(KEY_TOPAPP_STOPS, "")?.trim().orEmpty()

    fun isKeepaliveGuideShown(): Boolean = prefs.getBoolean(KEY_KEEPALIVE_GUIDE_SHOWN, false)
    fun setKeepaliveGuideShown(shown: Boolean) = putBoolean(KEY_KEEPALIVE_GUIDE_SHOWN, shown)

    fun isUseHudOverlay(): Boolean = prefs.getBoolean(KEY_USE_HUD_OVERLAY, true)
    fun isTouchpadMode(): Boolean = prefs.getBoolean(KEY_TOUCHPAD_MODE, false)
    fun isImmersiveHudTouch(): Boolean = prefs.getBoolean(KEY_IMMERSIVE_HUD_TOUCH, DEFAULT_IMMERSIVE_HUD_TOUCH)

    companion object {
        const val PREFS_NAME = "wayshim_settings"

        // Display
        const val KEY_CUSTOM_WIDTH = "custom_width"
        const val KEY_CUSTOM_HEIGHT = "custom_height"
        const val KEY_AUTO_STRETCH = "auto_stretch"
        const val KEY_DISPLAY_SCALE_120 = "display_scale_120"
        const val KEY_HDR_ENABLED = "hdr_enabled"
        const val KEY_SECOND_WINDOW_SOCKET = "second_window_socket"
        const val KEY_OPLUS_REFRESH_RATE_LOCK = OplusRefreshRateLease.KEY_ENABLED

        // Audio & Camera
        const val KEY_MIC_ENABLED = "mic_enabled"
        const val KEY_CAMERA_ENABLED = "camera_enabled"
        const val KEY_AUDIO_KEEPALIVE = "audio_keepalive"
        const val KEY_SPEAKER_LATENCY_MS = "speaker_latency_ms"
        const val KEY_MIC_LATENCY_MS = "mic_latency_ms"

        // Session & Performance
        const val KEY_TOPAPP_SCHEDULING = "topapp_scheduling"
        const val KEY_TOPAPP_STOPS = "topapp_stops"
        const val KEY_SOCKET_PATH = "socket_path"
        const val KEY_KEEPALIVE_GUIDE_SHOWN = "keepalive_guide_shown"

        // Keyboard & HUD
        const val KEY_USE_HUD_OVERLAY = "use_hud_overlay"
        const val KEY_HUD_LAYOUT_PROFILE = "hud_layout_profile_v2"
        const val KEY_LANDSCAPE_SPLIT_ARC = VirtualKeyboardView.KEY_LANDSCAPE_SPLIT_ARC
        const val KEY_KEYBOARD_HANDEDNESS = VirtualKeyboardView.KEY_KEYBOARD_HANDEDNESS
        const val KEY_KEYBOARD_THEME = VirtualKeyboardView.KEY_KEYBOARD_THEME
        const val KEY_HAPTIC_FEEDBACK = VirtualKeyboardView.KEY_HAPTIC_FEEDBACK
        const val KEY_SPLIT_ARC_TOP_WINGS = VirtualKeyboardView.KEY_SPLIT_ARC_TOP_WINGS

        // Touchpad & Mouse
        const val KEY_TOUCHPAD_MODE = "touchpad_mode"
        const val KEY_MOUSE_SPEED = "mouse_speed"
        const val KEY_EVDEV_MOUSE_SPEED = "evdev_mouse_speed"
        const val DEFAULT_EVDEV_MOUSE_SPEED = 1.5f
        const val KEY_POINTER_CAPTURE = "pointer_capture"
        const val KEY_POINTER_ACCEL = "pointer_acceleration"
        const val KEY_SCROLL_SPEED = "scroll_speed"
        const val KEY_SCROLL_REVERSE = "scroll_reverse"
        const val KEY_SCROLL_THRESHOLD = "touchpad_scroll_threshold"
        const val KEY_MOVE_THRESHOLD = "touchpad_move_threshold"
        const val KEY_GESTURE_SCALE = "touchpad_gesture_scale"
        const val KEY_DISABLE_MULTI_FINGER_GESTURES = "disable_multi_finger_gestures"
        const val KEY_PAD_TAP = "pad_tap"
        const val KEY_PAD_SCROLL_GUARD_MS = "pad_scroll_guard_ms"

        // Immersive
        const val KEY_IMMERSIVE_ENABLED = "immersive_enabled"
        const val KEY_IMMERSIVE_KEYCODE = "immersive_keycode"
        const val KEY_IMMERSIVE_SCANCODE = "immersive_scancode"
        const val KEY_IMMERSIVE_HUD_TOUCH = "immersive_hud_touch"
        const val DEFAULT_IMMERSIVE_HUD_TOUCH = true
        const val KEY_IMMERSIVE_AUTO_ENTER = "immersive_auto_enter"

        @JvmStatic
        fun from(context: Context): AppSettingsStore = AppSettingsStore(context)

        @JvmStatic
        fun prefs(context: Context): SharedPreferences =
            (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
}
